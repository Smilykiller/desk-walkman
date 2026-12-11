package com.walkman.offline.ui.screens

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.walkman.offline.PlaybackUiState
import com.walkman.offline.ui.theme.WalkmanColors

/**
 * Pocket-Lock mode:
 * - Dims display brightness to a readable 12% level (0.12f) to conserve battery while remaining legible.
 * - Blocks accidental pocket touches.
 * - Hold Volume Up/Down to skip; short clicks adjust media volume.
 * - Long-press the unlock pill to exit Pocket-Lock.
 */
@Composable
fun PocketLockOverlay(
    uiState: PlaybackUiState,
    onUnlock: () -> Unit
) {
    val context = LocalContext.current

    DisposableEffect(Unit) {
        val activity = context as? Activity
        val window = activity?.window
        val prevBrightness = window?.attributes?.screenBrightness ?: -1f
        window?.let { w ->
            val lp = w.attributes
            lp.screenBrightness = 0.12f
            w.attributes = lp
        }
        onDispose {
            window?.let { w ->
                val lp = w.attributes
                lp.screenBrightness = prevBrightness
                w.attributes = lp
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize().systemBarsPadding()
            .background(Color(0xFF000000))
            .pointerInput(Unit) {
                detectTapGestures { }
            }
            .padding(24.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = WalkmanColors.Accent,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = "POCKET-LOCK ACTIVE",
                color = WalkmanColors.AccentWarm,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            Text(
                text = uiState.currentTrack?.title ?: "Paused",
                color = WalkmanColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                textAlign = TextAlign.Center
            )
            Text(
                text = uiState.currentTrack?.artist ?: "",
                color = WalkmanColors.TextSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "HOLD VOL+ = NEXT TRACK  •  HOLD VOL- = PREV TRACK\n1x / 2x CLICK = VOLUME",
                color = WalkmanColors.LedCyan,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(26.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF141821))
                    .border(1.5.dp, WalkmanColors.Accent.copy(alpha = 0.8f), RoundedCornerShape(16.dp))
                    .semantics { customActions=listOf(CustomAccessibilityAction("Unlock pocket controls") { onUnlock(); true }) }
                    .pointerInput(Unit) {
                        detectTapGestures(onLongPress = { onUnlock() })
                    }
                    .padding(horizontal = 28.dp, vertical = 16.dp)
            ) {
                Text(
                    text = "HOLD HERE TO UNLOCK",
                    color = WalkmanColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }
    }
}
