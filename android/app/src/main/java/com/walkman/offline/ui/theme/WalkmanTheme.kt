package com.walkman.offline.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object WalkmanColors {
    val ChassisBlack = Color(0xFF07090D)
    val DeckSurface = Color(0xFF10141B)
    val DeckSurfaceElevated = Color(0xFF19212B)
    val TactileButton = Color(0xFF202A35)
    val TactileBorder = Color(0xFF303C4A)
    val ActiveRowBg = Color(0xFF16332F)
    val Accent = Color(0xFFA8E6DF) // Soft mint: primary playback and selection
    val AccentWarm = Color(0xFFF5B76A)  // Warm amber: secondary emphasis
    val LedGreen = Color(0xFFA8E6BD)
    val LedCyan = Color(0xFFA8CAD8)
    val TextPrimary = Color(0xFFF3F4F6)
    val TextSecondary = Color(0xFFA3ADBA)
    val DangerRed = Color(0xFFFF8787)
}

private val WalkmanDarkScheme = darkColorScheme(
    primary = WalkmanColors.Accent,
    onPrimary = Color.Black,
    secondary = WalkmanColors.AccentWarm,
    onSecondary = Color.White,
    background = WalkmanColors.ChassisBlack,
    onBackground = WalkmanColors.TextPrimary,
    surface = WalkmanColors.DeckSurface,
    onSurface = WalkmanColors.TextPrimary,
    surfaceVariant = WalkmanColors.TactileButton,
    onSurfaceVariant = WalkmanColors.TextSecondary,
    outline = WalkmanColors.TactileBorder
)

private val WalkmanTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 21.sp,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        letterSpacing = 0.9.sp
    )
)

@Composable
fun WalkmanTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = WalkmanDarkScheme,
        typography = WalkmanTypography,
        content = content
    )
}
