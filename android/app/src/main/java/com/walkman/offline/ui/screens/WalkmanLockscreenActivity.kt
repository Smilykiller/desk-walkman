package com.walkman.offline.ui.screens

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import com.walkman.offline.playback.WalkmanArtworkProvider
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.walkman.offline.WalkmanApplication
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.LyricsRepository
import com.walkman.offline.data.TrackLyrics
import com.walkman.offline.hardware.rememberConnectivityStatus
import com.walkman.offline.playback.WalkmanPlaybackService
import com.walkman.offline.ui.components.LyricsOverlayControls
import com.walkman.offline.ui.components.OfflineLyricsView
import com.walkman.offline.ui.components.PolishedMissingArtworkPlaceholder
import com.walkman.offline.ui.theme.WalkmanColors
import com.walkman.offline.ui.theme.WalkmanTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Full-screen Sony Signature pure-black OLED Lockscreen player shown over the keyguard
 * on screen wake when Walkman playback is active. Features live clock, battery/connectivity,
 * swipeable album art, transport controls, Favorite/Shuffle, proximity pocket guard, and
 * auto-dim after 12s of inactivity.
 */
class WalkmanLockscreenActivity : ComponentActivity(), SensorEventListener {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController by mutableStateOf<MediaController?>(null)
    private var isPlayingState by mutableStateOf(false)
    private var positionMsState by mutableLongStateOf(0L)
    private var durationMsState by mutableLongStateOf(0L)
    private var activeTrackUriState by mutableStateOf<String?>(null)
    private var fallbackTitleState by mutableStateOf("")
    private var fallbackArtistState by mutableStateOf("")
    private var fallbackArtUriState by mutableStateOf<Uri?>(null)
    private var cachedTracksByUri by mutableStateOf<Map<String, AudioTrack>>(emptyMap())

    private var sensorManager: SensorManager? = null
    private var proximitySensor: Sensor? = null
    private var isPocketCovered by mutableStateOf(false)

    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleDimRunnable = Runnable {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setWindowBrightness(0.04f)
    }

    private val lockPlayerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mediaController?.let { syncControllerState(it) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaController?.let { syncControllerState(it) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            mediaController?.let { syncControllerState(it) }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT -> finishQuietly()
                Intent.ACTION_SCREEN_OFF -> {
                    idleHandler.removeCallbacks(idleDimRunnable)
                    isPocketCovered = false
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                Intent.ACTION_SCREEN_ON -> resetIdleTimer()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

        val app = application as WalkmanApplication
        val snapshot = app.libraryScanner.cachedTracksSnapshot
        if (snapshot.isNotEmpty()) {
            cachedTracksByUri = snapshot.associateBy { it.uriString }
        }
        resetIdleTimer()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        connectMediaController()

        setContent {
            WalkmanTheme {
                val settings by app.preferences.settings.collectAsStateWithLifecycle()
                val favoriteUris by app.preferences.favoriteUris.collectAsStateWithLifecycle()
                val tagOverrides by app.preferences.tagOverrides.collectAsStateWithLifecycle()
                val activeOutputRoute by WalkmanPlaybackService.activeOutputRoute.collectAsStateWithLifecycle()
                val activeAudioFormatLabel by WalkmanPlaybackService.activeAudioFormatLabel.collectAsStateWithLifecycle()

                LaunchedEffect(Unit) {
                    if (cachedTracksByUri.isEmpty()) {
                        val loaded = withContext(Dispatchers.IO) { app.libraryScanner.loadCachedTracks() }
                        cachedTracksByUri = loaded.associateBy { it.uriString }
                    }
                }

                LaunchedEffect(mediaController) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        val ctrl = mediaController
                        if (ctrl != null && ctrl.isPlaying) {
                            val pos = ctrl.currentPosition.coerceAtLeast(0L)
                            val dur = ctrl.duration.coerceAtLeast(0L)
                            if (positionMsState != pos) positionMsState = pos
                            if (durationMsState != dur) durationMsState = dur
                            if (!isPlayingState) isPlayingState = true
                            delay(500L)
                        } else {
                            if (ctrl != null && isPlayingState != ctrl.isPlaying) {
                                isPlayingState = ctrl.isPlaying
                            }
                            delay(700L)
                        }
                    }
                }

                    }
                val matched = activeTrackUriState?.let { cachedTracksByUri[it] }?.let {
                    com.walkman.offline.data.WalkmanPreferences.applyTagOverridesToList(listOf(it),tagOverrides).first()
                }
                val title = matched?.title ?: fallbackTitleState.ifBlank { "Walkman Ready" }
                val artistLine = matched?.let { "${it.artist} — ${it.album}" }
                    ?: fallbackArtistState.ifBlank { "Tap Play or swipe artwork" }
                val formatBadge = listOfNotNull(
                    matched?.formatLabel,
                    activeAudioFormatLabel.takeIf { it.isNotBlank() }
                ).joinToString(" ").ifBlank { "Audio" }
                val trackUri = matched?.uri ?: activeTrackUriState?.let { runCatching { Uri.parse(it) }.getOrNull() }
                val albumArtUri = matched?.albumArtUri ?: fallbackArtUriState
                val isFavorite = activeTrackUriState != null && activeTrackUriState in favoriteUris
                val effectiveDuration = durationMsState.coerceAtLeast(matched?.durationMs ?: 0L).coerceAtLeast(1L)

                SonyLockscreenView(
                    matchedTrack = matched,
                    title = title,
                    artistLine = artistLine,
                    formatBadge = formatBadge,
                    outputRoute = activeOutputRoute,
                    isPlaying = isPlayingState,
                    isShuffleOn = settings.shuffleEnabled,
                    isFavorite = isFavorite,
                    positionMs = positionMsState,
                    durationMs = effectiveDuration,
                    trackUri = trackUri,
                    albumArtUri = albumArtUri,
                    isPocketCovered = isPocketCovered,
                    onUserTouch = { resetIdleTimer() },
                    onPlayPause = {
                        resetIdleTimer()
                        val ctrl = mediaController ?: return@SonyLockscreenView
                        if (ctrl.isPlaying) ctrl.pause()
                        else {
                            if (ctrl.playbackState == Player.STATE_IDLE) ctrl.prepare()
                            ctrl.play()
                        }
                    },
                    onNext = {
                        resetIdleTimer()
                        mediaController?.let { ctrl ->
                            if (ctrl.hasNextMediaItem()) ctrl.seekToNextMediaItem()
                        }
                    },
                    onPrevious = {
                        resetIdleTimer()
                        mediaController?.let { ctrl ->
                            if (ctrl.currentPosition > 3_500L) ctrl.seekTo(0L)
                            else if (ctrl.hasPreviousMediaItem()) ctrl.seekToPreviousMediaItem()
                            else ctrl.seekTo(0L)
                        }
                    },
                    onSeek = { targetMs ->
                        resetIdleTimer()
                        mediaController?.seekTo(targetMs)
                        positionMsState = targetMs
                    },
                    onToggleShuffle = {
                        resetIdleTimer()
                        mediaController?.sendCustomCommand(
                            SessionCommand(WalkmanPlaybackService.CMD_TOGGLE_SHUFFLE, Bundle.EMPTY),
                            Bundle.EMPTY
                        )
                    },
                    onToggleFavorite = {
                        resetIdleTimer()
                        mediaController?.sendCustomCommand(
                            SessionCommand(WalkmanPlaybackService.CMD_TOGGLE_FAVORITE, Bundle.EMPTY),
                            Bundle.EMPTY
                        )
                    },
                    onUnlock = { unlockAndFinish() }
                )
            }
        }
    }

    private fun connectMediaController() {
        val token = SessionToken(this, ComponentName(this, WalkmanPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            runCatching {
                val ctrl = future.get()
                mediaController = ctrl
                syncControllerState(ctrl)
                ctrl.addListener(lockPlayerListener)
            }
        }, MoreExecutors.directExecutor())
    }

    private fun syncControllerState(ctrl: MediaController) {
        val item = ctrl.currentMediaItem
        activeTrackUriState = item?.let(com.walkman.offline.playback.PlaybackItems::source)
        fallbackTitleState = item?.mediaMetadata?.title?.toString().orEmpty()
        fallbackArtistState = item?.mediaMetadata?.artist?.toString().orEmpty()
        fallbackArtUriState = item?.mediaMetadata?.artworkUri
        isPlayingState = ctrl.isPlaying
        positionMsState = ctrl.currentPosition.coerceAtLeast(0L)
        durationMsState = ctrl.duration.coerceAtLeast(0L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        isPocketCovered = false
        resetIdleTimer()
    }

    override fun onResume() {
        super.onResume()
        isCurrentlyVisible = true
        isPocketCovered = false
        proximitySensor?.let { s ->
            sensorManager?.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL)
        }
        resetIdleTimer()
    }

    override fun onPause() {
        isCurrentlyVisible = false
        idleHandler.removeCallbacks(idleDimRunnable)
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isInteractive == true && !isChangingConfigurations) {
            finishQuietly()
        }
    }

    override fun onDestroy() {
        isCurrentlyVisible = false
        idleHandler.removeCallbacks(idleDimRunnable)
        runCatching { unregisterReceiver(screenReceiver) }
        mediaController?.removeListener(lockPlayerListener)
        mediaController = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (!isPocketCovered) resetIdleTimer()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_PROXIMITY) return
        val maxRange = event.sensor.maximumRange.coerceAtLeast(1f)
        val distance = event.values.firstOrNull() ?: return
        val covered = distance < minOf(maxRange, 2.0f)
        if (covered != isPocketCovered) {
            isPocketCovered = covered
            if (covered) {
                idleHandler.removeCallbacks(idleDimRunnable)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                setWindowBrightness(0.01f)
            } else {
                resetIdleTimer()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun resetIdleTimer() {
        if (isPocketCovered) return
        idleHandler.removeCallbacks(idleDimRunnable)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setWindowBrightness(-1f)
        idleHandler.postDelayed(idleDimRunnable, IDLE_DIM_TIMEOUT_MS)
    }

    private fun setWindowBrightness(brightness: Float) {
        val lp = window.attributes
        if (lp.screenBrightness != brightness) {
            lp.screenBrightness = brightness
            window.attributes = lp
        }
    }

    private fun unlockAndFinish() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && km != null && km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = finishQuietly()
                override fun onDismissCancelled() = finishQuietly()
                override fun onDismissError() = finishQuietly()
            })
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
            finishQuietly()
        }
    }

    private fun finishQuietly() {
        if (!isFinishing) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, android.R.anim.fade_out)
        }
    }

    companion object {
        private const val IDLE_DIM_TIMEOUT_MS = 12_000L

        @Volatile
        var isCurrentlyVisible: Boolean = false
            private set
    }
}

@Composable
private fun SonyLockscreenView(
    matchedTrack: AudioTrack?,
    title: String,
    artistLine: String,
    formatBadge: String,
    outputRoute: String,
    isPlaying: Boolean,
    isShuffleOn: Boolean,
    isFavorite: Boolean,
    positionMs: Long,
    durationMs: Long,
    trackUri: Uri?,
    albumArtUri: Uri?,
    isPocketCovered: Boolean,
    onUserTouch: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleFavorite: () -> Unit,
    onUnlock: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptics = LocalHapticFeedback.current
    val connectivity = rememberConnectivityStatus()

    var timeText by remember { mutableStateOf(formatClockTime(context)) }
    var dateText by remember { mutableStateOf(formatClockDate()) }

    val lifecycleOwner=LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        while (true) {
            timeText = formatClockTime(context)
            dateText = formatClockDate()
            delay(15_000L)
        }
    }

        }
    var artwork by remember(trackUri, albumArtUri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(trackUri, albumArtUri) {
        artwork = withContext(Dispatchers.IO) {
            WalkmanArtworkProvider.loadTrackBitmap(context, trackUri, albumArtUri, maxDim = 384)
        }?.asImageBitmap()
    }

    var lyrics by remember(matchedTrack?.uriString, trackUri) { mutableStateOf<TrackLyrics?>(null) }
    LaunchedEffect(matchedTrack?.uriString, trackUri) {
        lyrics = LyricsRepository.loadLyricsForTrack(context, matchedTrack)
    }

    var showLyricsOverlay by remember(trackUri) { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val animDragX by animateFloatAsState(
        targetValue = (dragX * 0.28f).coerceIn(-56f, 56f),
        label = "lockArtDrag"
    )
    var unlockSwipeDy by remember { mutableFloatStateOf(0f) }

    var seekPreview by remember { mutableFloatStateOf(0f) }
    var seeking by remember { mutableStateOf(false) }
    val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = if (isPlaying) {
                        listOf(Color(0xFF0A1929), Color(0xFF000000))
                    } else {
                        listOf(Color(0xFF0C0F16), Color(0xFF000000))
                    }
                )
            )
            .systemBarsPadding()
    ) {
        val artSize = (maxHeight * 0.29f).coerceIn(156.dp, 232.dp)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Top Sony Signature Telemetry Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isPlaying) WalkmanColors.LedGreen else WalkmanColors.Accent)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "W A L K M A N",
                            color = WalkmanColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            letterSpacing = 2.sp
                        )
                    }
                    Text(
                        text = "$formatBadge • $outputRoute",
                        color = WalkmanColors.LedCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (connectivity.bluetoothEnabled) {
                        Icon(
                            imageVector = Icons.Rounded.Bluetooth,
                            contentDescription = "Bluetooth",
                            tint = WalkmanColors.LedCyan,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    if (connectivity.wifiConnected) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = "Wi-Fi",
                            tint = WalkmanColors.LedCyan,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    val batColor = when {
                        connectivity.isCharging || connectivity.batteryPercent >= 45 -> WalkmanColors.LedGreen
                        connectivity.batteryPercent >= 20 -> WalkmanColors.Accent
                        else -> WalkmanColors.DangerRed
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0A0E16))
                            .border(1.dp, batColor.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (connectivity.isCharging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                            contentDescription = null,
                            tint = batColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "${connectivity.batteryPercent}%",
                            color = WalkmanColors.TextPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // 2. Minimalist Sony Digital Clock & Date
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = timeText,
                    color = Color(0xFFF8FAFC),
                    fontWeight = FontWeight.Light,
                    fontSize = 52.sp,
                    letterSpacing = 3.sp
                )
                Text(
                    text = dateText,
                    color = WalkmanColors.Accent,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                    letterSpacing = 2.sp
                )
            }

            // 3. Centerpiece Framed Album Artwork & Offline Lyrics Stage (Tap = Play/Pause, Swipe L/R = Skip, Swipe Up/Down = Lyrics)
            Box(
                modifier = Modifier
                    .size(artSize)
                    .graphicsLayer { translationX = animDragX }
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF05080F))
                    .border(
                        width = 1.6.dp,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                if (isPlaying) WalkmanColors.Accent.copy(alpha = 0.85f) else Color(0xFF283448),
                                Color(0xFF1A2232)
                            )
                        ),
                        shape = RoundedCornerShape(20.dp)
                    )
                    .then(
                        if (!showLyricsOverlay || lyrics == null) {
                            Modifier.pointerInput(onPlayPause) {
                                detectTapGestures(onTap = { onPlayPause() })
                            }
                        } else Modifier
                    )
                    .pointerInput(lyrics != null, onNext, onPrevious) {
                        detectDragGestures(
                            onDragStart = {
                                onUserTouch()
                                dragX = 0f
                                dragY = 0f
                            },
                            onDragCancel = {
                                dragX = 0f
                                dragY = 0f
                            },
                            onDragEnd = {
                                val dx = dragX
                                val dy = dragY
                                dragX = 0f
                                dragY = 0f
                                if (abs(dx) >= abs(dy) && abs(dx) >= 85f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (dx < 0) onNext() else onPrevious()
                                } else if (lyrics != null && abs(dy) > abs(dx) && abs(dy) >= 65f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    showLyricsOverlay = !showLyricsOverlay
                                }
                            },
                            onDrag = { change, amount ->
                                dragX += amount.x
                                dragY += amount.y
                                if (abs(amount.x) > abs(amount.y) || lyrics != null) {
                                    change.consume()
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = Pair(showLyricsOverlay && lyrics != null, artwork),
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(180)) },
                    label = "lockscreenStage"
                ) { (lyricsActive, img) ->
                    if (lyricsActive && lyrics != null) {
                        OfflineLyricsView(
                            lyrics = lyrics,
                            positionMs = positionMs,
                            onSeekToMs = onSeek,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (img != null) {
                        Image(
                            bitmap = img,
                            contentDescription = "$title artwork",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        PolishedMissingArtworkPlaceholder(
                            title = title,
                            onFixCover = null
                        )
                    }
                }

                if (lyrics != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp)
                    ) {
                        LyricsOverlayControls(
                            showLyricsOverlay = showLyricsOverlay,
                            onToggleLyrics = {
                                onUserTouch()
                                showLyricsOverlay = !showLyricsOverlay
                            }
                        )
                    }
                }
            }

            // 4. Track Title, Seek Bar & Symmetric 5-Button Sony Dock
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    color = WalkmanColors.TextPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = artistLine,
                    color = WalkmanColors.TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )

                Column(modifier = Modifier.fillMaxWidth()) {
                    Slider(
                        value = if(seeking)seekPreview else progress,
                        onValueChange = { frac -> seeking=true;seekPreview=frac },
                        onValueChangeFinished = { onSeek((seekPreview*durationMs).toLong());seeking=false },
                        modifier = Modifier.height(28.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = WalkmanColors.Accent,
                            activeTrackColor = WalkmanColors.Accent,
                            inactiveTrackColor = Color(0xFF1E293B)
                        )
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatLockTime(positionMs),
                            color = WalkmanColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                        val rem = (durationMs - positionMs).coerceAtLeast(0L)
                        Text(
                            text = "-${formatLockTime(rem)}",
                            color = WalkmanColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onToggleShuffle, modifier = Modifier.size(46.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (isShuffleOn) WalkmanColors.Accent else WalkmanColors.TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0D131D))
                            .border(1.dp, Color(0xFF283448), RoundedCornerShape(14.dp))
                            .clickable(onClick = onPrevious),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous",
                            tint = WalkmanColors.TextPrimary,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(WalkmanColors.Accent)
                            .border(2.dp, Color(0xFF7DD3FC), CircleShape)
                            .clickable(onClick = onPlayPause),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.Black,
                            modifier = Modifier.size(38.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0D131D))
                            .border(1.dp, Color(0xFF283448), RoundedCornerShape(14.dp))
                            .clickable(onClick = onNext),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next",
                            tint = WalkmanColors.TextPrimary,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(46.dp)) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Favorite",
                            tint = if (isFavorite) WalkmanColors.AccentWarm else WalkmanColors.TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // 5. Slide-Up / Tap Unlock Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF0B0F17))
                    .border(1.dp, Color(0xFF283448), RoundedCornerShape(24.dp))
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { unlockSwipeDy = 0f },
                            onDragCancel = { unlockSwipeDy = 0f },
                            onDragEnd = {
                                if (unlockSwipeDy <= -55f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onUnlock()
                                }
                                unlockSwipeDy = 0f
                            },
                            onVerticalDrag = { change, amount ->
                                change.consume()
                                unlockSwipeDy += amount
                            }
                        )
                    }
                    .clickable(onClick = onUnlock)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = WalkmanColors.Accent,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "SLIDE UP OR TAP TO UNLOCK",
                    color = WalkmanColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    letterSpacing = 1.sp
                )
            }
        }

        // Proximity Pocket Guard veil over Lockscreen (prevents pocket touches & battery drain)
        if (isPocketCovered) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF000000))
                    .pointerInput(Unit) {
                        detectTapGestures { /* absorb pocket touches */ }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "POCKET GUARD ACTIVE",
                    color = Color(0xFF1F2937),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
        }
    }
}

private fun formatClockTime(context: Context): String =
    android.text.format.DateFormat.getTimeFormat(context).format(Date())

private fun formatClockDate(): String =
    SimpleDateFormat("EEE, dd MMM", Locale.US).format(Date()).uppercase(Locale.US)

private fun formatLockTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%02d:%02d".format(mins, secs)
}
