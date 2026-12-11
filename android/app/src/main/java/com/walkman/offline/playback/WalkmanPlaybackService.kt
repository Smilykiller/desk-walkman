package com.walkman.offline.playback

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import androidx.media3.session.SessionError
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.walkman.offline.WalkmanActivity
import net.oxog.phonebox.deskpanel.R
import com.walkman.offline.WalkmanApplication
import com.walkman.offline.audio.AiffExtractor
import com.walkman.offline.audio.DsdExtractor
import com.walkman.offline.audio.WalkmanVisualizerBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

enum class AudioOutputKind {
    SPEAKER,
    WIRED,
    USB_DAC,
    BLUETOOTH
}

data class AudioOutputOption(
    val deviceId: Int,
    val label: String,
    val subtitle: String,
    val kind: AudioOutputKind,
    val address: String = "",
    val isActive: Boolean = false,
    val isSelectableInPlayer: Boolean = true
)

@OptIn(UnstableApi::class)
class WalkmanPlaybackService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var exoPlayer: ExoPlayer
    private lateinit var mediaLibrarySession: MediaLibrarySession
    private var sleepTimerJob: Job? = null
    private var idleDspReleaseJob: Job? = null
    private var audioManager: AudioManager? = null
    private var audioDeviceCallback: Any? = null
    private var bluetoothA2dpProxy: BluetoothA2dp? = null
    private var preferredAudioDeviceId: Int? = null
    private var actualAudioDeviceId: Int? = null
    private lateinit var playerFactory: () -> ExoPlayer
    private var lastCountedMediaId: String? = null
    private var consecutiveErrorCount: Int = 0
    private var snapshotJob: Job? = null
    private var queueLoadJob: Job? = null
    private val pendingActions = mutableListOf<() -> Unit>()

    private val app: WalkmanApplication
        get() = application as WalkmanApplication

    private val playerListener = object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachEqualizer(audioSessionId)
            }

            override fun onTracksChanged(tracks: Tracks) {
                updateActiveAudioFormat(tracks)
            }

            override fun onPlayerError(error: PlaybackException) {
                val trackTitle = exoPlayer.currentMediaItem?.mediaMetadata?.title?.toString() ?: "Audio file"
                Toast.makeText(
                    this@WalkmanPlaybackService,
                    "Cannot play ($trackTitle): ${error.errorCodeName}",
                    Toast.LENGTH_SHORT
                ).show()
                consecutiveErrorCount++
                val maxSkip = minOf(6, exoPlayer.mediaItemCount)
                if (exoPlayer.playWhenReady && consecutiveErrorCount < maxSkip &&
                    (exoPlayer.hasNextMediaItem() || (exoPlayer.repeatMode == Player.REPEAT_MODE_ALL && exoPlayer.mediaItemCount > 1))
                ) {
                    exoPlayer.seekToNextMediaItem()
                    exoPlayer.prepare()
                    exoPlayer.play()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isActivelyPlaying = isPlaying
                hasLoadedTrack = exoPlayer.mediaItemCount > 0
                if (isPlaying) {
                    consecutiveErrorCount = 0
                    idleDspReleaseJob?.cancel()
                    idleDspReleaseJob = null
                    if (exoPlayer.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                        attachEqualizer(exoPlayer.audioSessionId)
                    }
                    recordPlayIfNewTrack()
                } else {
                    idleDspReleaseJob?.cancel()
                    idleDspReleaseJob = serviceScope.launch {
                        delay(15 * 60_000L) // Release hardware EQ/BassBoost DSP after 15m idle pause
                        if (!exoPlayer.isPlaying) {
                            app.equalizerController.release()
                        }
                    }
                }
                persistCurrentTrackPosition()
                updateSessionCustomLayout()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                hasLoadedTrack = exoPlayer.mediaItemCount > 0
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) lastCountedMediaId = null
                if (exoPlayer.isPlaying) {
                    recordPlayIfNewTrack()
                }
                persistCurrentTrackPosition()
                updateSessionCustomLayout()
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                app.preferences.update { it.copy(shuffleEnabled = shuffleModeEnabled) }
                updateSessionCustomLayout()
            }
            override fun onRepeatModeChanged(repeatMode: Int) { app.preferences.update { it.copy(repeatMode = repeatMode) } }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) { persistCurrentTrackPosition() }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                scheduleQueueSnapshot()
                hasLoadedTrack = exoPlayer.mediaItemCount > 0
                updateSessionCustomLayout()
            }
        }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(app.preferences.settings.value.highResolutionOutput)
                    .setAudioTrackProvider(object : DefaultAudioSink.AudioTrackProvider {
                        override fun getAudioTrack(config: AudioSink.AudioTrackConfig, attributes: AudioAttributes, audioSessionId: Int): android.media.AudioTrack {
                            val track=DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config,attributes,audioSessionId)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                track.addOnRoutingChangedListener({ routing ->
                                    actualAudioDeviceId=(routing as? android.media.AudioTrack)?.routedDevice?.id
                                    audioManager?.let(::refreshAvailableOutputs)
                                },Handler(Looper.getMainLooper()))
                            }
                            return track
                        }
                    })
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(TeeAudioProcessor(WalkmanVisualizerBridge.audioBufferSink)))
                    .build()
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        val defaultExtractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
            .setAdtsExtractorFlags(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)

        val universalExtractors = object : ExtractorsFactory {
            override fun createExtractors(): Array<Extractor> {
                return arrayOf(AiffExtractor(), DsdExtractor()) + defaultExtractors.createExtractors()
            }

            override fun createExtractors(
                uri: Uri,
                responseHeaders: MutableMap<String, MutableList<String>>
            ): Array<Extractor> {
                return arrayOf(AiffExtractor(), DsdExtractor()) +
                    defaultExtractors.createExtractors(uri, responseHeaders)
            }
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        playerFactory = { ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this, universalExtractors))
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 45_000, 500, 1_500)
                .setPrioritizeTimeOverSizeThresholds(false).build())
            .setAudioAttributes(audioAttributes, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build() }
        exoPlayer = playerFactory()

        // Ensure gapless playback without cutting off quiet intros/outros
        exoPlayer.pauseAtEndOfMediaItems = false
        exoPlayer.skipSilenceEnabled = false

        val prefs = app.preferences.settings.value
        exoPlayer.playbackParameters = PlaybackParameters(prefs.playbackSpeed)
        exoPlayer.shuffleModeEnabled = prefs.shuffleEnabled
        exoPlayer.repeatMode = prefs.repeatMode

        if (exoPlayer.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            attachEqualizer(exoPlayer.audioSessionId)
        }

        registerAudioRouteMonitor()

        exoPlayer.addListener(playerListener)

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, WalkmanActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, exoPlayer, WalkmanSessionCallback())
            .setSessionActivity(sessionActivityIntent)
            .build()

        updateSessionCustomLayout()

        serviceScope.launch {
            app.preferences.favoriteUris.collect {
                updateSessionCustomLayout()
            }
        }
        serviceScope.launch {
            app.preferences.settings.collect {
                updateSessionCustomLayout()
            }
        }

        setListener(WalkmanServiceListener())
        serviceScope.launch {
            app.preferences.settings.map { it.highResolutionOutput }.distinctUntilChanged().drop(1).collect { rebuildAudioPath() }
        }
        serviceScope.launch { restoreCachedQueue() }
        serviceScope.launch {
            while (true) { delay(15_000); if (exoPlayer.isPlaying) persistCurrentTrackPosition() }
        }
    }

    private fun rebuildAudioPath() {
        val old=exoPlayer
        val items=(0 until old.mediaItemCount).map(old::getMediaItemAt)
        val index=old.currentMediaItemIndex.coerceAtLeast(0)
        val position=old.currentPosition.coerceAtLeast(0)
        val playing=old.playWhenReady
        val shuffle=old.shuffleModeEnabled
        val repeat=old.repeatMode
        old.removeListener(playerListener)
        exoPlayer=playerFactory()
        exoPlayer.addListener(playerListener)
        exoPlayer.shuffleModeEnabled=shuffle;exoPlayer.repeatMode=repeat
        exoPlayer.playbackParameters=PlaybackParameters(if(app.preferences.settings.value.highResolutionOutput)1f else app.preferences.settings.value.playbackSpeed)
        exoPlayer.setHandleAudioBecomingNoisy(true)
        if(items.isNotEmpty()) { exoPlayer.setMediaItems(items,index,position);exoPlayer.prepare() }
        mediaLibrarySession.setPlayer(exoPlayer)
        old.release()
        exoPlayer.playWhenReady=playing
    }

    private fun buildCustomLayoutButtons(): ImmutableList<CommandButton> {
        val currentUri = exoPlayer.currentMediaItem?.let {
            PlaybackItems.source(it)
        }
        val isFav = currentUri != null && currentUri in app.preferences.favoriteUris.value
        val isShuffled = app.preferences.settings.value.shuffleEnabled

        val favButton = CommandButton.Builder(
            if (isFav) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED
        )
            .setDisplayName(if (isFav) "Favorited" else "Favorite")
            .setCustomIconResId(if (isFav) R.drawable.ic_lock_heart_on else R.drawable.ic_lock_heart_off)
            .setSessionCommand(SessionCommand(CMD_TOGGLE_FAVORITE, Bundle.EMPTY))
            .build()

        val shuffleButton = CommandButton.Builder(
            if (isShuffled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF
        )
            .setDisplayName(if (isShuffled) "Shuffle ON" else "Shuffle")
            .setCustomIconResId(if (isShuffled) R.drawable.ic_lock_shuffle_on else R.drawable.ic_lock_shuffle_off)
            .setSessionCommand(SessionCommand(CMD_TOGGLE_SHUFFLE, Bundle.EMPTY))
            .build()

        return ImmutableList.of(favButton, shuffleButton)
    }

    private fun updateSessionCustomLayout() {
        if (!::mediaLibrarySession.isInitialized) return
        mediaLibrarySession.setCustomLayout(buildCustomLayoutButtons())
    }

    @OptIn(UnstableApi::class)
    private fun toggleShuffleInsideService(forceOn: Boolean = false) {
        val next = if (forceOn) true else !app.preferences.settings.value.shuffleEnabled
        val count = exoPlayer.mediaItemCount
        if (count > 1) {
            val curIdx = exoPlayer.currentMediaItemIndex.takeIf { it in 0 until count } ?: 0
            val curItem = exoPlayer.getMediaItemAt(curIdx)
            val curUri = PlaybackItems.source(curItem)
            if (next) {
                // Keep currently playing MediaItem uninterrupted at index 0 (#1), shuffle upcoming unique items below it.
                if (curIdx > 0) exoPlayer.moveMediaItem(curIdx, 0)
                val seen = HashSet<String>(count)
                seen.add(curUri)
                val rest = ArrayList<MediaItem>(count - 1)
                for (i in 1 until exoPlayer.mediaItemCount) {
                    val item = exoPlayer.getMediaItemAt(i)
                    if (seen.add(PlaybackItems.source(item))) rest.add(item)
                }
                rest.shuffle()
                exoPlayer.replaceMediaItems(1, exoPlayer.mediaItemCount, rest)
            } else {
                // Restore sorted order without interrupting the playing track.
                val s = app.preferences.settings.value
                val counts = app.preferences.playCounts.value
                val cachedByUri = app.preferences.applyTagOverrides(app.libraryScanner.cachedTracksSnapshot).associateBy { it.uriString }
                val existingByUri = HashMap<String, MediaItem>(count)
                val seen = HashSet<String>(count)
                val queueTracks = (0 until count).mapNotNull { i ->
                    val item = exoPlayer.getMediaItemAt(i)
                    val uri = PlaybackItems.source(item)
                    if (!existingByUri.containsKey(uri)) existingByUri[uri] = item
                    if (!seen.add(uri)) return@mapNotNull null
                    cachedByUri[uri] ?: com.walkman.offline.data.AudioTrack(
                        id = i.toLong(),
                        uriString = uri,
                        filePath = uri,
                        title = item.mediaMetadata.title?.toString() ?: "Track ${i + 1}",
                        artist = item.mediaMetadata.artist?.toString() ?: "Unknown Artist",
                        album = item.mediaMetadata.albumTitle?.toString() ?: "",
                        albumArtUriString = item.mediaMetadata.artworkUri?.toString(),
                        folderPath = "",
                        folderName = "",
                        storageVolume = "Offline",
                        durationMs = 0L,
                        formatLabel = "",
                        sizeBytes = 0L,
                        lastModifiedSec = 0L
                    )
                }
                val sorted = com.walkman.offline.WalkmanViewModel.sortTracks(queueTracks, s.librarySortBy, s.librarySortAscending, counts)
                val targetIdx = sorted.indexOfFirst { it.uriString == curUri }.coerceAtLeast(0)
                val beforeItems = if (targetIdx > 0) sorted.subList(0, targetIdx).map { existingByUri[it.uriString] ?: PlaybackItems.create(it) } else emptyList()
                val afterItems = if (targetIdx + 1 < sorted.size) sorted.subList(targetIdx + 1, sorted.size).map { existingByUri[it.uriString] ?: PlaybackItems.create(it) } else emptyList()
                if (curIdx > 0) exoPlayer.moveMediaItem(curIdx, 0)
                exoPlayer.replaceMediaItems(1, exoPlayer.mediaItemCount, afterItems)
                if (beforeItems.isNotEmpty()) exoPlayer.addMediaItems(0, beforeItems)
            }
        }
        exoPlayer.shuffleModeEnabled = false
        app.preferences.update { it.copy(shuffleEnabled = next) }
        updateSessionCustomLayout()
    }

    @OptIn(UnstableApi::class)
    private fun attachEqualizer(sessionId: Int) {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return
        val s = app.preferences.settings.value
        app.equalizerController.attachToSession(
            audioSessionId = sessionId,
            enabled = s.eqEnabled,
            bandLevelsMb = s.eqBandLevelsMb,
            bassBoostStrength = s.bassBoostStrength,
            presetIndex = s.eqPresetIndex
        )
    }

    private fun recordPlayIfNewTrack() {
        val current = exoPlayer.currentMediaItem ?: return
        val uri = PlaybackItems.source(current)
        if (current.mediaId != lastCountedMediaId) {
            lastCountedMediaId = current.mediaId
            app.preferences.incrementPlayCount(uri)
        }
    }

    private fun persistCurrentTrackPosition() {
        val current = exoPlayer.currentMediaItem ?: return
        val uri = PlaybackItems.source(current)
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        app.preferences.savePlaybackCursor(current.mediaId,pos)
        app.preferences.update {
            it.copy(lastPlayedUri = uri, lastPlayedPositionMs = pos)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Media3 handles framework media buttons. App-specific commands require a trusted controller.
        return super.onStartCommand(intent, flags, startId)
    }

    private fun scheduleQueueSnapshot() {
        snapshotJob?.cancel()
        snapshotJob = serviceScope.launch {
            delay(1500)
            val items = (0 until exoPlayer.mediaItemCount).map(exoPlayer::getMediaItemAt)
            withContext(Dispatchers.IO) { app.preferences.savePlaybackSnapshot(PlaybackItems.encode(items)) }
        }
    }

    private suspend fun restoreCachedQueue() {
        if (exoPlayer.mediaItemCount > 0) return
        val items = withContext(Dispatchers.IO) {
            val restored = app.preferences.playbackSnapshot()?.let { runCatching { PlaybackItems.decode(it) }.getOrNull() }
            val rawItems = restored ?: app.preferences.applyTagOverrides(app.libraryScanner.loadCachedTracks()).map(PlaybackItems::create).ifEmpty {
                // A legacy cache rebuild must not make the saved track depend on a full device scan.
                app.preferences.settings.value.lastPlayedUri?.let(Uri::parse)?.takeIf { it.scheme in setOf("file","content") }?.let { uri ->
                    listOf(MediaItem.Builder().setMediaId("wm:"+java.util.UUID.randomUUID()).setUri(uri)
                        .setMediaMetadata(MediaMetadata.Builder().setTitle("Saved track").setIsPlayable(true).setIsBrowsable(false)
                            .setExtras(Bundle().apply { putString(PlaybackItems.SOURCE,uri.toString()) }).build()).build())
                }.orEmpty()
            }
            rawItems.distinctBy { PlaybackItems.source(it) }
        }
        if (exoPlayer.mediaItemCount > 0 || items.isEmpty()) return
        val settings = app.preferences.settings.value
        val cursor=app.preferences.playbackCursor()
        val cursorIndex=items.indexOfFirst { it.mediaId==cursor.first }
        val index=if(cursorIndex>=0)cursorIndex else items.indexOfFirst { PlaybackItems.source(it)==settings.lastPlayedUri }.coerceAtLeast(0)
        exoPlayer.setMediaItems(items,index,(if(cursorIndex>=0)cursor.second else settings.lastPlayedPositionMs).coerceAtLeast(0))
        exoPlayer.prepare()
    }

    private fun ensureQueueLoadedAndRun(action: () -> Unit) {
        if (exoPlayer.mediaItemCount > 0) { action(); return }
        pendingActions += action
        if (queueLoadJob?.isActive == true) return
        queueLoadJob = serviceScope.launch {
            try {
                restoreCachedQueue()
                if (exoPlayer.mediaItemCount > 0) pendingActions.toList().forEach { it() }
                else Toast.makeText(this@WalkmanPlaybackService,"Open Library to choose music first",Toast.LENGTH_SHORT).show()
            } finally { pendingActions.clear() }
        }
    }

    private fun registerAudioRouteMonitor() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            _availableOutputs.value = listOf(
                AudioOutputOption(
                    deviceId = AUDIO_DEVICE_AUTO,
                    label = "Phone Speaker",
                    subtitle = "Built-in Speaker",
                    kind = AudioOutputKind.SPEAKER,
                    isActive = true
                )
            )
            _activeOutputRoute.value = "System default"
            return
        }
        registerAudioRouteMonitorM(am)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun registerAudioRouteMonitorM(am: AudioManager) {
        refreshAvailableOutputs(am)

        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btAdapter = bm?.adapter
        if (btAdapter != null && hasBluetoothConnectPermission()) {
            runCatching {
                btAdapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        if (profile == BluetoothProfile.A2DP) {
                            bluetoothA2dpProxy = proxy as? BluetoothA2dp
                            refreshAvailableOutputs(am)
                        }
                    }

                    override fun onServiceDisconnected(profile: Int) {
                        if (profile == BluetoothProfile.A2DP) {
                            bluetoothA2dpProxy = null
                            refreshAvailableOutputs(am)
                        }
                    }
                }, BluetoothProfile.A2DP)
            }
        }

        val knownDevices=am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toMutableSet()
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                refreshAvailableOutputs(am)
                val hasBtAudio = addedDevices.any {
                    it.id !in knownDevices && it.isSink && (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET))
                }
                knownDevices.addAll(addedDevices.map { it.id })
                if (hasBtAudio && app.preferences.settings.value.autoPlayOnBluetooth) {
                    ensureQueueLoadedAndRun {
                        if (exoPlayer.mediaItemCount > 0 && !exoPlayer.isPlaying) {
                            if (exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()
                            exoPlayer.play()
                        }
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                val removedIds = removedDevices.map { it.id }.toSet()
                knownDevices.removeAll(removedIds)
                if (preferredAudioDeviceId != null && preferredAudioDeviceId in removedIds) {
                    preferredAudioDeviceId = null
                    exoPlayer.setPreferredAudioDevice(null)
                }
                refreshAvailableOutputs(am)
            }
        }
        audioDeviceCallback = callback
        am.registerAudioDeviceCallback(callback, null)
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    @SuppressLint("MissingPermission")
    private fun refreshAvailableOutputs(am: AudioManager) {
        val rawDevices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }
        val connectedA2dpDevices: List<BluetoothDevice> = if (hasBluetoothConnectPermission()) {
            runCatching { bluetoothA2dpProxy?.connectedDevices.orEmpty() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val seenKeys = HashSet<String>()
        val collected = mutableListOf<AudioOutputOption>()

        for (device in rawDevices) {
            val mapped = mapAudioDeviceInfo(device) ?: continue
            val dedupeKey = when (mapped.kind) {
                AudioOutputKind.SPEAKER -> "SPEAKER"
                AudioOutputKind.WIRED -> "WIRED"
                AudioOutputKind.USB_DAC -> "USB:${mapped.address.ifBlank { mapped.label }}"
                AudioOutputKind.BLUETOOTH -> "BT:${mapped.address.ifBlank { mapped.label.lowercase() }}"
            }
            if (seenKeys.add(dedupeKey)) {
                collected.add(mapped)
            }
        }

        // Also include any standby A2DP Bluetooth devices connected at profile level not yet listed as sinks
        for (bt in connectedA2dpDevices) {
            val addr = runCatching { bt.address.orEmpty() }.getOrDefault("")
            val btName = runCatching { bt.name.orEmpty().trim() }.getOrDefault("")
            val alreadyListed = collected.any { opt ->
                opt.kind == AudioOutputKind.BLUETOOTH && (
                    (addr.isNotBlank() && opt.address.equals(addr, ignoreCase = true)) ||
                        (btName.isNotBlank() && opt.label.equals(btName, ignoreCase = true))
                    )
            }
            if (!alreadyListed) {
                val safeLabel = btName.ifBlank { "Bluetooth Device" }
                val key = "BT:${addr.ifBlank { safeLabel.lowercase() }}"
                if (seenKeys.add(key)) {
                    collected.add(
                        AudioOutputOption(
                            deviceId = -(addr.ifBlank { safeLabel }.hashCode().absoluteValue + 1000),
                            label = safeLabel,
                            subtitle = "Connected Bluetooth (Standby — System Switch)",
                            kind = AudioOutputKind.BLUETOOTH,
                            address = addr,
                            isActive = false,
                            isSelectableInPlayer = false
                        )
                    )
                }
            }
        }

        val resolved = resolveActiveOutputs(collected, preferredAudioDeviceId, actualAudioDeviceId)
        val activeOption = resolved.firstOrNull { it.isActive } ?: resolved.firstOrNull()
        _availableOutputs.value = resolved
        _activeOutputRoute.value = if(actualAudioDeviceId!=null) activeOption?.label ?: "System output" else if(preferredAudioDeviceId!=null) "Preferred: ${activeOption?.label ?: "device"}" else "System default"
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun mapAudioDeviceInfo(device: AudioDeviceInfo): AudioOutputOption? {
        val rawName = device.productName?.toString()?.trim().orEmpty()
        val usableName = rawName.takeIf {
            it.isNotBlank() &&
                !it.equals(Build.MODEL, ignoreCase = true) &&
                !it.equals(Build.DEVICE, ignoreCase = true)
        }
        val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { device.address }.getOrDefault("") else ""
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioOutputOption(
                deviceId = device.id,
                label = "Phone Speaker",
                subtitle = "Built-in Speaker",
                kind = AudioOutputKind.SPEAKER
            )
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioOutputOption(
                deviceId = device.id,
                label = usableName ?: "3.5mm Wired Headphones",
                subtitle = "Wired Analog Output",
                kind = AudioOutputKind.WIRED,
                address = addr
            )
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET -> AudioOutputOption(
                deviceId = device.id,
                label = usableName ?: "USB-C DAC",
                subtitle = "USB Digital Audio",
                kind = AudioOutputKind.USB_DAC,
                address = addr
            )
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID -> AudioOutputOption(
                deviceId = device.id,
                label = usableName ?: "Bluetooth Audio",
                subtitle = if (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET) "Bluetooth LE Audio" else "Bluetooth A2DP",
                kind = AudioOutputKind.BLUETOOTH,
                address = addr
            )
            else -> null
        }
    }

    private fun selectAudioOutputDevice(deviceId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val am = audioManager ?: (getSystemService(Context.AUDIO_SERVICE) as? AudioManager) ?: return
        if (deviceId == AUDIO_DEVICE_AUTO) {
            preferredAudioDeviceId = null
            exoPlayer.setPreferredAudioDevice(null)
            refreshAvailableOutputs(am)
            return
        }
        val target = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.isSink && it.id == deviceId }
        if (target != null) {
            preferredAudioDeviceId = target.id
            exoPlayer.setPreferredAudioDevice(target)
        }
        refreshAvailableOutputs(am)
    }

    @OptIn(UnstableApi::class)
    private fun updateActiveAudioFormat(tracks: Tracks) {
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO && group.isSelected) {
                val fmt: Format = group.getTrackFormat(0)
                _activeAudioFormatLabel.value = "Source · " + resolveAudioFormatLabel(
                    sampleRate = fmt.sampleRate,
                    pcmEncoding = fmt.pcmEncoding,
                    mimeType = fmt.sampleMimeType
                )
                return
            }
        }
        _activeAudioFormatLabel.value = ""
    }

    private fun togglePlayPause() {
        if (exoPlayer.playWhenReady) {
            exoPlayer.pause()
        } else if (exoPlayer.mediaItemCount > 0) {
            if (exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()
            exoPlayer.play()
        }
    }

    private fun skipNext() {
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
            if (!exoPlayer.isPlaying) exoPlayer.play()
        }
    }

    private fun skipPrevious() {
        if (exoPlayer.currentPosition > 3_500L) {
            exoPlayer.seekTo(0L)
        } else if (exoPlayer.hasPreviousMediaItem()) {
            exoPlayer.seekToPreviousMediaItem()
        } else {
            exoPlayer.seekTo(0L)
        }
    }

    private fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) { _sleepTimerRemainingSec.value = 0; return }
        val deadline = SystemClock.elapsedRealtime() + minutes.coerceAtMost(720) * 60_000L
        sleepTimerJob = serviceScope.launch {
            while (true) {
                val remaining = ((deadline - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
                _sleepTimerRemainingSec.value = remaining
                if (remaining == 0L) break
                delay(1000)
            }
            exoPlayer.pause()
        }
    }

    override fun onGetSession(controllerInfo: ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession.takeIf { controllerInfo.uid == Process.myUid() || controllerInfo.isTrusted }
    }

    @OptIn(UnstableApi::class)
    override fun onDestroy() {
        isActivelyPlaying = false
        hasLoadedTrack = false
        _sleepTimerRemainingSec.value = 0L
        _availableOutputs.value = emptyList()
        _activeAudioFormatLabel.value = ""
        _activeOutputRoute.value = "System default"
        persistCurrentTrackPosition()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            (audioDeviceCallback as? AudioDeviceCallback)?.let { cb -> audioManager?.unregisterAudioDeviceCallback(cb) }
        }
        bluetoothA2dpProxy?.let { proxy ->
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            runCatching { bm?.adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
        }
        bluetoothA2dpProxy = null
        idleDspReleaseJob?.cancel()
        sleepTimerJob?.cancel()
        serviceScope.cancel()
        app.equalizerController.release()
        mediaLibrarySession.release()
        exoPlayer.release()
        clearListener()
        super.onDestroy()
    }

    private inner class WalkmanSessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: ControllerInfo
        ): MediaSession.ConnectionResult {
            val own = controller.uid == Process.myUid()
            if (!own && !controller.isTrusted) return MediaSession.ConnectionResult.reject()
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(SessionCommand(CMD_TRANSPORT, Bundle.EMPTY))
                .add(SessionCommand(CMD_SET_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(CMD_APPLY_EQ, Bundle.EMPTY))
                .add(SessionCommand(CMD_TOGGLE_FAVORITE, Bundle.EMPTY))
                .add(SessionCommand(CMD_TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(CMD_SELECT_AUDIO_OUTPUT, Bundle.EMPTY))
                .build()
            val exposed = if (own) sessionCommands else MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(CMD_TOGGLE_FAVORITE, Bundle.EMPTY)).add(SessionCommand(CMD_TOGGLE_SHUFFLE, Bundle.EMPTY)).build()
            val playerCommands = if (own) MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS else Player.Commands.Builder()
                .add(Player.COMMAND_PLAY_PAUSE).add(Player.COMMAND_PREPARE).add(Player.COMMAND_STOP)
                .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_GET_TIMELINE).add(Player.COMMAND_SET_MEDIA_ITEM).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(exposed)
                .setAvailablePlayerCommands(playerCommands)
                .setCustomLayout(buildCustomLayoutButtons())
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            val action = customCommand.customAction
            val own = controller.uid == Process.myUid()
            if (!own && action !in setOf(CMD_TOGGLE_FAVORITE,CMD_TOGGLE_SHUFFLE))
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            when (action) {
                CMD_TRANSPORT -> {
                    when(args.getString("action")) {
                        ACTION_RESTORE_QUEUE -> ensureQueueLoadedAndRun { }
                        ACTION_TOGGLE_PLAY_PAUSE -> ensureQueueLoadedAndRun { togglePlayPause() }
                        ACTION_NEXT_TRACK -> ensureQueueLoadedAndRun { skipNext() }
                        ACTION_PREV_TRACK -> ensureQueueLoadedAndRun { skipPrevious() }
                        ACTION_BLUETOOTH_AUTO_PLAY -> if(app.preferences.settings.value.autoPlayOnBluetooth) ensureQueueLoadedAndRun { exoPlayer.play() }
                        else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    }
                }
                CMD_SET_SLEEP_TIMER -> {
                    val minutes = args.getInt(EXTRA_MINUTES, 0)
                    if(minutes !in 0..720) return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    setSleepTimerMinutes(minutes)
                }
                CMD_APPLY_EQ -> {
                    val s = app.preferences.settings.value
                    app.equalizerController.applyConfig(
                        enabled = s.eqEnabled,
                        bandLevelsMb = s.eqBandLevelsMb,
                        bassBoostStrength = s.bassBoostStrength,
                        presetIndex = s.eqPresetIndex
                    )
                }
                CMD_TOGGLE_FAVORITE -> {
                    val uri = exoPlayer.currentMediaItem?.let {
                        PlaybackItems.source(it)
                    }
                    if (!uri.isNullOrBlank()) {
                        app.preferences.toggleFavorite(uri)
                        updateSessionCustomLayout()
                    }
                }
                CMD_TOGGLE_SHUFFLE -> {
                    val forceOn = args.getBoolean(EXTRA_FORCE_SHUFFLE, false)
                    toggleShuffleInsideService(forceOn)
                }
                CMD_SELECT_AUDIO_OUTPUT -> {
                    val deviceId = args.getInt(EXTRA_AUDIO_DEVICE_ID, AUDIO_DEVICE_AUTO)
                    selectAudioOutputDevice(deviceId)
                }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(session: MediaSession, controller: ControllerInfo, mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
            val own=controller.uid==Process.myUid()
            val byUri=app.preferences.applyTagOverrides(app.libraryScanner.cachedTracksSnapshot).associateBy { it.uriString }
            val resolved=mediaItems.take(50_000).mapNotNull { item ->
                if (own && item.localConfiguration?.uri?.scheme in setOf("content","file")) item
                else byUri[item.mediaId]?.let { PlaybackItems.create(it) }
            }.toMutableList()
            return Futures.immediateFuture(resolved)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val rootItem = MediaItem.Builder()
                .setMediaId("walkman_root")
                .setMediaMetadata(MediaMetadata.Builder().setTitle("Walkman Library").setIsBrowsable(true).setIsPlayable(false).build())
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (parentId != "walkman_root" || page < 0 || pageSize !in 1..1000)
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            val result = com.google.common.util.concurrent.SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                try {
                    val cached=app.libraryScanner.loadCachedTracks()
                    val raw=if(cached.isEmpty()) app.libraryScanner.scanAllTracks(app.preferences.settings.value.safMusicTreeUri) else cached
                    val library=app.preferences.applyTagOverrides(raw)
                    val offset=(page.toLong()*pageSize).coerceAtMost(library.size.toLong()).toInt()
                    result.set(LibraryResult.ofItemList(ImmutableList.copyOf(library.drop(offset).take(pageSize).map { PlaybackItems.create(it,it.uriString) }),params))
                } catch(e: kotlinx.coroutines.CancellationException) { result.cancel(false);throw e }
                catch(_:Exception) { result.set(LibraryResult.ofError(SessionError.ERROR_IO)) }
            }
            return result
        }
    }

    @OptIn(UnstableApi::class)
    private inner class WalkmanServiceListener : Listener {
        override fun onForegroundServiceStartNotAllowedException() {
            if (
                Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val nm = NotificationManagerCompat.from(this@WalkmanPlaybackService)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.notification_channel_name),
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                )
            }
            val pending = PendingIntent.getActivity(
                this@WalkmanPlaybackService,
                1,
                Intent(this@WalkmanPlaybackService, WalkmanActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(this@WalkmanPlaybackService, CHANNEL_ID)
                .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
                .setContentTitle(getString(R.string.notification_resume_title))
                .setContentText(getString(R.string.notification_resume_text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_RESTORE_QUEUE = "com.walkman.offline.RESTORE_QUEUE"
        const val ACTION_TOGGLE_PLAY_PAUSE = "com.walkman.offline.ACTION_TOGGLE_PLAY_PAUSE"
        const val ACTION_NEXT_TRACK = "com.walkman.offline.ACTION_NEXT_TRACK"
        const val ACTION_PREV_TRACK = "com.walkman.offline.ACTION_PREV_TRACK"
        const val ACTION_BLUETOOTH_AUTO_PLAY = "com.walkman.offline.ACTION_BLUETOOTH_AUTO_PLAY"

        const val CMD_TRANSPORT = "com.walkman.offline.CMD_TRANSPORT"
        const val CMD_SET_SLEEP_TIMER = "com.walkman.offline.CMD_SET_SLEEP_TIMER"
        const val CMD_APPLY_EQ = "com.walkman.offline.CMD_APPLY_EQ"
        const val CMD_TOGGLE_FAVORITE = "com.walkman.offline.CMD_TOGGLE_FAVORITE"
        const val CMD_TOGGLE_SHUFFLE = "com.walkman.offline.CMD_TOGGLE_SHUFFLE"
        const val CMD_SELECT_AUDIO_OUTPUT = "com.walkman.offline.CMD_SELECT_AUDIO_OUTPUT"
        const val EXTRA_MINUTES = "minutes"
        const val EXTRA_AUDIO_DEVICE_ID = "audio_device_id"
        const val EXTRA_FORCE_SHUFFLE = "force_shuffle"
        const val AUDIO_DEVICE_AUTO = -1

        @Volatile
        var isActivelyPlaying: Boolean = false
            private set

        @Volatile
        var hasLoadedTrack: Boolean = false
            private set

        private const val CHANNEL_ID = "walkman_playback_channel"
        private const val NOTIFICATION_ID = 4041

        private val _sleepTimerRemainingSec = MutableStateFlow(0L)
        val sleepTimerRemainingSec: StateFlow<Long> = _sleepTimerRemainingSec.asStateFlow()

        private val _activeOutputRoute = MutableStateFlow("Phone Speaker")
        val activeOutputRoute: StateFlow<String> = _activeOutputRoute.asStateFlow()

        private val _availableOutputs = MutableStateFlow<List<AudioOutputOption>>(emptyList())
        val availableOutputs: StateFlow<List<AudioOutputOption>> = _availableOutputs.asStateFlow()

        private val _activeAudioFormatLabel = MutableStateFlow("")
        val activeAudioFormatLabel: StateFlow<String> = _activeAudioFormatLabel.asStateFlow()

        fun resolveAudioFormatLabel(sampleRate: Int, pcmEncoding: Int, mimeType: String?): String {
            val srKhz = if (sampleRate > 0) "${sampleRate / 1000.0}kHz".replace(".0kHz", "kHz") else ""
            val bits = when (pcmEncoding) {
                C.ENCODING_PCM_16BIT -> "16-bit"
                C.ENCODING_PCM_24BIT -> "24-bit"
                C.ENCODING_PCM_32BIT -> "32-bit"
                C.ENCODING_PCM_FLOAT -> "32f"
                else -> ""
            }
            val codecTag = when (mimeType?.lowercase()) {
                "audio/flac" -> "FLAC"
                "audio/alac" -> "ALAC"
                "audio/opus" -> "OPUS"
                "audio/vorbis" -> "OGG"
                "audio/ac3" -> "AC3"
                "audio/eac3" -> "E-AC3"
                "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
                "audio/true-hd" -> "TrueHD"
                "audio/raw" -> "PCM"
                else -> ""
            }
            return listOf(codecTag, srKhz, bits).filter { it.isNotBlank() }.joinToString(" • ")
        }

        /**
         * Marks the active output device (explicit user selection if still connected,
         * else Android's active default priority: USB DAC -> Bluetooth -> Wired -> Speaker)
         * and orders selectable options cleanly for the output popup list.
         */
        fun resolveActiveOutputs(
            options: List<AudioOutputOption>,
            preferredDeviceId: Int?,
            actualDeviceId: Int? = null
        ): List<AudioOutputOption> {
            if (options.isEmpty()) return emptyList()
            val explicitMatch = preferredDeviceId?.let { id ->
                options.firstOrNull { it.isSelectableInPlayer && it.deviceId == id }
            }
            val activeId = options.firstOrNull { it.deviceId==actualDeviceId }?.deviceId ?: explicitMatch?.deviceId
            val priority = mapOf(
                AudioOutputKind.USB_DAC to 0,
                AudioOutputKind.BLUETOOTH to 1,
                AudioOutputKind.WIRED to 2,
                AudioOutputKind.SPEAKER to 3
            )
            return options
                .sortedWith(compareBy<AudioOutputOption> { !it.isSelectableInPlayer }
                    .thenBy { priority[it.kind] ?: 9 }
                    .thenBy { it.label.lowercase() })
                .map { it.copy(isActive = it.deviceId == activeId) }
        }
    }
}
