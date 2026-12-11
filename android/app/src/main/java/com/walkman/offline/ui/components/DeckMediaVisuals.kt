package com.walkman.offline.ui.components

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.walkman.offline.audio.VisualizerSnapshot
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.LyricsRepository
import com.walkman.offline.data.TrackLyrics
import com.walkman.offline.playback.WalkmanArtworkProvider
import com.walkman.offline.ui.theme.WalkmanColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Pure-black OLED 12-band spectrum analyzer (Electric Cyan -> Crimson peaks). */
@Composable
fun OledSpectrumCanvas(
    snapshot: VisualizerSnapshot,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SPECTRUM // OLED",
                color = WalkmanColors.Accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp
            )
            Text(
                text = if (isPlaying) "LIVE PCM" else "PAUSED",
                color = if (isPlaying) WalkmanColors.LedGreen else WalkmanColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(vertical = 8.dp)
        ) {
            val bars = snapshot.bars
            val count = bars.size.coerceAtLeast(1)
            val gap = 6.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(4f)
            val maxH = size.height

            // Subtle baseline
            drawLine(
                color = Color(0xFF1E293B),
                start = Offset(0f, maxH - 2f),
                end = Offset(size.width, maxH - 2f),
                strokeWidth = 1.5f
            )

            for (i in 0 until count) {
                val mag = if (isPlaying) bars[i].coerceIn(0.03f, 1f) else 0.03f
                val barH = (mag * (maxH - 8f)).coerceAtLeast(4f)
                val x = i * (barWidth + gap)
                val y = maxH - barH
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            if (mag > 0.72f) WalkmanColors.AccentWarm else WalkmanColors.Accent,
                            Color(0xFF007799)
                        ),
                        startY = y,
                        endY = maxH
                    ),
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barH),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                )
                // Peak dot
                drawRect(
                    color = if (mag > 0.72f) WalkmanColors.AccentWarm else Color(0xFF99F6FF),
                    topLeft = Offset(x, (y - 4f).coerceAtLeast(0f)),
                    size = Size(barWidth, 2.5f)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("60Hz", "250Hz", "1kHz", "4kHz", "12kHz").forEach { lbl ->
                Text(
                    text = lbl,
                    color = WalkmanColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp
                )
            }
        }
    }
}

/** Classic Sony Twin-Needle Analog VU Meter with OLED black backdrop. */
@Composable
fun SonyVuMeterCanvas(
    snapshot: VisualizerSnapshot,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val leftAnim by animateFloatAsState(
        targetValue = if (isPlaying) snapshot.leftVu.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 85),
        label = "vuLeft"
    )
    val rightAnim by animateFloatAsState(
        targetValue = if (isPlaying) snapshot.rightVu.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 85),
        label = "vuRight"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "SONY // ANALOG VU",
                color = WalkmanColors.Accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp
            )
            Text(
                text = if (isPlaying) "L / R LEVEL" else "STANDBY",
                color = WalkmanColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            VuDialChannel(label = "L CH", level = leftAnim, modifier = Modifier.weight(1f))
            VuDialChannel(label = "R CH", level = rightAnim, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun VuDialChannel(label: String, level: Float, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF060A12))
            .border(1.dp, Color(0xFF233044), RoundedCornerShape(12.dp))
            .padding(8.dp)
    ) {
        Text(
            text = label,
            color = WalkmanColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 9.sp,
            modifier = Modifier.align(Alignment.TopStart)
        )
        Text(
            text = "+3dB",
            color = WalkmanColors.AccentWarm,
            fontFamily = FontFamily.Monospace,
            fontSize = 8.sp,
            modifier = Modifier.align(Alignment.TopEnd)
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
            val pivot = Offset(size.width / 2f, size.height * 0.92f)
            val radius = minOf(size.width * 0.44f, size.height * 0.72f)
            val startDeg = -132.0
            val endDeg = -48.0

            // Scale ticks (-20dB -> 0dB cyan, 0dB -> +3dB crimson)
            for (step in 0..8) {
                val frac = step / 8.0
                val deg = startDeg + (endDeg - startDeg) * frac
                val rad = deg * (PI / 180.0)
                val innerR = radius * 0.78f
                val outerR = radius * 0.95f
                val color = if (step >= 6) WalkmanColors.AccentWarm else WalkmanColors.Accent
                drawLine(
                    color = color.copy(alpha = 0.75f),
                    start = Offset(
                        pivot.x + (innerR * cos(rad)).toFloat(),
                        pivot.y + (innerR * sin(rad)).toFloat()
                    ),
                    end = Offset(
                        pivot.x + (outerR * cos(rad)).toFloat(),
                        pivot.y + (outerR * sin(rad)).toFloat()
                    ),
                    strokeWidth = 2.dp.toPx()
                )
            }

            // Needle angle
            val needleDeg = startDeg + (endDeg - startDeg) * level.toDouble()
            val needleRad = needleDeg * (PI / 180.0)
            drawLine(
                color = if (level > 0.78f) WalkmanColors.AccentWarm else Color(0xFFF8FAFC),
                start = pivot,
                end = Offset(
                    pivot.x + (radius * 0.92f * cos(needleRad)).toFloat(),
                    pivot.y + (radius * 0.92f * sin(needleRad)).toFloat()
                ),
                strokeWidth = 2.4.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawCircle(color = WalkmanColors.Accent, radius = 4.dp.toPx(), center = pivot)
        }
    }
}

/** Synced or unsynced offline lyrics viewer rendered inside Deck or Lockscreen artwork stage. */
@Composable
fun OfflineLyricsView(
    lyrics: TrackLyrics?,
    positionMs: Long,
    onSeekToMs: ((Long) -> Unit)?,
    modifier: Modifier = Modifier
) {
    if (lyrics == null || lyrics.lines.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color(0xFF020408))
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No offline .LRC file or embedded lyrics found for this track.",
                color = WalkmanColors.TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val activeIdx = remember(lyrics, positionMs) {
        LyricsRepository.findActiveLineIndex(lyrics, positionMs)
    }
    val listState = rememberLazyListState()

    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0 && activeIdx < lyrics.lines.size) {
            val target = (activeIdx - 2).coerceAtLeast(0)
            listState.animateScrollToItem(target)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF02040A))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (lyrics.isSynced) "SYNCED LYRICS" else "LYRICS",
                color = WalkmanColors.Accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp
            )
            Text(
                text = lyrics.sourceLabel,
                color = WalkmanColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(lyrics.lines) { idx, line ->
                val isCurrent = lyrics.isSynced && idx == activeIdx
                Text(
                    text = line.text,
                    color = when {
                        isCurrent -> WalkmanColors.Accent
                        idx < activeIdx && lyrics.isSynced -> Color(0xFF475569)
                        else -> WalkmanColors.TextPrimary.copy(alpha = 0.85f)
                    },
                    fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.Normal,
                    fontSize = if (isCurrent) 15.sp else 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (line.timeMs >= 0L && onSeekToMs != null) {
                                Modifier.clickable { onSeekToMs(line.timeMs) }
                            } else Modifier
                        )
                        .padding(vertical = 2.dp)
                )
            }
        }
    }
}

/** Shared Track Tag & Offline Cover Art Editor dialog usable from both Deck and Library. */
@Composable
fun TagAndCoverFixerDialog(
    track: AudioTrack,
    pickedCoverUri: Uri?,
    onPickCoverImage: () -> Unit,
    onSave: (title: String, artist: String, album: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var title by rememberSaveable(track.uriString) { mutableStateOf(track.title) }
    var artist by rememberSaveable(track.uriString) { mutableStateOf(track.artist) }
    var album by rememberSaveable(track.uriString) { mutableStateOf(track.album) }
    var previewBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(track.uri, track.albumArtUri, pickedCoverUri) {
        previewBitmap = withContext(Dispatchers.IO) {
            if (pickedCoverUri != null) {
                WalkmanArtworkProvider.loadTrackBitmap(context, null, pickedCoverUri, maxDim = 256)
            } else {
                WalkmanArtworkProvider.loadTrackBitmap(context, track.uri, track.albumArtUri, maxDim = 256)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = WalkmanColors.DeckSurface,
        title = {
            Text(
                text = "EDIT TAGS & COVER ART",
                color = WalkmanColors.Accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        },
        text = {
            Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF04060B))
                            .border(1.dp, WalkmanColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = previewBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Cover Preview",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text("NONE", color = WalkmanColors.TextSecondary, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    Button(
                        onClick = onPickCoverImage,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = WalkmanColors.TactileButton,
                            contentColor = WalkmanColors.Accent
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (pickedCoverUri != null) "Cover Selected ✓" else "Attach Offline Image",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Track Title") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = WalkmanColors.Accent,
                        unfocusedBorderColor = WalkmanColors.TactileBorder,
                        focusedTextColor = WalkmanColors.TextPrimary,
                        unfocusedTextColor = WalkmanColors.TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Artist") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = WalkmanColors.Accent,
                        unfocusedBorderColor = WalkmanColors.TactileBorder,
                        focusedTextColor = WalkmanColors.TextPrimary,
                        unfocusedTextColor = WalkmanColors.TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Album") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = WalkmanColors.Accent,
                        unfocusedBorderColor = WalkmanColors.TactileBorder,
                        focusedTextColor = WalkmanColors.TextPrimary,
                        unfocusedTextColor = WalkmanColors.TextPrimary
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, artist, album) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = WalkmanColors.Accent,
                    contentColor = Color.Black
                )
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = WalkmanColors.TextSecondary)
            }
        }
    )
}
