package com.walkman.offline.hardware

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.walkman.offline.WalkmanApplication
import com.walkman.offline.playback.WalkmanPlaybackService

class BluetoothAutoPlayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? WalkmanApplication ?: return
        if (!app.preferences.settings.value.autoPlayOnBluetooth) return

        val shouldTrigger = when (intent.action) {
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                state == BluetoothProfile.STATE_CONNECTED
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> false // A keyboard is not a media output.
            else -> false
        }

        if (!shouldTrigger) return

        com.walkman.offline.playback.PlaybackCommandDispatcher.dispatch(context,WalkmanPlaybackService.ACTION_BLUETOOTH_AUTO_PLAY)
    }
}
