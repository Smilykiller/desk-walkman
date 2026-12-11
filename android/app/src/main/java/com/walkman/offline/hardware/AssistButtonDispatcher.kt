package com.walkman.offline.hardware

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.walkman.offline.WalkmanApplication
import com.walkman.offline.data.AssistButtonAction
import com.walkman.offline.playback.PlaybackCommandDispatcher
import com.walkman.offline.playback.WalkmanPlaybackService

/** The key, OEM assistant window and assist Activity all share one click window. */
object AssistButtonDispatcher {
    private val detector=AssistButtonGestureDetector()
    private val handler=Handler(Looper.getMainLooper())
    fun press(context: Context) {
        val app=context.applicationContext as WalkmanApplication
        when(detector.onPress()) {
            AssistPressOutcome.IMMEDIATE_TRIPLE_PREVIOUS -> PlaybackCommandDispatcher.dispatch(app,WalkmanPlaybackService.ACTION_PREV_TRACK)
            AssistPressOutcome.ARM_CLICK_WINDOW -> {
                val generation=detector.currentGeneration()
                handler.postDelayed({
                    when(detector.onTimeout(generation)) {
                        AssistTimeoutOutcome.DOUBLE_CLICK_NEXT -> PlaybackCommandDispatcher.dispatch(app,WalkmanPlaybackService.ACTION_NEXT_TRACK)
                        AssistTimeoutOutcome.SINGLE_CLICK -> when(app.preferences.settings.value.assistButtonAction) {
                            AssistButtonAction.PLAY_PAUSE -> PlaybackCommandDispatcher.dispatch(app,WalkmanPlaybackService.ACTION_TOGGLE_PLAY_PAUSE)
                            AssistButtonAction.NEXT_TRACK -> PlaybackCommandDispatcher.dispatch(app,WalkmanPlaybackService.ACTION_NEXT_TRACK)
                            AssistButtonAction.PREVIOUS_TRACK -> PlaybackCommandDispatcher.dispatch(app,WalkmanPlaybackService.ACTION_PREV_TRACK)
                            AssistButtonAction.TOGGLE_POCKET_LOCK -> app.preferences.update { it.copy(pocketLockEnabled=!it.pocketLockEnabled) }
                            AssistButtonAction.TOGGLE_COMMUTE -> app.preferences.update { it.copy(commuteModeEnabled=!it.commuteModeEnabled) }
                        }
                        else -> Unit
                    }
                },detector.multiClickWindowMs)
            }
            else -> Unit
        }
    }
}
