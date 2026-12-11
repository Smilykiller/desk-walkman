package net.oxog.phonebox.deskpanel

import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.util.LruCache
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.walkman.offline.WalkmanApplication
import com.walkman.offline.WalkmanViewModel
import com.walkman.offline.audio.TempoAnalyzer
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.LibrarySortBy
import com.walkman.offline.data.SmartTempoMode
import com.walkman.offline.data.TempoTier
import com.walkman.offline.data.TempoTierClassifier
import com.walkman.offline.playback.AudioOutputKind
import com.walkman.offline.playback.PlaybackItems
import com.walkman.offline.playback.WalkmanArtworkProvider
import com.walkman.offline.playback.WalkmanPlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.random.Random

/**
 * In-process bridge controller linking PhoneBox's WebView Walkman page to Walkman's
 * Media3 playback engine, audio routing, equalizer, sleep timer, playlists, and library scanner.
 */
class WalkmanPanelController(
    private val context: Context,
    private val onStateChanged: () -> Unit
) {
    private val app: WalkmanApplication
        get() = context.applicationContext as WalkmanApplication

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    @Volatile
    private var mediaController: MediaController? = null
    @Volatile
    private var libraryTracks: List<AudioTrack> = emptyList()
    @Volatile
    private var scanning: Boolean = false
    @Volatile
    private var started: Boolean = false

    private var stateJobs: Job? = null
    private var tempoJob: Job? = null
    private var scanJob: Job? = null
    private var watchJob: Job? = null
    private val queueSyncMutex = Mutex()
    private var mediaObserver: ContentObserver? = null
    private val pendingScan = Runnable { if (started) refreshLibrary(force = false, bypassFingerprint = true) }
    @Volatile
    private var hasScannedInSession: Boolean = false
    @Volatile
    private var lastLibraryFingerprint: String = ""
    @Volatile
    private var explicitSubsetQueue: Boolean = false
    private val artByteCache = object : LruCache<String, ByteArray>(24) {}
    @Volatile
    private var cachedTracksRef: List<AudioTrack>? = null
    private var cachedByUri: Map<String, AudioTrack> = emptyMap()
    @Volatile
    private var lastStateJson: String = "null"
    @Volatile
    private var activeTempoLabel: String = ""
    @Volatile
    private var activeTempoBuilding: Boolean = false
    @Volatile
    private var currentSortScope: String = "all"
    private var cachedQueueKey: String = ""
    private var cachedQueueStr: String = "[]"
    private var queueVer: Long = 0L
    private var timelineRev: Long = 0L
    private val pendingEmit = Runnable { if (started) onStateChanged() }

    private fun tracksByUri(): Map<String, AudioTrack> {
        val snap = libraryTracks
        if (snap !== cachedTracksRef) {
            cachedByUri = snap.associateBy { it.uriString }
            cachedTracksRef = snap
        }
        return cachedByUri
    }

    private fun <T> onMainSync(fallback: T, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).getOrDefault(fallback)
        }
        val latch = CountDownLatch(1)
        var result = fallback
        val posted = mainHandler.post {
            try {
                result = runCatching(block).getOrDefault(fallback)
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return fallback
        runCatching { latch.await(1500, TimeUnit.MILLISECONDS) }
        return result
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION
                )
            ) {
                timelineRev++
                emitNow()
            } else if (events.containsAny(
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED
                )
            ) {
                emitNow()
            } else {
                scheduleEmit()
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        connectController()
        startObservers()
        registerMediaObserver()
        startLibraryWatcher()
        refreshLibrary(force = libraryTracks.isEmpty(), bypassFingerprint = !hasScannedInSession)
    }

    fun stop() {
        started = false
        mainHandler.removeCallbacks(pendingEmit)
        mainHandler.removeCallbacks(pendingScan)
        unregisterMediaObserver()
        watchJob?.cancel()
        watchJob = null
        stateJobs?.cancel()
        stateJobs = null
    }

    fun destroy() {
        stop()
        scanJob?.cancel()
        tempoJob?.cancel()
        scope.cancel()
        mediaController?.removeListener(playerListener)
        mediaController = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    private fun scheduleEmit() {
        if (!started) return
        mainHandler.removeCallbacks(pendingEmit)
        mainHandler.postDelayed(pendingEmit, 80L)
    }

    private fun emitNow() {
        if (!started) return
        mainHandler.removeCallbacks(pendingEmit)
        onStateChanged()
    }

    private fun connectController() {
        if (controllerFuture != null) return
        val token = SessionToken(context, ComponentName(context, WalkmanPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener({
            runCatching {
                val controller = future.get()
                mediaController = controller
                controller.addListener(playerListener)
                if (controller.mediaItemCount == 0) {
                    controller.sendCustomCommand(
                        SessionCommand(WalkmanPlaybackService.CMD_TRANSPORT, Bundle.EMPTY),
                        Bundle().apply { putString("action", WalkmanPlaybackService.ACTION_RESTORE_QUEUE) }
                    )
                }
                if (!explicitSubsetQueue && libraryTracks.isNotEmpty() && !scanning && scanJob?.isActive != true) {
                    scope.launch {
                        kotlinx.coroutines.delay(500L)
                        if (started && !explicitSubsetQueue && !scanning && mediaController === controller) {
                            syncMissingTracksIntoQueue(controller, currentSortedLibrary())
                        }
                    }
                }
                scheduleEmit()
            }
        }, MoreExecutors.directExecutor())
    }

    private fun startObservers() {
        stateJobs?.cancel()
        stateJobs = scope.launch {
            launch { app.preferences.settings.collectLatest { scheduleEmit() } }
            launch { app.preferences.favoriteUris.collectLatest { scheduleEmit() } }
            launch { app.preferences.playlists.collectLatest { scheduleEmit() } }
            launch { app.equalizerController.eqState.collectLatest { scheduleEmit() } }
            launch { WalkmanPlaybackService.sleepTimerRemainingSec.collectLatest { scheduleEmit() } }
            launch { WalkmanPlaybackService.availableOutputs.collectLatest { scheduleEmit() } }
            launch { WalkmanPlaybackService.activeOutputRoute.collectLatest { scheduleEmit() } }
            launch { WalkmanPlaybackService.activeAudioFormatLabel.collectLatest { scheduleEmit() } }
        }
    }

    private fun registerMediaObserver() {
        if (mediaObserver != null) return
        val obs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                mainHandler.removeCallbacks(pendingScan)
                mainHandler.postDelayed(pendingScan, 1500L)
            }
        }
        mediaObserver = obs
        runCatching {
            context.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                obs
            )
        }
    }

    private fun unregisterMediaObserver() {
        mediaObserver?.let { obs ->
            runCatching { context.contentResolver.unregisterContentObserver(obs) }
        }
        mediaObserver = null
    }

    private fun startLibraryWatcher() {
        watchJob?.cancel()
        watchJob = scope.launch {
            while (started) {
                kotlinx.coroutines.delay(15_000L)
                if (!started || scanning) continue
                val fp = app.libraryScanner.quickLibraryFingerprint()
                if (fp != lastLibraryFingerprint) {
                    refreshLibrary(force = false, bypassFingerprint = true)
                }
            }
        }
    }

    private suspend fun syncMissingTracksIntoQueue(controller: MediaController, tracks: List<AudioTrack>) {
        if (tracks.isEmpty()) return
        queueSyncMutex.withLock {
            val uniqueTracks = tracks.distinctBy { it.uriString }
            val count = controller.mediaItemCount
            if (count == 0) {
                val items = withContext(Dispatchers.Default) { uniqueTracks.map { PlaybackItems.create(it) } }
                if (controller.mediaItemCount == 0) {
                    val lastUri = app.preferences.settings.value.lastPlayedUri
                    val startIdx = lastUri?.let { u -> uniqueTracks.indexOfFirst { it.uriString == u }.takeIf { it >= 0 } } ?: 0
                    val startPos = if (startIdx > 0 || lastUri == uniqueTracks.firstOrNull()?.uriString) {
                        app.preferences.settings.value.lastPlayedPositionMs.coerceAtLeast(0L)
                    } else 0L
                    controller.setMediaItems(items, startIdx, startPos)
                    controller.prepare()
                }
                return@withLock
            }

            // Detect any existing duplicate URIs or removed tracks in the controller, and append missing ones.
            val curIdx = controller.currentMediaItemIndex.takeIf { it in 0 until count } ?: 0
            val curUri = PlaybackItems.source(controller.getMediaItemAt(curIdx))
            val existingUris = HashSet<String>(count)
            val validUris = HashSet<String>(uniqueTracks.size)
            uniqueTracks.forEach { validUris.add(it.uriString) }
            var hasDuplicates = false
            var hasRemoved = false
            for (i in 0 until count) {
                val u = PlaybackItems.source(controller.getMediaItemAt(i))
                if (!existingUris.add(u)) hasDuplicates = true
                if (u !in validUris) hasRemoved = true
            }
            if (hasDuplicates || (hasRemoved && hasScannedInSession)) {
                val existingByUri = HashMap<String, androidx.media3.common.MediaItem>(existingUris.size)
                for (i in 0 until count) {
                    val it = controller.getMediaItemAt(i)
                    val u = PlaybackItems.source(it)
                    if (!existingByUri.containsKey(u)) existingByUri[u] = it
                }
                val restItems = withContext(Dispatchers.Default) {
                    uniqueTracks.asSequence()
                        .filter { it.uriString != curUri }
                        .map { existingByUri[it.uriString] ?: PlaybackItems.create(it) }
                        .toList()
                }
                if (curUri !in validUris && uniqueTracks.isNotEmpty()) {
                    val items = withContext(Dispatchers.Default) { uniqueTracks.map { PlaybackItems.create(it) } }
                    controller.setMediaItems(items, 0, 0L)
                    controller.prepare()
                } else {
                    if (curIdx > 0) controller.moveMediaItem(curIdx, 0)
                    controller.replaceMediaItems(1, controller.mediaItemCount, restItems)
                }
                return@withLock
            }

            val missingTracks = uniqueTracks.filter { it.uriString !in existingUris }
            if (missingTracks.isEmpty()) return@withLock
            val missingItems = withContext(Dispatchers.Default) {
                missingTracks.map { PlaybackItems.create(it) }
            }
            // Re-check synchronously after IO/Default dispatch so concurrent mutations never double-append.
            val liveCount = controller.mediaItemCount
            val liveUris = HashSet<String>(liveCount)
            for (i in 0 until liveCount) liveUris.add(PlaybackItems.source(controller.getMediaItemAt(i)))
            val finalAppend = missingItems.filter { liveUris.add(PlaybackItems.source(it)) }
            if (finalAppend.isNotEmpty()) {
                controller.addMediaItems(finalAppend)
            }
        }
    }

    fun refreshLibrary(force: Boolean = false, bypassFingerprint: Boolean = false) {
        onMainSync(Unit) {
            if (force) explicitSubsetQueue = false
            if (scanJob?.isActive == true && !force) return@onMainSync
            scanJob?.cancel()
            scanJob = scope.launch {
                if (libraryTracks.isEmpty()) {
                    val cached = withContext(Dispatchers.IO) { app.libraryScanner.loadCachedTracks() }
                    if (cached.isNotEmpty()) {
                        libraryTracks = cached
                        scheduleEmit()
                    }
                }
                val currentFp = app.libraryScanner.quickLibraryFingerprint()
                if (!force && !bypassFingerprint && hasScannedInSession && currentFp == lastLibraryFingerprint && libraryTracks.isNotEmpty()) {
                    return@launch
                }
                scanning = true
                scheduleEmit()
                try {
                    val scanned: List<AudioTrack> = withContext(Dispatchers.IO) {
                        app.libraryScanner.scanAllTracks(app.preferences.settings.value.safMusicTreeUri)
                    }
                    libraryTracks = scanned
                    hasScannedInSession = true
                    lastLibraryFingerprint = app.libraryScanner.quickLibraryFingerprint()
                    val controller = mediaController
                    if (controller != null && scanned.isNotEmpty() && (force || !explicitSubsetQueue)) {
                        syncMissingTracksIntoQueue(controller, currentSortedLibrary())
                    }
                } finally {
                    scanning = false
                    scheduleEmit()
                }
            }
        }
    }

    fun stateJson(): String = onMainSync(lastStateJson) {
        buildStateJsonOnMain().also { lastStateJson = it }
    }

    private fun currentSortedLibrary(): List<AudioTrack> {
        val settings = app.preferences.settings.value
        return WalkmanViewModel.sortTracks(
            tracks = libraryTracks,
            sortBy = settings.librarySortBy,
            ascending = settings.librarySortAscending,
            playCounts = app.preferences.playCounts.value
        )
    }

    private fun buildShuffledOrder(controller: MediaController): List<Int> {
        val count = controller.mediaItemCount
        if (count <= 0) return emptyList()
        if (!controller.shuffleModeEnabled) return (0 until count).toList()
        val timeline = controller.currentTimeline
        if (timeline.isEmpty || timeline.windowCount != count) return (0 until count).toList()
        val ordered = ArrayList<Int>(count)
        val seen = BooleanArray(count)
        var idx = timeline.getFirstWindowIndex(true)
        var steps = 0
        while (idx != C.INDEX_UNSET && idx in 0 until count && !seen[idx] && steps < count) {
            seen[idx] = true
            ordered.add(idx)
            idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true)
            steps++
        }
        for (i in 0 until count) {
            if (!seen[i]) ordered.add(i)
        }
        return ordered
    }

    private fun buildQueueSnapshot(
        controller: MediaController?,
        settings: com.walkman.offline.data.WalkmanSettings,
        favs: Set<String>,
        byUri: Map<String, AudioTrack>
    ) {
        val count = controller?.mediaItemCount ?: 0
        val timelineSig = if (controller != null && count > 0) {
            val tl = controller.currentTimeline
            val firstShuf = if (settings.shuffleEnabled && !tl.isEmpty) tl.getFirstWindowIndex(true) else 0
            val firstId = controller.getMediaItemAt(0).mediaId
            val lastId = controller.getMediaItemAt(count - 1).mediaId
            "$count|${settings.shuffleEnabled}|$firstShuf|$firstId|$lastId|$timelineRev|${favs.size}|${favs.hashCode()}|${libraryTracks.size}"
        } else {
            "0|${favs.size}|${libraryTracks.size}"
        }

        if (timelineSig == cachedQueueKey) return
        cachedQueueKey = timelineSig
        queueVer++
        val arr = JSONArray()
        if (controller != null && count > 0) {
            val order = buildShuffledOrder(controller)
            order.forEachIndexed { displayPos, i ->
                val item = controller.getMediaItemAt(i)
                val uriStr = PlaybackItems.source(item)
                val track = byUri[uriStr]
                val md = item.mediaMetadata
                arr.put(JSONObject().apply {
                    put("idx", i)
                    put("pos", displayPos)
                    put("uri", uriStr)
                    put("title", md.title?.toString()?.takeIf { it.isNotBlank() } ?: track?.title ?: "Track ${i + 1}")
                    put("artist", md.artist?.toString()?.takeIf { it.isNotBlank() } ?: track?.artist ?: "")
                    put("folder", track?.folderName ?: "")
                    put("durationMs", track?.durationMs ?: 0L)
                    put("favorite", uriStr in favs)
                })
            }
        }
        cachedQueueStr = arr.toString()
    }

    fun queueJson(): String = onMainSync(cachedQueueStr) {
        buildQueueSnapshot(mediaController, app.preferences.settings.value, app.preferences.favoriteUris.value, tracksByUri())
        cachedQueueStr
    }

    private fun buildStateJsonOnMain(): String {
        val controller = mediaController
        val settings = app.preferences.settings.value
        val favs = app.preferences.favoriteUris.value
        val byUri = tracksByUri()
        val outputs = WalkmanPlaybackService.availableOutputs.value
        val activeOutput = outputs.firstOrNull { it.isActive }
        val eq = app.equalizerController.eqState.value

        val currentIdx = controller?.currentMediaItemIndex?.takeIf { it in 0 until (controller.mediaItemCount) } ?: -1
        val currentItem = if (currentIdx >= 0) controller?.currentMediaItem else null
        val currentUri = currentItem?.let { PlaybackItems.source(it) }
        val matchedTrack = currentUri?.let { byUri[it] } ?: if (currentIdx < 0 && libraryTracks.isNotEmpty()) {
            settings.lastPlayedUri?.let { byUri[it] } ?: libraryTracks.firstOrNull()
        } else null

        val isPlaying = controller?.isPlaying == true
        val playWhenReady = controller?.playWhenReady == true
        val rawPos = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val rawDur = controller?.duration?.takeIf { it > 0L } ?: matchedTrack?.durationMs ?: 0L

        val currentObj = if (currentItem != null || matchedTrack != null) {
            val md: MediaMetadata? = currentItem?.mediaMetadata
            val title = md?.title?.toString()?.takeIf { it.isNotBlank() } ?: matchedTrack?.title ?: "Unknown Track"
            val artist = md?.artist?.toString()?.takeIf { it.isNotBlank() } ?: matchedTrack?.artist ?: "Unknown Artist"
            val album = md?.albumTitle?.toString()?.takeIf { it.isNotBlank() } ?: matchedTrack?.album ?: ""
            val uriStr = currentUri ?: matchedTrack?.uriString ?: ""
            val artUriStr = md?.artworkUri?.toString() ?: matchedTrack?.albumArtUriString ?: ""
            JSONObject().apply {
                put("uri", uriStr)
                put("title", title)
                put("artist", artist)
                put("album", album)
                put("artUri", artUriStr)
                put("artKey", if (uriStr.isNotEmpty()) "$uriStr|$artUriStr" else "")
                put("format", matchedTrack?.formatLabel ?: "")
                put("favorite", uriStr.isNotEmpty() && uriStr in favs)
            }
        } else null

        buildQueueSnapshot(controller, settings, favs, byUri)

        val outputsArr = JSONArray()
        outputs.forEach { opt ->
            outputsArr.put(JSONObject().apply {
                put("id", opt.deviceId)
                put("label", opt.label)
                put("subtitle", opt.subtitle)
                put("kind", opt.kind.name)
                put("active", opt.isActive)
            })
        }

        val presetsArr = JSONArray()
        app.equalizerController.presets.forEachIndexed { idx, p ->
            presetsArr.put(JSONObject().apply {
                put("idx", idx)
                put("name", p.name)
                put("bands", JSONArray(p.bandLevelsMb))
                put("bass", p.bassBoostStrength)
            })
        }

        val eqObj = JSONObject().apply {
            put("enabled", settings.eqEnabled)
            put("presetIndex", settings.eqPresetIndex)
            put("bands", JSONArray(settings.eqBandLevelsMb))
            put("centers", JSONArray(eq.bandCenterHz))
            put("minMb", eq.minLevelMb)
            put("maxMb", eq.maxLevelMb)
            put("bass", settings.bassBoostStrength)
            put("available", eq.equalizerAvailable)
            put("presets", presetsArr)
        }

        val formatBadge = WalkmanPlaybackService.activeAudioFormatLabel.value.ifBlank {
            matchedTrack?.formatLabel ?: "OFFLINE"
        }

        return JSONObject().apply {
            put("hasPermission", app.libraryScanner.canReadSharedAudio())
            put("hasFullStorageAccess", app.libraryScanner.canReadFullStorage())
            put("scanning", scanning)
            put("libraryCount", libraryTracks.size)
            put("isPlaying", isPlaying)
            put("playWhenReady", playWhenReady)
            put("positionMs", rawPos)
            put("durationMs", rawDur)
            put("sampleAt", SystemClock.elapsedRealtime())
            put("speed", settings.playbackSpeed.toDouble())
            put("shuffle", settings.shuffleEnabled)
            put("smartTempoLabel", activeTempoLabel)
            put("tempoBuilding", activeTempoBuilding)
            put("sortBy", settings.librarySortBy.name)
            put("sortAsc", settings.librarySortAscending)
            put("sortScope", currentSortScope)
            put("queueVer", queueVer)
            put("currentIdx", currentIdx)
            put("queueCount", controller?.mediaItemCount ?: 0)
            put("repeat", settings.repeatMode)
            put("sleepRemainingSec", WalkmanPlaybackService.sleepTimerRemainingSec.value)
            put("activeOutputRoute", WalkmanPlaybackService.activeOutputRoute.value)
            put("activeOutputKind", (activeOutput?.kind ?: AudioOutputKind.SPEAKER).name)
            put("formatBadge", formatBadge)
            put("current", currentObj ?: JSONObject.NULL)
            put("outputs", outputsArr)
            put("eq", eqObj)
        }.toString()
    }

    fun artworkBytes(uriString: String, artUriString: String?): ByteArray? {
        if (uriString.isBlank()) return null
        val trackUri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        if (trackUri.scheme !in setOf("content", "file")) return null
        val cacheKey = "$uriString|${artUriString.orEmpty()}"
        artByteCache.get(cacheKey)?.let { return it }
        val artUri = artUriString?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val bmp = WalkmanArtworkProvider.loadTrackBitmap(context, trackUri, artUri, maxDim = 192) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        val bytes = out.toByteArray()
        artByteCache.put(cacheKey, bytes)
        return bytes
    }

    fun artworkDataUrl(uriString: String, artUriString: String?): String {
        val bytes = artworkBytes(uriString, artUriString) ?: return ""
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun playlistsJson(): String {
        val tracks = libraryTracks
        val favs = app.preferences.favoriteUris.value
        val counts = app.preferences.playCounts.value
        val recent = app.preferences.recentTrackUris.value
        val userPlaylists = app.preferences.playlists.value
        val nowSec = System.currentTimeMillis() / 1000L
        val byUri = tracksByUri()

        val arr = JSONArray()
        arr.put(JSONObject().apply {
            put("id", "smart:all")
            put("name", "All Local Songs")
            put("kind", "smart")
            put("count", tracks.size)
        })
        arr.put(JSONObject().apply {
            put("id", "smart:favorites")
            put("name", "Favorites")
            put("kind", "smart")
            put("count", tracks.count { it.uriString in favs })
        })
        arr.put(JSONObject().apply {
            put("id", "smart:top25")
            put("name", "Top 25 Most Played")
            put("kind", "smart")
            put("count", tracks.count { (counts[it.uriString] ?: 0) > 0 }.coerceAtMost(25))
        })
        arr.put(JSONObject().apply {
            put("id", "smart:recent")
            put("name", "Recently Played")
            put("kind", "smart")
            put("count", recent.count { it in byUri })
        })
        arr.put(JSONObject().apply {
            put("id", "smart:added14")
            put("name", "Added Last 14 Days")
            put("kind", "smart")
            put("count", tracks.count { it.addedAtSec >= nowSec - 14L * 86_400L })
        })
        userPlaylists.forEach { pl ->
            arr.put(JSONObject().apply {
                put("id", "user:${pl.id}")
                put("name", pl.name)
                put("kind", "user")
                put("count", pl.trackUris.count { it in byUri })
            })
        }
        return arr.toString()
    }

    private fun resolvePlaylistTracks(playlistId: String): List<AudioTrack> {
        val tracks = currentSortedLibrary()
        if (tracks.isEmpty()) return emptyList()
        val favs = app.preferences.favoriteUris.value
        val counts = app.preferences.playCounts.value
        val recent = app.preferences.recentTrackUris.value
        val byUri = tracksByUri()
        val nowSec = System.currentTimeMillis() / 1000L
        val settings = app.preferences.settings.value

        val raw: List<AudioTrack> = when {
            playlistId == "smart:all" -> tracks
            playlistId == "smart:favorites" -> tracks.filter { it.uriString in favs }
            playlistId == "smart:top25" -> tracks.filter { (counts[it.uriString] ?: 0) > 0 }
                .sortedByDescending { counts[it.uriString] ?: 0 }.take(25)
            playlistId == "smart:recent" -> recent.mapNotNull { byUri[it] }
            playlistId == "smart:added14" -> tracks.filter { it.addedAtSec >= nowSec - 14L * 86_400L }
            playlistId.startsWith("user:") -> {
                val id = playlistId.removePrefix("user:")
                val pl = app.preferences.playlists.value.firstOrNull { it.id == id }
                pl?.trackUris?.distinct()?.mapNotNull { byUri[it] }.orEmpty()
            }
            else -> emptyList()
        }
        if (currentSortScope == "all" || currentSortScope == "playlists") {
            return WalkmanViewModel.sortTracks(raw, settings.librarySortBy, settings.librarySortAscending, counts)
        }
        return raw
    }

    fun playPlaylist(playlistId: String, startIndex: Int = 0): Boolean = onMainSync(false) {
        val target = resolvePlaylistTracks(playlistId)
        if (target.isEmpty()) return@onMainSync false
        explicitSubsetQueue = playlistId != "smart:all"
        playQueue(target, startIndex.coerceIn(0, target.lastIndex), clearTempoLabel = true)
        true
    }

    fun playlistTracksJson(playlistId: String): String = onMainSync("[]") {
        val list = resolvePlaylistTracks(playlistId)
        val favs = app.preferences.favoriteUris.value
        val counts = app.preferences.playCounts.value
        val arr = JSONArray()
        list.forEachIndexed { idx, t ->
            arr.put(JSONObject().apply {
                put("idx", idx)
                put("uri", t.uriString)
                put("title", t.title)
                put("artist", t.artist)
                put("album", t.album)
                put("durationMs", t.durationMs)
                put("plays", counts[t.uriString] ?: 0)
                put("favorite", t.uriString in favs)
            })
        }
        arr.toString()
    }

    fun createPlaylist(name: String, initialTrackUri: String = ""): String = onMainSync("[]") {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) {
            app.preferences.createPlaylist(trimmed)
            if (initialTrackUri.isNotBlank()) {
                app.preferences.playlists.value.lastOrNull { it.name == trimmed }?.let { created ->
                    app.preferences.addTrackToPlaylist(created.id, initialTrackUri)
                }
            }
            emitNow()
        }
        playlistsJson()
    }

    fun playlistsForTrackJson(trackUri: String): String = onMainSync("[]") {
        val byUri = tracksByUri()
        val arr = JSONArray()
        app.preferences.playlists.value.forEach { pl ->
            arr.put(JSONObject().apply {
                put("id", pl.id)
                put("name", pl.name)
                put("count", pl.trackUris.count { it in byUri })
                put("hasTrack", trackUri.isNotBlank() && trackUri in pl.trackUris)
            })
        }
        arr.toString()
    }

    fun toggleTrackInPlaylist(playlistId: String, trackUri: String): Boolean = onMainSync(false) {
        if (trackUri.isBlank()) return@onMainSync false
        if (playlistId == "smart:favorites") {
            app.preferences.toggleFavorite(trackUri)
            emitNow()
            return@onMainSync true
        }
        val cleanId = playlistId.removePrefix("user:")
        val pl = app.preferences.playlists.value.firstOrNull { it.id == cleanId } ?: return@onMainSync false
        if (trackUri in pl.trackUris) {
            app.preferences.removeTrackFromPlaylist(cleanId, trackUri)
        } else {
            app.preferences.addTrackToPlaylist(cleanId, trackUri)
        }
        emitNow()
        true
    }

    fun setSort(sortByName: String, ascending: Boolean, scopeName: String): Boolean = onMainSync(false) {
        val sortBy = runCatching { LibrarySortBy.valueOf(sortByName) }.getOrDefault(LibrarySortBy.TITLE_AZ)
        val cleanScope = when (scopeName) {
            "queue", "playlists", "library" -> scopeName
            else -> "all"
        }
        currentSortScope = cleanScope
        app.preferences.update { it.copy(librarySortBy = sortBy, librarySortAscending = ascending) }

        val controller = mediaController
        if ((cleanScope == "all" || cleanScope == "queue") && controller != null && controller.mediaItemCount > 0) {
            scope.launch {
                queueSyncMutex.withLock {
                    if (controller.mediaItemCount <= 0) return@withLock
                    val byUri = tracksByUri()
                    val counts = app.preferences.playCounts.value
                    val count = controller.mediaItemCount
                    val currentIdx = controller.currentMediaItemIndex.takeIf { it in 0 until count } ?: 0
                    val curItem = controller.getMediaItemAt(currentIdx)
                    val curUri = PlaybackItems.source(curItem)
                    val existingByUri = HashMap<String, androidx.media3.common.MediaItem>(count)

                    val queueTracks = buildList {
                        val seen = HashSet<String>(count)
                        for (i in 0 until count) {
                            val item = controller.getMediaItemAt(i)
                            val uriStr = PlaybackItems.source(item)
                            if (!existingByUri.containsKey(uriStr)) existingByUri[uriStr] = item
                            if (!seen.add(uriStr)) continue
                            add(
                                byUri[uriStr] ?: AudioTrack(
                                    id = i.toLong(),
                                    uriString = uriStr,
                                    filePath = uriStr,
                                    title = item.mediaMetadata.title?.toString() ?: "Track ${i + 1}",
                                    artist = item.mediaMetadata.artist?.toString() ?: "Unknown Artist",
                                    album = item.mediaMetadata.albumTitle?.toString() ?: "",
                                    albumArtUriString = null,
                                    folderPath = "",
                                    folderName = "",
                                    storageVolume = "Internal",
                                    durationMs = 0L,
                                    formatLabel = "",
                                    sizeBytes = 0L,
                                    lastModifiedSec = 0L
                                )
                            )
                        }
                    }
                    val sorted = WalkmanViewModel.sortTracks(queueTracks, sortBy, ascending, counts)
                    val targetIdx = sorted.indexOfFirst { it.uriString == curUri }.coerceAtLeast(0)
                    activeTempoLabel = ""
                    controller.shuffleModeEnabled = false
                    app.preferences.update { it.copy(shuffleEnabled = false) }
                    val beforeItems = if (targetIdx > 0) sorted.subList(0, targetIdx).map { existingByUri[it.uriString] ?: PlaybackItems.create(it) } else emptyList()
                    val afterItems = if (targetIdx + 1 < sorted.size) sorted.subList(targetIdx + 1, sorted.size).map { existingByUri[it.uriString] ?: PlaybackItems.create(it) } else emptyList()
                    if (currentIdx > 0) controller.moveMediaItem(currentIdx, 0)
                    controller.replaceMediaItems(1, controller.mediaItemCount, afterItems)
                    if (beforeItems.isNotEmpty()) controller.addMediaItems(0, beforeItems)
                }
                emitNow()
            }
        } else {
            emitNow()
        }
        true
    }

    fun applyShuffleMode(modeId: String): Boolean = onMainSync(false) {
        val controller = mediaController ?: run {
            connectController()
            return@onMainSync false
        }
        if (modeId == "random") {
            activeTempoLabel = ""
            if (controller.mediaItemCount == 0 && libraryTracks.isNotEmpty()) {
                val tracks = currentSortedLibrary().shuffled()
                playQueue(tracks, 0, clearTempoLabel = true)
            } else {
                controller.sendCustomCommand(
                    SessionCommand(WalkmanPlaybackService.CMD_TOGGLE_SHUFFLE, Bundle.EMPTY),
                    Bundle().apply { putBoolean(WalkmanPlaybackService.EXTRA_FORCE_SHUFFLE, true) }
                )
            }
            emitNow()
            return@onMainSync true
        }

        val sourceTracks = currentQueueTracksOrLibrary(controller)
        if (sourceTracks.isEmpty()) return@onMainSync false
        tempoJob?.cancel()
        activeTempoBuilding = true
        emitNow()

        tempoJob = scope.launch {
            try {
                val analyzed = withContext(Dispatchers.IO) {
                    var decodeBudget = 4
                    sourceTracks.map { track ->
                        val cacheKey = "${track.uriString}|${track.sizeBytes}|${track.lastModifiedSec}"
                        val cached = app.preferences.getCachedTempo(cacheKey)
                        if (cached != null) {
                            track.copy(
                                energyScore = cached.energyScore,
                                estimatedBpm = cached.estimatedBpm,
                                tempoTier = TempoTierClassifier.classify(cached.energyScore)
                            )
                        } else if (decodeBudget > 0) {
                            decodeBudget--
                            val stats = TempoAnalyzer.analyzeTrack(app, track, app.preferences)
                            track.copy(
                                energyScore = stats.energyScore,
                                estimatedBpm = stats.estimatedBpm,
                                tempoTier = stats.tier
                            )
                        } else {
                            val titleLower = "${track.title} ${track.album}".lowercase()
                            val energy = when {
                                listOf("ambient", "chill", "lullaby", "piano", "acoustic", "sleep", "slow", "sad", "melody").any { it in titleLower } -> 0.24f
                                listOf("rock", "metal", "edm", "dance", "remix", "fast", "run", "power", "beat", "party", "kuthu", "mass").any { it in titleLower } -> 0.82f
                                else -> (0.28f + (abs(track.title.hashCode()) % 50) / 100f).coerceIn(0.25f, 0.78f)
                            }
                            track.copy(
                                energyScore = energy,
                                estimatedBpm = (68 + (energy * 95)).toInt(),
                                tempoTier = TempoTierClassifier.classify(energy)
                            )
                        }
                    }
                }

                val (label, arranged) = when (modeId) {
                    "smart:CALM_TO_ENERGETIC" -> {
                        explicitSubsetQueue = false
                        app.preferences.update { it.copy(smartTempoMode = SmartTempoMode.CALM_TO_ENERGETIC) }
                        "Slow → Fast" to TempoAnalyzer.sortSmartTempoQueue(analyzed, SmartTempoMode.CALM_TO_ENERGETIC)
                    }
                    "smart:ENERGETIC_TO_CALM" -> {
                        explicitSubsetQueue = false
                        app.preferences.update { it.copy(smartTempoMode = SmartTempoMode.ENERGETIC_TO_CALM) }
                        "Fast → Slow" to TempoAnalyzer.sortSmartTempoQueue(analyzed, SmartTempoMode.ENERGETIC_TO_CALM)
                    }
                    "smart:WAVE" -> {
                        explicitSubsetQueue = false
                        app.preferences.update { it.copy(smartTempoMode = SmartTempoMode.WAVE) }
                        "Wave Mood" to TempoAnalyzer.sortSmartTempoQueue(analyzed, SmartTempoMode.WAVE)
                    }
                    "smart:MOOD_CALM" -> {
                        explicitSubsetQueue = true
                        val filtered = analyzed.filter { it.tempoTier == TempoTier.CALM }
                            .ifEmpty { analyzed.sortedBy { it.energyScore ?: 0.5f }.take((analyzed.size / 3).coerceAtLeast(1)) }
                        "Chill Mood" to filtered.shuffled(Random.Default).sortedBy { it.energyScore ?: 0.3f }
                    }
                    "smart:MOOD_GROOVE" -> {
                        explicitSubsetQueue = true
                        val filtered = analyzed.filter { it.tempoTier == TempoTier.GROOVE }
                            .ifEmpty {
                                val s = analyzed.sortedBy { it.energyScore ?: 0.5f }
                                s.subList(s.size / 4, ((s.size * 3) / 4).coerceAtLeast(1))
                            }
                        "Groove Mood" to filtered.shuffled(Random.Default)
                    }
                    "smart:MOOD_PEAK" -> {
                        explicitSubsetQueue = true
                        val filtered = analyzed.filter { it.tempoTier == TempoTier.ENERGETIC }
                            .ifEmpty { analyzed.sortedByDescending { it.energyScore ?: 0.5f }.take((analyzed.size / 3).coerceAtLeast(1)) }
                        "Peak Mood" to filtered.shuffled(Random.Default).sortedByDescending { it.energyScore ?: 0.8f }
                    }
                    else -> {
                        explicitSubsetQueue = false
                        "Smart Tempo" to TempoAnalyzer.sortSmartTempoQueue(analyzed, SmartTempoMode.CALM_TO_ENERGETIC)
                    }
                }

                activeTempoLabel = label
                controller.shuffleModeEnabled = false
                if (controller.mediaItemCount > 0) {
                    queueSyncMutex.withLock {
                        val count = controller.mediaItemCount
                        if (count > 0) {
                            val curIdx = controller.currentMediaItemIndex.takeIf { it in 0 until count } ?: 0
                            val curUri = PlaybackItems.source(controller.getMediaItemAt(curIdx))
                            val existingByUri = HashMap<String, androidx.media3.common.MediaItem>(count)
                            for (i in 0 until count) {
                                val it = controller.getMediaItemAt(i)
                                val u = PlaybackItems.source(it)
                                if (!existingByUri.containsKey(u)) existingByUri[u] = it
                            }
                            val restItems = withContext(Dispatchers.Default) {
                                arranged.asSequence()
                                    .filter { it.uriString != curUri }
                                    .distinctBy { it.uriString }
                                    .map { existingByUri[it.uriString] ?: PlaybackItems.create(it) }
                                    .toList()
                            }
                            if (curIdx > 0) controller.moveMediaItem(curIdx, 0)
                            controller.replaceMediaItems(1, controller.mediaItemCount, restItems)
                            app.preferences.update { it.copy(shuffleEnabled = true) }
                        }
                    }
                } else {
                    app.preferences.update { it.copy(shuffleEnabled = false) }
                    playQueue(arranged, 0, clearTempoLabel = false)
                }
            } finally {
                activeTempoBuilding = false
                emitNow()
            }
        }
        true
    }

    private fun currentQueueTracksOrLibrary(controller: MediaController): List<AudioTrack> {
        val sortedLib = currentSortedLibrary()
        if (!explicitSubsetQueue && sortedLib.isNotEmpty()) return sortedLib
        val byUri = tracksByUri()
        if (controller.mediaItemCount == 0) return sortedLib
        val resolved = (0 until controller.mediaItemCount).mapNotNull { i ->
            byUri[PlaybackItems.source(controller.getMediaItemAt(i))]
        }
        return if (resolved.isNotEmpty()) resolved else sortedLib
    }

    private fun playQueue(tracks: List<AudioTrack>, startIndex: Int = 0, clearTempoLabel: Boolean = true) {
        val controller = mediaController ?: run {
            connectController()
            return
        }
        val uniqueTracks = tracks.distinctBy { it.uriString }
        if (uniqueTracks.isEmpty()) return
        if (clearTempoLabel) activeTempoLabel = ""
        scope.launch {
            queueSyncMutex.withLock {
                val items = withContext(Dispatchers.Default) { uniqueTracks.map { PlaybackItems.create(it) } }
                controller.setMediaItems(items, startIndex.coerceIn(0, uniqueTracks.lastIndex), 0L)
                controller.prepare()
                controller.play()
            }
            emitNow()
        }
    }

    fun action(name: String, arg: String = ""): Boolean = onMainSync(false) {
        val controller = mediaController
        when (name) {
            "playpause" -> {
                if (controller == null) { connectController(); return@onMainSync false }
                if (controller.playWhenReady) controller.pause()
                else if (controller.mediaItemCount == 0 && libraryTracks.isNotEmpty()) playQueue(currentSortedLibrary(), 0)
                else {
                    if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                    controller.play()
                }
            }
            "next" -> {
                if (controller == null) return@onMainSync false
                if (controller.hasNextMediaItem()) {
                    controller.seekToNextMediaItem()
                    if (!controller.playWhenReady) controller.play()
                }
            }
            "prev" -> {
                if (controller == null) return@onMainSync false
                if (controller.currentPosition > 3_500L) controller.seekTo(0L)
                else if (controller.hasPreviousMediaItem()) controller.seekToPreviousMediaItem()
                else controller.seekTo(0L)
            }
            "seek" -> {
                val ms = arg.toDoubleOrNull()?.toLong()?.coerceAtLeast(0L) ?: return@onMainSync false
                controller?.seekTo(ms)
            }
            "playIndex" -> {
                val idx = arg.toIntOrNull() ?: return@onMainSync false
                if (controller != null && idx in 0 until controller.mediaItemCount) {
                    controller.seekToDefaultPosition(idx)
                    controller.play()
                } else if (idx in libraryTracks.indices) {
                    playQueue(libraryTracks, idx)
                }
            }
            "removeQueueIndex" -> {
                val idx = arg.toIntOrNull() ?: return@onMainSync false
                if (controller != null && idx in 0 until controller.mediaItemCount && idx != controller.currentMediaItemIndex) {
                    controller.removeMediaItem(idx)
                }
            }
            "shuffle" -> {
                activeTempoLabel = ""
                controller?.sendCustomCommand(
                    SessionCommand(WalkmanPlaybackService.CMD_TOGGLE_SHUFFLE, Bundle.EMPTY),
                    Bundle.EMPTY
                )
            }
            "repeat" -> {
                val next = when (app.preferences.settings.value.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                app.preferences.update { it.copy(repeatMode = next) }
                controller?.repeatMode = next
            }
            "favorite" -> {
                val targetUri = arg.ifBlank {
                    controller?.currentMediaItem?.let { PlaybackItems.source(it) }
                        ?: app.preferences.settings.value.lastPlayedUri.orEmpty()
                }
                if (targetUri.isNotEmpty()) app.preferences.toggleFavorite(targetUri)
            }
            "speed" -> {
                val spd = arg.toFloatOrNull()?.coerceIn(0.5f, 2.0f) ?: return@onMainSync false
                app.preferences.update { it.copy(playbackSpeed = spd, highResolutionOutput = false) }
                controller?.playbackParameters = PlaybackParameters(spd)
            }
            "playAll" -> {
                explicitSubsetQueue = false
                val sorted = currentSortedLibrary()
                if (sorted.isNotEmpty()) playQueue(sorted, 0)
            }
            "scan" -> {
                explicitSubsetQueue = false
                refreshLibrary(force = true)
            }
            else -> return@onMainSync false
        }
        emitNow()
        true
    }

    fun selectOutput(deviceId: Int): Boolean = onMainSync(false) {
        val controller = mediaController ?: return@onMainSync false
        val args = Bundle().apply { putInt(WalkmanPlaybackService.EXTRA_AUDIO_DEVICE_ID, deviceId) }
        controller.sendCustomCommand(
            SessionCommand(WalkmanPlaybackService.CMD_SELECT_AUDIO_OUTPUT, Bundle.EMPTY),
            args
        )
        scheduleEmit()
        true
    }

    fun setSleepTimer(minutes: Int): Boolean = onMainSync(false) {
        val controller = mediaController ?: return@onMainSync false
        val args = Bundle().apply { putInt(WalkmanPlaybackService.EXTRA_MINUTES, minutes) }
        controller.sendCustomCommand(
            SessionCommand(WalkmanPlaybackService.CMD_SET_SLEEP_TIMER, Bundle.EMPTY),
            args
        )
        scheduleEmit()
        true
    }

    fun setEqualizer(enabled: Boolean, presetIndex: Int, bandsJson: String, bassBoost: Int): Boolean = onMainSync(false) {
        val bands = runCatching {
            val arr = JSONArray(bandsJson)
            buildList { for (i in 0 until arr.length()) add(arr.getInt(i)) }
        }.getOrDefault(app.preferences.settings.value.eqBandLevelsMb)
        app.preferences.update {
            it.copy(
                eqEnabled = enabled,
                eqPresetIndex = presetIndex,
                eqBandLevelsMb = bands,
                bassBoostStrength = bassBoost.coerceIn(0, 1000)
            )
        }
        mediaController?.sendCustomCommand(
            SessionCommand(WalkmanPlaybackService.CMD_APPLY_EQ, Bundle.EMPTY),
            Bundle.EMPTY
        )
        scheduleEmit()
        true
    }

    fun audioJson(): String = PhoneMediaMonitor.audioJson(context)

    fun setVolume(percent: Int): Boolean = PhoneMediaMonitor.setVolume(context, percent)

    fun toggleMute(): Boolean = PhoneMediaMonitor.toggleMute(context)
}
