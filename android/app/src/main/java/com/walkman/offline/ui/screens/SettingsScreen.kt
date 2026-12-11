package com.walkman.offline.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import com.walkman.offline.hardware.DeviceShortcuts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.oxog.phonebox.deskpanel.BuildConfig
import com.walkman.offline.data.AssistButtonAction
import com.walkman.offline.data.SmartTempoMode
import com.walkman.offline.data.StorageVolumeInfo
import com.walkman.offline.data.WalkmanSettings
import com.walkman.offline.hardware.WalkmanAccessibilityService
import com.walkman.offline.ui.theme.WalkmanColors

@Composable
fun SettingsScreen(
    settings: WalkmanSettings,
    onHighResolution: (Boolean) -> Unit,
    volumes: List<StorageVolumeInfo>,
    playlistCount: Int,
    favoriteCount: Int,
    playCountEntries: Int,
    backupStatusMessage: String?,
    onToggleAutoPocketProximity: (Boolean) -> Unit,
    onToggleCustomLockscreen: (Boolean) -> Unit,
    onToggleVolumeDoubleTap: (Boolean) -> Unit,
    onSelectVolumeLongPressMs: (Long) -> Unit,
    onToggleBluetoothAutoPlay: (Boolean) -> Unit,
    onSelectAssistAction: (AssistButtonAction) -> Unit,
    onSelectTempoMode: (SmartTempoMode) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit
) {
    val context = LocalContext.current
    val accessibilityActive by WalkmanAccessibilityService.activeState.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(WalkmanColors.ChassisBlack)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Settings",
            color = WalkmanColors.Accent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )

        SettingsCard(title="Audio output") {
            SettingsToggleRow(title="High-resolution PCM",subtitle="Preserves eligible 24/32-bit source PCM. Speed and live meters use the compatible processing path; selecting them switches this off. Android controls final output.",checked=settings.highResolutionOutput,onCheckedChange=onHighResolution)
            Text(if(settings.highResolutionOutput) "High-resolution path · normal speed" else "Compatible path · 16-bit processing, EQ, speed and live meters",color=WalkmanColors.TextSecondary,fontSize=12.sp)
        }
        // Pocket-Lock & Volume-Key Skip
        SettingsCard(title = "Pocket-Lock & Volume Keys") {
            SettingsToggleRow(
                title = "Auto Pocket-Lock via Proximity Sensor",
                subtitle = "Engages after ~1.4s full sensor cover; waits for uncover after manual unlock",
                checked = settings.autoPocketOnProximity,
                onCheckedChange = onToggleAutoPocketProximity
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingsToggleRow(
                title = "Sony Signature Walkman Lockscreen",
                subtitle = "Shows pure-black Walkman player over Swipe lockscreen on wake (auto-dims in 12s)",
                checked = settings.customLockscreenEnabled,
                onCheckedChange = onToggleCustomLockscreen
            )
            Spacer(modifier = Modifier.height(6.dp))
            SettingsToggleRow(
                title = "Long-Press Volume Keys to Skip",
                subtitle = "Hold Vol+ = Next Track, Hold Vol- = Prev Track; single or double click adjusts volume",
                checked = settings.volumeDoubleTapSkipEnabled,
                onCheckedChange = onToggleVolumeDoubleTap
            )
            if (settings.volumeDoubleTapSkipEnabled) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Volume Long-Press Hold Duration",
                    color = WalkmanColors.TextSecondary,
                    fontSize = 11.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        350L to "350ms Fast",
                        480L to "480ms Default",
                        650L to "650ms Long"
                    ).forEach { (ms, label) ->
                        FilterChip(
                            selected = settings.volumeLongPressMs == ms,
                            onClick = { onSelectVolumeLongPressMs(ms) },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = WalkmanColors.Accent,
                                selectedLabelColor = Color.Black
                            )
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Hardware Key Service: ${if (accessibilityActive) "ACTIVE" else "INACTIVE"}",
                        color = if (accessibilityActive) WalkmanColors.LedGreen else WalkmanColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Required for screen-off volume skips & Nokia Assistant side button",
                        color = WalkmanColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Button(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WalkmanColors.TactileButton,
                        contentColor = WalkmanColors.TextPrimary
                    )
                ) {
                    Text(if (accessibilityActive) "Manage" else "Enable", fontSize = 12.sp)
                }
            }
        }

        // Commute Bluetooth Auto-Play
        SettingsCard(title = "Commute Mode") {
            SettingsToggleRow(
                title = "Auto-Play on Bluetooth Connect",
                subtitle = "Starts playback automatically when wireless earphones connect",
                checked = settings.autoPlayOnBluetooth,
                onCheckedChange = onToggleBluetoothAutoPlay
            )
        }

        // Nokia 3.4 Google Assistant Side Button Remap
        SettingsCard(title = "Google Assistant Button Remap") {
            Text(
                text = "1x Click = Action below  •  2x Click = Next Track  •  3x Click = Previous Track",
                color = WalkmanColors.LedCyan,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp
            )
            AssistButtonAction.entries.forEach { action ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectAssistAction(action) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = settings.assistButtonAction == action,
                        onClick = { onSelectAssistAction(action) },
                        colors = RadioButtonDefaults.colors(selectedColor = WalkmanColors.Accent)
                    )
                    Text(action.label, color = WalkmanColors.TextPrimary, fontSize = 13.sp)
                }
            }
        }

        // Smart Tempo Queue Ordering
        SettingsCard(title = "Smart Tempo Queue Order") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmartTempoMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.smartTempoMode == mode,
                        onClick = { onSelectTempoMode(mode) },
                        label = { Text(mode.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = WalkmanColors.Accent,
                            selectedLabelColor = Color.Black
                        )
                    )
                }
            }
        }

        // Background Stability & Full Disk Scan
        SettingsCard(title = "Playback Stability & Full Disk Scan") {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val batteryExempt = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            val allFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                true
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Background Audio Protection: ${if (batteryExempt) "ACTIVE" else "OPTIMIZED"}",
                        color = if (batteryExempt) WalkmanColors.LedGreen else WalkmanColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    )
                    Text(
                        text = "Prevents phone battery saver from pausing music while screen is off",
                        color = WalkmanColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .setData(Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = WalkmanColors.TactileButton,
                        contentColor = WalkmanColors.TextPrimary
                    )
                ) {
                    Text(if (batteryExempt) "Protected" else "Allow", fontSize = 11.sp)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Full Disk Music Scan: ${if (allFilesAccess) "ENABLED" else "LIMITED ACCESS"}",
                            color = if (allFilesAccess) WalkmanColors.LedGreen else WalkmanColors.LedCyan,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = "Lists songs & DSD/AIFF/ALAC files from every folder on internal & SD",
                            color = WalkmanColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                                        .setData(Uri.parse("package:${context.packageName}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WalkmanColors.TactileButton,
                            contentColor = WalkmanColors.TextPrimary
                        )
                    ) {
                        Text(if (allFilesAccess) "Granted" else "Grant", fontSize = 11.sp)
                    }
                }
            }
        }

        // Storage Volumes Summary
        SettingsCard(title = "Detected Storage Volumes") {
            if (volumes.isEmpty()) {
                Text("Scanning volumes...", color = WalkmanColors.TextSecondary, fontSize = 12.sp)
            } else {
                volumes.forEach { vol ->
                    val freeGb = vol.freeBytes / (1024f * 1024f * 1024f)
                    val totalGb = vol.totalBytes / (1024f * 1024f * 1024f)
                    Text(
                        text = "${vol.label} (${if (vol.isRemovable) "SD" else "Internal"}): %.1f / %.1f GB free".format(freeGb, totalGb),
                        color = WalkmanColors.TextPrimary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Library Backup & Restore
        SettingsCard(title = "Library Backup & Restore") {
            Text(
                text = "Current data: $playlistCount playlists • $favoriteCount favorites • $playCountEntries played tracks",
                color = WalkmanColors.TextPrimary,
                fontSize = 12.sp
            )
            if (!backupStatusMessage.isNullOrBlank()) {
                Text(
                    text = backupStatusMessage,
                    color = WalkmanColors.LedCyan,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SetupActionButton(
                    label = "Export Backup",
                    onClick = onExportBackup,
                    modifier = Modifier.weight(1f)
                )
                SetupActionButton(
                    label = "Restore Backup",
                    onClick = onImportBackup,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Launcher Escape Hatch & Connectivity Shortcuts (Nokia Launcher mode) or Mobile Mode
        if (BuildConfig.IS_HOME_LAUNCHER) {
            SettingsCard(title = "Home Launcher Controls & Shortcuts") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SetupActionButton(
                        label = "Android Settings",
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        },
                        modifier = Modifier.weight(1f)
                    )
                    SetupActionButton(
                        label = "Home Launcher",
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SetupActionButton(
                        label = "Chrome",
                        onClick = { DeviceShortcuts.openChrome(context) },
                        modifier = Modifier.weight(1f)
                    )
                    SetupActionButton(
                        label = "Quick Share",
                        onClick = { DeviceShortcuts.openQuickShare(context) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SetupActionButton(
                        label = "Bluetooth",
                        onClick = { DeviceShortcuts.openBluetoothSettings(context) },
                        modifier = Modifier.weight(1f)
                    )
                    SetupActionButton(
                        label = "Wi-Fi",
                        onClick = { DeviceShortcuts.openWifiSettings(context) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else {
            SettingsCard(title = "Mobile App Preview & Quick Shortcuts") {
                Text(
                    text = "Running as a standard Android app (Home Launcher and Assistant button stay untouched). Build 'nokiaLauncher' when deploying to Nokia 3.4.",
                    color = WalkmanColors.TextSecondary,
                    fontSize = 12.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SetupActionButton(
                        label = "Bluetooth",
                        onClick = { DeviceShortcuts.openBluetoothSettings(context) },
                        modifier = Modifier.weight(1f)
                    )
                    SetupActionButton(
                        label = "Wi-Fi",
                        onClick = { DeviceShortcuts.openWifiSettings(context) },
                        modifier = Modifier.weight(1f)
                    )
                    SetupActionButton(
                        label = "Quick Share",
                        onClick = { DeviceShortcuts.openQuickShare(context) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SetupActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = WalkmanColors.TactileButton,
            contentColor = WalkmanColors.TextPrimary
        ),
        modifier = modifier
    ) {
        Text(label, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(WalkmanColors.DeckSurface)
            .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            color = WalkmanColors.Accent,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        content()
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = WalkmanColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = WalkmanColors.TextSecondary, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
