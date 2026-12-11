package com.walkman.offline.ui.screens

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.walkman.offline.PlaybackUiState
import com.walkman.offline.ui.theme.WalkmanColors
import kotlin.math.abs

/**
 * Fullscreen Commute Gesture Deck:
 * - Tap anywhere -> Play / Pause
 * - Long-Press anywhere -> Toggle Shuffle (plus dedicated bold Shuffle button below)
 * - Swipe Left -> Next Track
 * - Swipe Right -> Previous Track
 * - Swipe Up / Down -> Volume Up / Down
 */
@Composable
fun CommuteModeOverlay(
    uiState: PlaybackUiState,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onExit: () -> Unit
) {
    val currentShuffle by rememberUpdatedState(uiState.shuffleEnabled)
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var dragDx by remember { mutableFloatStateOf(0f) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    var gestureHint by remember {
        mutableStateOf("TAP: PLAY/PAUSE  •  HOLD: SHUFFLE  •  SWIPE L/R: SKIP  •  U/D: VOL")
    }

    Box(
        modifier = Modifier
            .fillMaxSize().systemBarsPadding()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF080D14), Color(0xFF000000))
                )
            )
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onPlayPause() },
                    onLongPress = {
                        onToggleShuffle()
                        gestureHint = if (!currentShuffle) "SHUFFLE ON" else "SHUFFLE OFF"
                    }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        dragDx = 0f
                        dragDy = 0f
                    },
                    onDrag = { _, dragAmount ->
                        dragDx += dragAmount.x
                        dragDy += dragAmount.y
                    },
                    onDragEnd = {
                        val threshold = 90f
                        if (abs(dragDx) > abs(dragDy)) {
                            if (dragDx < -threshold) {
                                gestureHint = "NEXT TRACK >>"
                                onNext()
                            } else if (dragDx > threshold) {
                                gestureHint = "<< PREVIOUS TRACK"
                                onPrevious()
                            }
                        } else {
                            if (dragDy < -threshold) {
                                audioManager.adjustStreamVolume(
                                    AudioManager.STREAM_MUSIC,
                                    AudioManager.ADJUST_RAISE,
                                    AudioManager.FLAG_SHOW_UI
                                )
                                gestureHint = "VOLUME +"
                            } else if (dragDy > threshold) {
                                audioManager.adjustStreamVolume(
                                    AudioManager.STREAM_MUSIC,
                                    AudioManager.ADJUST_LOWER,
                                    AudioManager.FLAG_SHOW_UI
                                )
                                gestureHint = "VOLUME -"
                            }
                        }
                    }
                )
            }
            .padding(24.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.DirectionsCar,
                    contentDescription = null,
                    tint = WalkmanColors.Accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = "COMMUTE GESTURE DECK",
                    color = WalkmanColors.Accent,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(WalkmanColors.TactileButton)
                    .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(12.dp))
                    .clickable(onClick = onExit)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Exit", tint = WalkmanColors.TextPrimary, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(4.dp))
                Text("EXIT", color = WalkmanColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = WalkmanColors.Accent,
                modifier = Modifier.size(112.dp)
            )
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = uiState.currentTrack?.title ?: "No Track Loaded",
                color = WalkmanColors.TextPrimary,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 26.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = uiState.currentTrack?.artist ?: "",
                color = WalkmanColors.TextSecondary,
                fontSize = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "${formatTime(uiState.positionMs)} / ${formatTime(uiState.durationMs)}",
                color = WalkmanColors.LedCyan,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Bold Tactile Shuffle Toggle Pill in Commute Gesture Deck
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        if (uiState.shuffleEnabled) WalkmanColors.Accent else WalkmanColors.TactileButton
                    )
                    .border(
                        1.5.dp,
                        if (uiState.shuffleEnabled) WalkmanColors.AccentWarm else WalkmanColors.TactileBorder,
                        RoundedCornerShape(16.dp)
                    )
                    .clickable {
                        onToggleShuffle()
                        gestureHint = if (!currentShuffle) "SHUFFLE ON" else "SHUFFLE OFF"
                    }
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shuffle,
                    contentDescription = "Toggle Shuffle",
                    tint = if (uiState.shuffleEnabled) Color.Black else WalkmanColors.TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (uiState.shuffleEnabled) "SHUFFLE: ON" else "SHUFFLE: OFF",
                    color = if (uiState.shuffleEnabled) Color.Black else WalkmanColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp
                )
            }

            Text(
                text = gestureHint,
                color = WalkmanColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
    }
}
