package com.walkman.offline.hardware

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.walkman.offline.WalkmanApplication
import com.walkman.offline.data.AssistButtonAction
import com.walkman.offline.playback.WalkmanPlaybackService

/**
 * Handles system ASSIST / VOICE_COMMAND intents fired by the Nokia 3.4 side button
 * when Google QuickSearchBox is disabled or Walkman Deck is selected as default Assist app.
 */
class AssistLauncherActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if(net.oxog.phonebox.deskpanel.BuildConfig.IS_HOME_LAUNCHER) AssistButtonDispatcher.press(this)
        finish()
    }
}
