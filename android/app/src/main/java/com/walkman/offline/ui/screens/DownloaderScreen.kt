package com.walkman.offline.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.walkman.offline.data.DownloadEngine
import com.walkman.offline.data.WalkmanSettings
import com.walkman.offline.download.DownloadStatus
import com.walkman.offline.download.DownloadTaskItem
import com.walkman.offline.ui.theme.WalkmanColors

@Composable
fun DownloaderScreen(
    settings: WalkmanSettings,
    tasks: List<DownloadTaskItem>,
    onEngineSelect: (DownloadEngine) -> Unit,
    onToggleSaveToSd: (Boolean) -> Unit,
    onPickSdFolder: () -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onEnqueueDownload: (String, String?) -> Unit
) {
    var urlInput by rememberSaveable { mutableStateOf("") }
    var filenameInput by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(WalkmanColors.ChassisBlack)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Downloads",
            color = WalkmanColors.Accent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 24.sp
        )
        Text(
            text = "Save direct HTTPS audio links for offline listening. Up to 200 links per batch; each file is verified before saving.",
            color = WalkmanColors.TextSecondary,
            fontSize = 12.sp
        )

        // Engine Toggle: OkHttp vs DownloadManager
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DownloadEngine.entries.forEach { engine ->
                FilterChip(
                    selected = settings.downloadEngine == engine,
                    onClick = { onEngineSelect(engine) },
                    label = { Text(engine.label, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = WalkmanColors.Accent,
                        selectedLabelColor = Color.Black
                    )
                )
            }
        }

        // SD Card Destination Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(WalkmanColors.DeckSurface)
                .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Save to microSD when available", color = WalkmanColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = if (settings.safMusicTreeUri != null) "SAF SD Folder linked" else "Uses app SD Music folder or pick SAF folder",
                    color = WalkmanColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            Switch(checked = settings.saveDownloadsToSdCard, onCheckedChange = onToggleSaveToSd)
        }

        Button(
            onClick = onPickSdFolder,
            colors = ButtonDefaults.buttonColors(
                containerColor = WalkmanColors.TactileButton,
                contentColor = WalkmanColors.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.SdStorage, contentDescription = null, tint = WalkmanColors.Accent)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Choose microSD Music Folder (SAF)", fontSize = 12.sp)
        }

        OutlinedTextField(
            value = urlInput,
            onValueChange = { urlInput = it.take(128_000) },
            label = { Text("Direct Audio URL(s)") },
            placeholder = { Text("https://example.com/track.mp3") },
            minLines = 2,
            maxLines = 4,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = WalkmanColors.Accent,
                unfocusedBorderColor = WalkmanColors.TactileBorder,
                focusedTextColor = WalkmanColors.TextPrimary,
                unfocusedTextColor = WalkmanColors.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = filenameInput,
            onValueChange = { filenameInput = it },
            label = { Text("Optional Filename (single URL)") },
            placeholder = { Text("01_track.flac") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = WalkmanColors.Accent,
                unfocusedBorderColor = WalkmanColors.TactileBorder,
                focusedTextColor = WalkmanColors.TextPrimary,
                unfocusedTextColor = WalkmanColors.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                if (urlInput.isNotBlank()) {
                    onEnqueueDownload(urlInput, filenameInput.takeIf { it.isNotBlank() })
                    urlInput = ""
                    filenameInput = ""
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = WalkmanColors.Accent,
                contentColor = Color.Black
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.Download, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Save Track Offline", fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "DOWNLOAD QUEUE (${tasks.size})",
            color = WalkmanColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp
        )

        } }
            items(tasks, key = { it.id }) { task ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(WalkmanColors.DeckSurface)
                        .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = task.fileName,
                            color = WalkmanColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = task.status.name,
                            color = when (task.status) {
                                DownloadStatus.COMPLETED -> WalkmanColors.LedGreen
                                DownloadStatus.FAILED -> WalkmanColors.DangerRed
                                else -> WalkmanColors.Accent
                            },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(task.status in setOf(DownloadStatus.FAILED,DownloadStatus.PAUSED,DownloadStatus.CANCELLED)) TextButton(onClick={onRetry(task.id)}) { Text(if(task.status==DownloadStatus.PAUSED) "Resume" else "Retry") }
                        if(task.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING,DownloadStatus.PAUSED)) TextButton(onClick={onCancel(task.id)}) { Text("Cancel",color=WalkmanColors.TextSecondary) }
                    }
                    if (task.status == DownloadStatus.DOWNLOADING) {
                        if(task.totalBytes<=0) LinearProgressIndicator(color=WalkmanColors.Accent,trackColor=WalkmanColors.TactileBorder,modifier=Modifier.fillMaxWidth())
                        else LinearProgressIndicator(
                            progress = { task.progressPercent / 100f },
                            color = WalkmanColors.Accent,
                            trackColor = WalkmanColors.TactileBorder,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(
                        text = "${task.engine.label} • ${task.statusMessage}",
                        color = WalkmanColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }
    }
}
