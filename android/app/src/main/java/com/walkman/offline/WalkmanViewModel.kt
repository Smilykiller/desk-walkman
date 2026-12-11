package com.walkman.offline

import android.app.Application
import android.app.RecoverableSecurityException
import androidx.lifecycle.SavedStateHandle
import android.database.ContentObserver
import com.walkman.offline.playback.PlaybackItems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.FlowPreview
import android.content.ComponentName
import android.content.Context
import android.content.IntentSender
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.walkman.offline.audio.TempoAnalyzer
import com.walkman.offline.data.AssistButtonAction
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.LibrarySortBy
import com.walkman.offline.data.SmartTempoMode
import com.walkman.offline.data.StorageVolumeInfo
import com.walkman.offline.data.TrackTagOverride
import com.walkman.offline.hardware.AssistButtonGestureDetector
import com.walkman.offline.hardware.AssistPressOutcome
import com.walkman.offline.hardware.AssistTimeoutOutcome
import com.walkman.offline.hardware.VolumeKeyDownOutcome
import com.walkman.offline.hardware.VolumeKeyGestureDetector
import com.walkman.offline.hardware.VolumeKeyUpOutcome
import com.walkman.offline.hardware.VolumeLongPressOutcome
import com.walkman.offline.playback.WalkmanArtworkProvider
import com.walkman.offline.playback.WalkmanPlaybackService
import net.oxog.phonebox.deskpanel.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PlaybackUiState(
    val tracks: List<AudioTrack> = emptyList(),
    val storageVolumes: List<StorageVolumeInfo> = emptyList(),
    val queue: List<AudioTrack> = emptyList(),
    val currentIndex: Int = -1,
    val currentTrack: AudioTrack? = null,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val isScanning: Boolean = false,
    val isBuildingTempoQueue: Boolean = false,
    val tempoProgressText: String = "",
    val searchQuery: String = "",
    val queueEntryIds: List<String> = emptyList(),
    val message: String? = null,
    val hasAudioPermission: Boolean = true
)

@OptIn(FlowPreview::class)
class WalkmanViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {

    private val app = application as WalkmanApplication
    val preferences = app.preferences
    val equalizerController = app.equalizerController
    val trackDownloader = app.trackDownloader
    val sleepTimerRemainingSec = WalkmanPlaybackService.sleepTimerRemainingSec
    val activeOutputRoute = WalkmanPlaybackService.activeOutputRoute
    val availableAudioOutputs = WalkmanPlaybackService.availableOutputs
    val activeAudioFormatLabel = WalkmanPlaybackService.activeAudioFormatLabel

    private val _uiState = MutableStateFlow(PlaybackUiState())
    val uiState: StateFlow<PlaybackUiState> = _uiState.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private val localVolumeDetector = VolumeKeyGestureDetector(longPressThresholdMs = 480L)
    private val localAssistDetector = AssistButtonGestureDetector(multiClickWindowMs = 380L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingLongPressRunnable: Runnable? = null
    private var pendingAssistRunnable: Runnable? = null
    private var pendingDeleteTrack: AudioTrack? = null
    private var lastMediaStoreFingerprint: String? = null
    private var uiConsumerActive = false
    private var scanJob: Job? = null
    private var rescanPending = false
    private var tempoJob: Job? = null
    private var cachedTrackMapByUri: Map<String, AudioTrack> = emptyMap()
    private var queueBuildJob: Job? = null

    private val mediaObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) { refreshLibrary(force = true) }
    }
    fun setUiConsumerActive(active: Boolean) { uiConsumerActive = active }
    fun clearMessage() { _uiState.update { it.copy(message=null) } }
    private fun report(message: String) { _uiState.update { it.copy(message=message) } }

    init {
        viewModelScope.launch { trackDownloader.libraryUpdates.debounce(600).collect { refreshLibrary(force = true) } }
        runCatching { app.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,true,mediaObserver) }
        loadCachedLibraryFirst()
        connectMediaController()
        startPositionTicker()
    }

    private fun loadCachedLibraryFirst() {
        viewModelScope.launch {
            val volumes = withContext(Dispatchers.IO) { app.libraryScanner.discoverStorageVolumes() }
            val cached = preferences.applyTagOverrides(app.libraryScanner.loadCachedTracks())
            if (cached.isNotEmpty()) {
                cachedTrackMapByUri = cached.associateBy { it.uriString }
                _uiState.update { state ->
                    state.copy(
                        tracks = cached,
                        storageVolumes = volumes,
                        queue = if (state.queue.isEmpty()) cached else state.queue
                    )
                }
                restoreLastTrackIfIdle(cached)
            } else {
                refreshLibrary(force = true)
            }
        }
    }

    private fun connectMediaController() {
        val token = SessionToken(app, ComponentName(app, WalkmanPlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        controllerFuture = future
        future.addListener({
            runCatching {
                val controller = future.get()
                mediaController = controller
                controller.addListener(playerListener)
                syncFromController(controller)
                restoreLastTrackIfIdle(_uiState.value.tracks)
            }
        }, MoreExecutors.directExecutor())
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { mediaController?.let(::syncFromController) }
    }

    private fun syncFromController(controller: MediaController) {
        val map=cachedTrackMapByUri
        val items=(0 until controller.mediaItemCount).map(controller::getMediaItemAt)
        val queue=items.map { item ->
            val uri=PlaybackItems.source(item)
            map[uri] ?: AudioTrack(id=item.mediaId.hashCode().toLong(),uriString=uri,filePath=uri,
                title=item.mediaMetadata.title?.toString() ?: "Unknown track",artist=item.mediaMetadata.artist?.toString() ?: "Unknown artist",
                album=item.mediaMetadata.albumTitle?.toString() ?: "",albumArtUriString=item.mediaMetadata.artworkUri?.toString(),
                folderPath="",folderName="Queue",storageVolume="Offline",durationMs=0,formatLabel="AUDIO",sizeBytes=0,lastModifiedSec=0)
        }
        val index=controller.currentMediaItemIndex
        val track=queue.getOrNull(index)
        _uiState.update { it.copy(queue=queue,queueEntryIds=items.map(MediaItem::mediaId),currentIndex=index,currentTrack=track,
            isPlaying=controller.isPlaying,playWhenReady=controller.playWhenReady,isBuffering=controller.playbackState==Player.STATE_BUFFERING,positionMs=controller.currentPosition.coerceAtLeast(0),
            durationMs=controller.duration.takeIf { n -> n>0 } ?: track?.durationMs ?: 0,
            playbackSpeed=controller.playbackParameters.speed,shuffleEnabled=preferences.settings.value.shuffleEnabled,repeatMode=controller.repeatMode) }
    }

    private fun startPositionTicker() {
        viewModelScope.launch {
            while (true) {
                val controller = mediaController
                if (controller != null && uiConsumerActive) {
                    val pos = controller.currentPosition.coerceAtLeast(0L)
                    val dur = controller.duration.coerceAtLeast(_uiState.value.currentTrack?.durationMs ?: 0L)
                    if (_uiState.value.positionMs != pos || _uiState.value.durationMs != dur || !_uiState.value.isPlaying) {
                        _uiState.update {
                            it.copy(
                                positionMs = pos,
                                durationMs = dur,
                                isPlaying = controller.isPlaying
                            )
                        }
                    }
                    delay(450L)
                } else {
                    if (_uiState.value.isPlaying && controller != null && !controller.isPlaying) {
                        _uiState.update { it.copy(isPlaying = false) }
                    }
                    delay(700L)
                }
            }
        }
    }

    fun refreshLibrary(force: Boolean = false) {
        if(scanJob?.isActive == true) { rescanPending = true; return }
        scanJob=viewModelScope.launch {
            do {
                rescanPending=false
                _uiState.update { it.copy(isScanning=true,hasAudioPermission=app.libraryScanner.canReadSharedAudio()) }
                try {
                    val volumes=withContext(Dispatchers.IO) { app.libraryScanner.discoverStorageVolumes() }
                    val raw=app.libraryScanner.scanAllTracks(preferences.settings.value.safMusicTreeUri)
                    val tracks=withContext(Dispatchers.Default) { preferences.applyTagOverrides(raw) }
                    cachedTrackMapByUri=tracks.associateBy { it.uriString }
                    _uiState.update { it.copy(tracks=tracks,storageVolumes=volumes) }
                    mediaController?.let(::syncFromController)
                    restoreLastTrackIfIdle(tracks)
                } catch(e: CancellationException) { throw e }
                catch(e: Exception) { report("Unable to refresh music: ${e.message ?: "storage is unavailable"}") }
                finally { _uiState.update { it.copy(isScanning=false) } }
            } while(rescanPending)
        }
    }

    private fun restoreLastTrackIfIdle(tracks: List<AudioTrack>) {
        val controller=mediaController ?: return
        if(controller.mediaItemCount>0 || tracks.isEmpty()) return
        controller.sendCustomCommand(SessionCommand(WalkmanPlaybackService.CMD_TRANSPORT,Bundle.EMPTY),
            Bundle().apply { putString("action",WalkmanPlaybackService.ACTION_RESTORE_QUEUE) })
    }

    fun selectQueueIndex(index: Int) {
        val controller=mediaController ?: return
        if(index !in 0 until controller.mediaItemCount) return
        controller.seekToDefaultPosition(index); controller.play(); syncFromController(controller)
    }

    fun playQueue(tracks: List<AudioTrack>, startIndex: Int = 0) {
        val controller=mediaController ?: return
        val unique = tracks.distinctBy { it.uriString }
        if(unique.isEmpty()) return
        queueBuildJob?.cancel()
        queueBuildJob=viewModelScope.launch {
            val items=withContext(Dispatchers.Default) { unique.map { PlaybackItems.create(it) } }
            controller.setMediaItems(items,startIndex.coerceIn(0,unique.lastIndex),0)
            controller.prepare(); controller.play(); syncFromController(controller)
        }
    }

    fun playNextTrack(track: AudioTrack) {
        playNextTracks(listOf(track))
    }

    fun playNextTracks(tracksToQueue: List<AudioTrack>) {
        val controller=mediaController ?: return
        if(tracksToQueue.isEmpty()) return
        if(controller.mediaItemCount==0) { playQueue(tracksToQueue); return }
        controller.addMediaItems((controller.currentMediaItemIndex+1).coerceAtMost(controller.mediaItemCount),tracksToQueue.map { PlaybackItems.create(it) })
        syncFromController(controller)
    }

    fun playPause() {
        val controller = mediaController ?: return
        if (controller.playWhenReady) {
            controller.pause()
        } else {
            if (controller.mediaItemCount == 0 && _uiState.value.tracks.isNotEmpty()) {
                playQueue(_uiState.value.tracks, 0)
            } else {
                if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                controller.play()
            }
        }
    }

    fun skipNext() {
        val controller = mediaController ?: return
        if (controller.hasNextMediaItem()) {
            controller.seekToNextMediaItem()
            if (!controller.isPlaying) controller.play()
        }
    }

    fun skipPrevious() {
        val controller = mediaController ?: return
        if (controller.currentPosition > 3_500L) {
            controller.seekTo(0L)
        } else if (controller.hasPreviousMediaItem()) {
            controller.seekToPreviousMediaItem()
        } else {
            controller.seekTo(0L)
        }
    }

    fun seekTo(positionMs: Long) {
        mediaController?.seekTo(positionMs.coerceAtLeast(0L))
        mediaController?.let(::syncFromController)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        preferences.update { it.copy(playbackSpeed = clamped,highResolutionOutput=false) }
        mediaController?.playbackParameters = PlaybackParameters(clamped)
        _uiState.update { it.copy(playbackSpeed = clamped) }
    }

    fun toggleShuffle() {
        mediaController?.sendCustomCommand(SessionCommand(WalkmanPlaybackService.CMD_TOGGLE_SHUFFLE,Bundle.EMPTY),Bundle.EMPTY)
    }

    fun cycleRepeatMode() {
        val next = when (preferences.settings.value.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        preferences.update { it.copy(repeatMode = next) }
        mediaController?.repeatMode = next
    }

    fun setSleepTimerMinutes(minutes: Int) {
        val args = Bundle().apply { putInt(WalkmanPlaybackService.EXTRA_MINUTES, minutes) }
        mediaController?.sendCustomCommand(
            SessionCommand(WalkmanPlaybackService.CMD_SET_SLEEP_TIMER, Bundle.EMPTY),
            args
        )
    }

    fun selectAudioOutput(deviceId: Int) {
        val args = Bundle().apply { putInt(WalkmanPlaybackService.EXTRA_AUDIO_DEVICE_ID, deviceId) }
        mediaController?.sendCustomCommand(
            SessionCommand(WalkmanPlaybackService.CMD_SELECT_AUDIO_OUTPUT, Bundle.EMPTY),
            args
        )
    }

    fun applyEqualizer(enabled: Boolean, bands: List<Int>, bassBoost: Int, presetIdx: Int) {
        preferences.update {
            it.copy(
                eqEnabled = enabled,
                eqBandLevelsMb = bands,
                bassBoostStrength = bassBoost,
                eqPresetIndex = presetIdx
            )
        }
        mediaController?.sendCustomCommand(
            SessionCommand(WalkmanPlaybackService.CMD_APPLY_EQ, Bundle.EMPTY),
            Bundle.EMPTY
        )
        // The playback service is the sole owner of AudioFX.
    }

    fun buildAndPlaySmartTempoQueue(sourceTracks: List<AudioTrack>, mode: SmartTempoMode) {
        if (sourceTracks.isEmpty() || _uiState.value.isBuildingTempoQueue) return
        preferences.update { it.copy(smartTempoMode = mode) }

        tempoJob = viewModelScope.launch {
            try {
            _uiState.update {
                it.copy(isBuildingTempoQueue = true, tempoProgressText = "Analyzing 0/${sourceTracks.size}...")
            }

            val analyzed = sourceTracks.mapIndexed { idx, track ->
                val stats = TempoAnalyzer.analyzeTrack(app, track, preferences)
                if (idx % 3 == 0 || idx == sourceTracks.lastIndex) {
                    _uiState.update {
                        it.copy(tempoProgressText = "Analyzing ${idx + 1}/${sourceTracks.size} tracks")
                    }
                }
                track.copy(
                    energyScore = stats.energyScore,
                    estimatedBpm = stats.estimatedBpm,
                    tempoTier = stats.tier
                )
            }

            val analyzedMap = analyzed.associateBy { it.uri.toString() }
            val sorted = TempoAnalyzer.sortSmartTempoQueue(analyzed, mode)
            _uiState.update { state ->
                val refreshedLibrary = state.tracks.map { t -> analyzedMap[t.uri.toString()] ?: t }
                state.copy(
                    tracks = refreshedLibrary,
                    isBuildingTempoQueue = false,
                    tempoProgressText = ""
                )
            }
            cachedTrackMapByUri=_uiState.value.tracks.associateBy { it.uriString }
            val controller = mediaController
            if (controller != null && controller.mediaItemCount > 0 && controller.currentMediaItem != null) {
                val curIdx = controller.currentMediaItemIndex.takeIf { it in 0 until controller.mediaItemCount } ?: 0
                val curUri = PlaybackItems.source(controller.getMediaItemAt(curIdx))
                val restItems = withContext(Dispatchers.Default) {
                    sorted.asSequence().filter { it.uriString != curUri }.distinctBy { it.uriString }.map { PlaybackItems.create(it) }.toList()
                }
                if (curIdx > 0) controller.moveMediaItem(curIdx, 0)
                controller.replaceMediaItems(1, controller.mediaItemCount, restItems)
                controller.shuffleModeEnabled = false
                preferences.update { it.copy(shuffleEnabled = true) }
            } else {
                controller?.shuffleModeEnabled = false
                preferences.update { it.copy(shuffleEnabled = false) }
                playQueue(sorted, 0)
            }
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { report("Tempo analysis failed: ${e.message}") }
            finally { _uiState.update { it.copy(isBuildingTempoQueue=false,tempoProgressText="") } }
        }
    }

    fun cancelTempoAnalysis() { tempoJob?.cancel() }

    fun removeFromQueue(index: Int) {
        mediaController?.let { if(index in 0 until it.mediaItemCount) { it.removeMediaItem(index); syncFromController(it) } }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        mediaController?.let { if(fromIndex in 0 until it.mediaItemCount && toIndex in 0 until it.mediaItemCount) {
            it.moveMediaItem(fromIndex,toIndex); syncFromController(it)
        } }
    }

    /**
     * Deletes a track from disk. On Android 11+ MediaStore URIs, invokes the OS delete confirmation IntentSender.
     */
    fun deleteTrackFromDisk(track: AudioTrack, onNeedUserConfirmation: (IntentSender) -> Unit) =
        deleteTracksFromDisk(listOf(track),onNeedUserConfirmation)

    fun deleteTracksFromDisk(tracksToDelete: List<AudioTrack>, onNeedUserConfirmation: (IntentSender) -> Unit) {
        if(tracksToDelete.isEmpty()) return
        if(!savedState.get<ArrayList<String>>("deleteUris").isNullOrEmpty()) { report("Finish the current deletion confirmation first"); return }
        viewModelScope.launch {
            val deleted=mutableListOf<AudioTrack>(); val confirm=mutableListOf<AudioTrack>(); val failed=mutableListOf<AudioTrack>()
            var recoverable: IntentSender?=null
            val remaining=mutableListOf<AudioTrack>()
            withContext(Dispatchers.IO) {
                for(t in tracksToDelete.distinctBy { it.uriString }) {
                    if(recoverable!=null) { remaining+=t; continue }
                    try {
                        val removed=when {
                            t.uri.scheme=="file" -> File(t.uri.path ?: "").delete()
                            t.uri.authority=="com.android.externalstorage.documents" -> DocumentFile.fromSingleUri(app,t.uri)?.delete()==true
                            else -> app.contentResolver.delete(t.uri,null,null)>0
                        }
                        if(removed) deleted+=t else if(Build.VERSION.SDK_INT>=30 && t.uri.authority=="media") confirm+=t else failed+=t
                    } catch(e: Exception) {
                        when {
                            Build.VERSION.SDK_INT==29 && e is RecoverableSecurityException -> { recoverable=e.userAction.actionIntent.intentSender; confirm+=t }
                            Build.VERSION.SDK_INT>=30 && t.uri.authority=="media" -> confirm+=t
                            else -> failed+=t
                        }
                    }
                }
            }
            purgeTracks(deleted)
            if(failed.isNotEmpty()) report("${failed.size} file(s) could not be deleted; their library data was kept")
            if(confirm.isNotEmpty()) {
                try {
                    val sender=recoverable ?: if(Build.VERSION.SDK_INT>=30) MediaStore.createDeleteRequest(app.contentResolver,confirm.map { it.uri }).intentSender else null
                    if(sender!=null) {
                        savedState["deleteUris"]=ArrayList(confirm.map { it.uriString })
                        savedState["deleteRemaining"]=ArrayList(remaining.map { it.uriString })
                        savedState["deleteRecoverable"]=recoverable!=null
                        onNeedUserConfirmation(sender)
                    }
                } catch(e: Exception) { savedState.remove<ArrayList<String>>("deleteUris"); report("Deletion confirmation failed: ${e.message}") }
            }
        }
    }

    fun onMediaStoreDeleteConfirmed(granted: Boolean, onNeedUserConfirmation: (IntentSender) -> Unit = {}) {
        val uris=savedState.remove<ArrayList<String>>("deleteUris")?.toSet() ?: return
        val remaining=savedState.remove<ArrayList<String>>("deleteRemaining")?.toSet().orEmpty()
        val recoverable=savedState.remove<Boolean>("deleteRecoverable")==true
        if(!granted) { report("Deletion cancelled; library data was kept"); return }
        viewModelScope.launch {
            val byUri=(_uiState.value.tracks+app.libraryScanner.loadCachedTracks()).associateBy { it.uriString }
            val tracks=uris.mapNotNull(byUri::get)
            if(recoverable) deleteTracksFromDisk(tracks+remaining.mapNotNull(byUri::get),onNeedUserConfirmation)
            else { purgeTracks(tracks); refreshLibrary(true) }
        }
    }

    private suspend fun purgeTracks(tracks: List<AudioTrack>) {
        if(tracks.isEmpty()) return
        val uris=tracks.map { it.uriString }.toSet()
        mediaController?.let { c ->
            (c.mediaItemCount-1 downTo 0).filter { PlaybackItems.source(c.getMediaItemAt(it)) in uris }.forEach(c::removeMediaItem)
        }
        preferences.removeReferences(uris)
        val next=_uiState.value.tracks.filterNot { it.uriString in uris }
        cachedTrackMapByUri=next.associateBy { it.uriString }
        _uiState.update { it.copy(tracks=next) }
        app.libraryScanner.saveCachedTracks(app.libraryScanner.cachedTracksSnapshot.filterNot { it.uriString in uris })
        mediaController?.let(::syncFromController)
    }

    fun saveTrackTagAndCover(
        track: AudioTrack,
        newTitle: String,
        newArtist: String,
        newAlbum: String,
        pickedCoverUri: Uri?,
        onResult: (Boolean) -> Unit = {}
    ) {
        viewModelScope.launch {
            val savedCoverPath = withContext(Dispatchers.IO) {
                if (pickedCoverUri != null) {
                    WalkmanArtworkProvider.saveCustomCoverFromUri(app, track.uriString, pickedCoverUri)
                } else {
                    preferences.tagOverrides.value[track.uriString]?.customArtPath
                }
            }

            if(pickedCoverUri!=null && savedCoverPath==null) { report("Unable to save the selected cover"); onResult(false); return@launch }
            val override = TrackTagOverride(
                title = newTitle.trim().takeIf { it.isNotBlank() },
                artist = newArtist.trim().takeIf { it.isNotBlank() },
                album = newAlbum.trim().takeIf { it.isNotBlank() },
                customArtPath = savedCoverPath
            )
            preferences.saveTagOverride(track.uriString, override)

            val updatedTracks = preferences.applyTagOverrides(app.libraryScanner.cachedTracksSnapshot)
            val updatedQueue = preferences.applyTagOverrides(_uiState.value.queue)
            cachedTrackMapByUri = withContext(Dispatchers.Default) { updatedTracks.associateBy { it.uriString } }
            val updatedCurrent = cachedTrackMapByUri[track.uriString]

            _uiState.update { state ->
                state.copy(
                    tracks = updatedTracks,
                    queue = updatedQueue,
                    currentTrack = if (state.currentTrack?.uriString == track.uriString) updatedCurrent else state.currentTrack
                )
            }

            mediaController?.let { controller ->
                for(index in 0 until controller.mediaItemCount) {
                    val item=controller.getMediaItemAt(index)
                    if(PlaybackItems.source(item)==track.uriString && updatedCurrent!=null)
                        controller.replaceMediaItem(index,PlaybackItems.create(updatedCurrent,item.mediaId))
                }
                syncFromController(controller)
            }
            onResult(true)
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    /**
     * Activity-level long-press volume key handler:
     * - Long press (>= 480ms): Vol+ skips Next, Vol- skips Previous (zero volume change)
     * - Single press or double press (< 480ms): adjusts media volume normally without skipping
     */
    fun onHardwareKeyEvent(event: KeyEvent): Boolean {
        val settings = preferences.settings.value

        if (event.keyCode == KeyEvent.KEYCODE_ASSIST || event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
            if(!BuildConfig.IS_HOME_LAUNCHER) return false
            if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) com.walkman.offline.hardware.AssistButtonDispatcher.press(app)
            return true
        }

        if (!settings.volumeDoubleTapSkipEnabled) return false
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }

        val isUp = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (localVolumeDetector.onKeyDown(isUp, event.repeatCount) == VolumeKeyDownOutcome.ARM_LONG_PRESS) {
                cancelPendingVolume()
                val generation = localVolumeDetector.currentGeneration()
                val runnable = Runnable {
                    when (localVolumeDetector.onLongPressTimeout(isUp, generation)) {
                        VolumeLongPressOutcome.SKIP_NEXT -> skipNext()
                        VolumeLongPressOutcome.SKIP_PREVIOUS -> skipPrevious()
                        VolumeLongPressOutcome.NONE -> Unit
                    }
                }
                pendingLongPressRunnable = runnable
                mainHandler.postDelayed(runnable, settings.volumeLongPressMs)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            if (!localVolumeDetector.ownsKey(isUp)) return true
            cancelPendingVolume()
            when (localVolumeDetector.onKeyUp(isUp)) {
                VolumeKeyUpOutcome.ADJUST_VOLUME_UP -> adjustMediaVolume(AudioManager.ADJUST_RAISE)
                VolumeKeyUpOutcome.ADJUST_VOLUME_DOWN -> adjustMediaVolume(AudioManager.ADJUST_LOWER)
                VolumeKeyUpOutcome.NONE -> Unit
            }
            return true
        }
        return false
    }

    fun resetHardwareKeys() { cancelPendingVolume(); localVolumeDetector.reset() }

    private fun cancelPendingAssist() {
        pendingAssistRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingAssistRunnable = null
    }

    private fun cancelPendingVolume() {
        pendingLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingLongPressRunnable = null
    }

    private fun adjustMediaVolume(direction: Int) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }

    private fun AudioTrack.toMediaItem(): MediaItem = PlaybackItems.create(this)

    override fun onCleared() {
        queueBuildJob?.cancel()
        runCatching { app.contentResolver.unregisterContentObserver(mediaObserver) }
        cancelPendingAssist()
        cancelPendingVolume()
        mediaController?.removeListener(playerListener)
        mediaController = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }

    data class SmartMix(
        val id: String,
        val name: String,
        val subtitle: String,
        val tracks: List<AudioTrack>
    )

    companion object {
        fun buildSmartMixes(
            tracks: List<AudioTrack>,
            playCounts: Map<String, Int>,
            nowSec: Long = System.currentTimeMillis() / 1000L
        ): List<SmartMix> {
            val top25 = tracks
                .filter { (playCounts[it.uriString] ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<AudioTrack> { playCounts[it.uriString] ?: 0 }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                )
                .take(25)

            val unplayed = tracks
                .filter { (playCounts[it.uriString] ?: 0) == 0 }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })

            val cutoffSec = nowSec - (14L * 86_400L)
            val recent14 = tracks
                .filter { it.addedAtSec >= cutoffSec }
                .sortedByDescending { it.addedAtSec }

            return listOf(
                SmartMix(
                    id = "smart_top_25",
                    name = "Top 25 Most Played",
                    subtitle = "Most replayed hits",
                    tracks = top25
                ),
                SmartMix(
                    id = "smart_unplayed",
                    name = "Unplayed Gems",
                    subtitle = "0 plays in library",
                    tracks = unplayed
                ),
                SmartMix(
                    id = "smart_recent_14d",
                    name = "Added Last 14 Days",
                    subtitle = "Fresh offline tracks",
                    tracks = recent14
                )
            )
        }

        fun <T> reorderList(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
            if (fromIndex == toIndex || fromIndex !in items.indices || toIndex !in items.indices) {
                return items
            }
            return items.toMutableList().apply {
                val moved = removeAt(fromIndex)
                add(toIndex, moved)
            }
        }

        fun sortTracks(
            tracks: List<AudioTrack>,
            sortBy: LibrarySortBy,
            ascending: Boolean,
            playCounts: Map<String, Int>
        ): List<AudioTrack> {
            val baseComparator: Comparator<AudioTrack> = when (sortBy) {
                LibrarySortBy.TITLE_AZ -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                LibrarySortBy.MOST_PLAYED -> compareBy<AudioTrack> { playCounts[it.uriString] ?: 0 }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
                LibrarySortBy.NEWLY_ADDED -> compareBy<AudioTrack> { it.addedAtSec }
                    .thenBy { it.id }
            }
            val sorted = tracks.sortedWith(baseComparator)
            return if (ascending) sorted else sorted.reversed()
        }
    }
}
