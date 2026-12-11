package com.walkman.offline.hardware

import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

data class ConnectivityStatus(
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val wifiConnected: Boolean = false,
    val bluetoothEnabled: Boolean = false
)

@Composable
fun rememberConnectivityStatus(): ConnectivityStatus {
    val context = LocalContext.current
    var batteryPct by remember { mutableIntStateOf(readBatteryPercent(context)) }
    var isCharging by remember { mutableStateOf(false) }
    var wifiOn by remember { mutableStateOf(isWifiConnected(context)) }
    var btOn by remember { mutableStateOf(isBluetoothEnabled(context)) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_BATTERY_CHANGED -> {
                        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                        if (level >= 0 && scale > 0) {
                            batteryPct = (level * 100) / scale
                        }
                        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                            status == BatteryManager.BATTERY_STATUS_FULL
                    }
                    "android.bluetooth.adapter.action.STATE_CHANGED" -> {
                        btOn = isBluetoothEnabled(context)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction("android.bluetooth.adapter.action.STATE_CHANGED")
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        sticky?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) batteryPct = (level * 100) / scale
            val status = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val netCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    wifiOn = isWifiConnected(context)
                }

                override fun onLost(network: Network) {
                    wifiOn = isWifiConnected(context)
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    wifiOn = isWifiConnected(context)
                }
            }.also { cb -> runCatching { cm?.registerDefaultNetworkCallback(cb) } }
        } else null

        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && netCallback != null) {
                runCatching { cm?.unregisterNetworkCallback(netCallback) }
            }
        }
    }

    return ConnectivityStatus(
        batteryPercent = batteryPct,
        isCharging = isCharging,
        wifiConnected = wifiOn,
        bluetoothEnabled = btOn
    )
}

private fun readBatteryPercent(context: Context): Int {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
    return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
}

private fun isWifiConnected(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
    @Suppress("DEPRECATION")
    return cm.activeNetworkInfo?.let { it.isConnected && it.type == ConnectivityManager.TYPE_WIFI } == true
}

private fun isBluetoothEnabled(context: Context): Boolean {
    return runCatching {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bm?.adapter?.isEnabled == true
    }.getOrDefault(false)
}

object DeviceShortcuts {
    fun openBluetoothSettings(context: Context) {
        launchSafely(
            context,
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            fallbackMessage = "Unable to open Bluetooth settings"
        )
    }

    fun openSystemMediaOutput(context: Context) {
        val candidates = listOf(
            Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                .setPackage("com.android.systemui")
                .putExtra("package_name", context.packageName),
            Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", context.packageName),
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return
            }
        }
        Toast.makeText(context, "Unable to open audio output settings", Toast.LENGTH_SHORT).show()
    }

    fun openWifiSettings(context: Context) {
        launchSafely(
            context,
            Intent(Settings.ACTION_WIFI_SETTINGS),
            fallbackMessage = "Unable to open Wi-Fi settings"
        )
    }

    fun openQuickShare(context: Context) {
        val candidates = listOf(
            Intent("com.google.android.gms.nearby.QUICK_SHARE").setPackage("com.google.android.gms"),
            Intent("com.google.android.gms.RECEIVE_NEARBY").setPackage("com.google.android.gms"),
            Intent("com.google.android.gms.nearby.sharing.UNIFIED").setPackage("com.google.android.gms"),
            Intent().setComponent(
                ComponentName("com.google.android.gms", "com.google.android.gms.nearby.sharing.main.MainActivity")
            )
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return
            }
        }
        Toast.makeText(context, "Quick Share is unavailable on this device", Toast.LENGTH_SHORT).show()
    }

    fun openChrome(context: Context) {
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage("com.android.chrome")
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("about:blank")).apply {
                setPackage("com.android.chrome")
            }
        launchSafely(context, intent, fallbackMessage = "Chrome is not available or disabled")
    }

    private fun launchSafely(context: Context, intent: Intent, fallbackMessage: String) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, fallbackMessage, Toast.LENGTH_SHORT).show()
        }
    }
}
