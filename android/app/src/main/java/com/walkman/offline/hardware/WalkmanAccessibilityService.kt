package com.walkman.offline.hardware

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.walkman.offline.WalkmanApplication
import net.oxog.phonebox.deskpanel.BuildConfig
import com.walkman.offline.playback.PlaybackCommandDispatcher
import com.walkman.offline.data.AssistButtonAction
import com.walkman.offline.playback.WalkmanPlaybackService
import com.walkman.offline.ui.screens.WalkmanLockscreenActivity

/**
 * Enables hardware key remapping on Nokia 3.4 / Android without root:
 * 1) Intercepts the dedicated physical Google Assistant key (KEYCODE_ASSIST / KEYCODE_VOICE_ASSIST).
 * 2) Intercepts long-press Volume Up/Down even when the screen is off / Pocket-Locked:
 *    Holding Vol+ skips Next, holding Vol- skips Previous (zero volume change);
 *    single or double press adjusts media volume normally without skipping.
 */
class WalkmanAccessibilityService : AccessibilityService() {

    private val volumeDetector = VolumeKeyGestureDetector(longPressThresholdMs = 480L)
    private val assistDetector = AssistButtonGestureDetector(multiClickWindowMs = 380L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingLongPressRunnable: Runnable? = null
    private var pendingAssistRunnable: Runnable? = null
    private var lastAssistWindowHandledMs: Long = 0L
    private var lastAssistKeyHandledMs: Long = 0L
    private var wasScreenOffSinceLastWake: Boolean = false
    private var lastLockscreenLaunchMs: Long = 0L

    private val screenWakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    wasScreenOffSinceLastWake = true
                }
                Intent.ACTION_SCREEN_ON -> {
                    val genuineWake = wasScreenOffSinceLastWake
                    wasScreenOffSinceLastWake = false

                    val app = application as? WalkmanApplication ?: return
                    val settings = app.preferences.settings.value
                    if (!settings.customLockscreenEnabled || settings.pocketLockEnabled) return
                    if (WalkmanLockscreenActivity.isCurrentlyVisible) return

                    val now = SystemClock.uptimeMillis()
                    if (now - lastLockscreenLaunchMs < 700L) return

                    val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    val keyguardLocked = km?.isKeyguardLocked == true
                    val hasMedia = WalkmanPlaybackService.isActivelyPlaying ||
                        WalkmanPlaybackService.hasLoadedTrack ||
                        settings.lastPlayedUri != null
                    if (!hasMedia) return

                    // On Swipe lockscreen: show whenever keyguard is locked.
                    // On PIN/Swipe-less (None) lockscreen: only show on genuine screen-off -> wake while playing.
                    val shouldLaunch = keyguardLocked || (genuineWake && WalkmanPlaybackService.isActivelyPlaying)
                    if (!shouldLaunch) return

                    lastLockscreenLaunchMs = now
                    val lockIntent = Intent(this@WalkmanAccessibilityService, WalkmanLockscreenActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION
                        )
                    }
                    runCatching { startActivity(lockIntent) }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isServiceActive = true
        activeState.value = true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(
            this,
            screenWakeReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On Nokia 3.4 (HMD Android 12), PhoneWindowManager hardcodes launching Google's OpaActivity
        // on the left-side Assistant key. Dismiss it immediately and route multi-click if not
        // already handled via onKeyEvent.
        val pkg = event?.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        if (BuildConfig.IS_HOME_LAUNCHER && pkg == "com.google.android.googlequicksearchbox" &&
            (cls.contains("Opa", ignoreCase = true) || cls.contains("Assist", ignoreCase = true))
        ) {
            val now = SystemClock.uptimeMillis()
            if (now - lastAssistWindowHandledMs < 80L) return
            lastAssistWindowHandledMs = now

            val app = application as? WalkmanApplication ?: return
            performGlobalAction(GLOBAL_ACTION_BACK)
            if (now - lastAssistKeyHandledMs > 100L) {
                handleAssistButtonPress(app)
            }
        }
    }

    override fun onInterrupt() {
        cancelPendingVolume()
        cancelPendingAssist()
        volumeDetector.reset()
        assistDetector.reset()
    }

    override fun onDestroy() {
        cancelPendingVolume()
        cancelPendingAssist()
        runCatching { unregisterReceiver(screenWakeReceiver) }
        isServiceActive = false
        activeState.value = false
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val app = application as? WalkmanApplication ?: return false
        val settings = app.preferences.settings.value

        // 1. Nokia 3.4 dedicated Google Assistant button: 1x = Action, 2x = Next Track, 3x = Prev Track
        if (event.keyCode == KeyEvent.KEYCODE_ASSIST || event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) {
            if(!BuildConfig.IS_HOME_LAUNCHER) return false
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                lastAssistKeyHandledMs = SystemClock.uptimeMillis()
                handleAssistButtonPress(app)
            }
            return true
        }

        // 2. Long-Press Volume-Key Skips (configurable hold duration in Setup; 1x/2x click adjusts volume)
        if ((WalkmanPlaybackService.isActivelyPlaying || WalkmanApplication.isUiVisible || settings.pocketLockEnabled) && settings.volumeDoubleTapSkipEnabled &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            val isUp = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (volumeDetector.onKeyDown(isUp, event.repeatCount) == VolumeKeyDownOutcome.ARM_LONG_PRESS) {
                    cancelPendingVolume()
                    val generation = volumeDetector.currentGeneration()
                    val runnable = Runnable {
                        when (volumeDetector.onLongPressTimeout(isUp, generation)) {
                            VolumeLongPressOutcome.SKIP_NEXT -> {
                                pulseHapticPattern(HapticPattern.DOUBLE)
                                sendPlaybackAction(WalkmanPlaybackService.ACTION_NEXT_TRACK)
                            }
                            VolumeLongPressOutcome.SKIP_PREVIOUS -> {
                                pulseHapticPattern(HapticPattern.TRIPLE)
                                sendPlaybackAction(WalkmanPlaybackService.ACTION_PREV_TRACK)
                            }
                            VolumeLongPressOutcome.NONE -> Unit
                        }
                    }
                    pendingLongPressRunnable = runnable
                    mainHandler.postDelayed(runnable, settings.volumeLongPressMs)
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_UP) {
                if (!volumeDetector.ownsKey(isUp)) return true
                cancelPendingVolume()
                when (volumeDetector.onKeyUp(isUp)) {
                    VolumeKeyUpOutcome.ADJUST_VOLUME_UP -> adjustMediaVolume(AudioManager.ADJUST_RAISE)
                    VolumeKeyUpOutcome.ADJUST_VOLUME_DOWN -> adjustMediaVolume(AudioManager.ADJUST_LOWER)
                    VolumeKeyUpOutcome.NONE -> Unit
                }
                return true
            }
        }
        return false
    }

    private fun handleAssistButtonPress(app: WalkmanApplication) { AssistButtonDispatcher.press(this) }

    private fun cancelPendingAssist() {
        pendingAssistRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingAssistRunnable = null
    }

    private fun cancelPendingVolume() {
        pendingLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingLongPressRunnable = null
    }

    private fun adjustMediaVolume(direction: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }

    private fun dispatchAssistAction(app: WalkmanApplication, action: AssistButtonAction) {
        when (action) {
            AssistButtonAction.PLAY_PAUSE -> sendPlaybackAction(WalkmanPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
            AssistButtonAction.NEXT_TRACK -> sendPlaybackAction(WalkmanPlaybackService.ACTION_NEXT_TRACK)
            AssistButtonAction.PREVIOUS_TRACK -> sendPlaybackAction(WalkmanPlaybackService.ACTION_PREV_TRACK)
            AssistButtonAction.TOGGLE_POCKET_LOCK -> app.preferences.update { it.copy(pocketLockEnabled = !it.pocketLockEnabled) }
            AssistButtonAction.TOGGLE_COMMUTE -> app.preferences.update { it.copy(commuteModeEnabled = !it.commuteModeEnabled) }
        }
    }

    private fun pulseHapticPattern(pattern: HapticPattern) {
        val timings = hapticTimingsFor(pattern)
        runCatching {
            @Suppress("DEPRECATION")
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(timings, -1)
            }
        }
    }

    private fun sendPlaybackAction(action: String) {
        PlaybackCommandDispatcher.dispatch(this,action)
    }

    enum class HapticPattern {
        SINGLE,
        DOUBLE,
        TRIPLE
    }

    companion object {
        val activeState = kotlinx.coroutines.flow.MutableStateFlow(false)
        @Volatile
        var isServiceActive: Boolean = false
            private set

        /** Distinct vibrator waveforms (delay, buzz, gap, buzz...) so pocket users feel 1x/2x/3x without looking. */
        fun hapticTimingsFor(pattern: HapticPattern): LongArray = when (pattern) {
            HapticPattern.SINGLE -> longArrayOf(0L, 28L)
            HapticPattern.DOUBLE -> longArrayOf(0L, 26L, 48L, 26L)
            HapticPattern.TRIPLE -> longArrayOf(0L, 22L, 40L, 22L, 40L, 22L)
        }
    }
}
