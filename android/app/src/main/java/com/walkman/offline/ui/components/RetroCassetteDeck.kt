package com.walkman.offline.ui.components

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.walkman.offline.audio.DeckVisualMode
import com.walkman.offline.audio.VisualizerSnapshot
import com.walkman.offline.data.TrackLyrics
import com.walkman.offline.playback.WalkmanArtworkProvider
import com.walkman.offline.ui.theme.WalkmanColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Pure-black anodized Walkman deck hero card featuring clickable track metadata,
 * 1-tap Favorite heart toggle, swipeable artwork, toggleable OLED Visualizer / Sony VU Meter,
 * and non-intrusive offline synced Lyrics flip overlay.
 */
@Composable
fun RetroCassetteDeck(
    title: String,
    artist: String,
    formatLabel: String,
    isPlaying: Boolean,
    playbackSpeed: Float,
    progressFraction: Float,
    positionMs: Long,
    storageBadge: String,
    trackUri: Uri? = null,
    albumArtUri: Uri? = null,
    artworkStageHeight: Dp = 248.dp,
    isFavorite: Boolean = false,
    visualMode: DeckVisualMode = DeckVisualMode.ARTWORK,
    visualizerSnapshot: VisualizerSnapshot = VisualizerSnapshot(),
    lyrics: TrackLyrics? = null,
    showLyricsOverlay: Boolean = false,
    onToggleLyrics: (() -> Unit)? = null,
    onSeekToMs: ((Long) -> Unit)? = null,
    onEditTagsAndCover: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onTitleClick: (() -> Unit)? = null,
    onArtworkTap: (() -> Unit)? = null,
    onArtworkSwipeNext: (() -> Unit)? = null,
    onArtworkSwipePrevious: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context=LocalContext.current
    val haptics=LocalHapticFeedback.current
    val next by rememberUpdatedState(onArtworkSwipeNext)
    val previous by rememberUpdatedState(onArtworkSwipePrevious)
    val tap by rememberUpdatedState(onArtworkTap)
    var thumbnail by remember(trackUri, albumArtUri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(trackUri, albumArtUri) {
        thumbnail = withContext(Dispatchers.IO) { WalkmanArtworkProvider.loadTrackBitmap(context,trackUri,albumArtUri,512) }?.asImageBitmap()
    }
    var dx by remember { mutableFloatStateOf(0f) }
    val threshold=with(androidx.compose.ui.platform.LocalDensity.current){64.dp.toPx()}
    Column(modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().height(artworkStageHeight),contentAlignment=Alignment.Center) {
            Box(Modifier.fillMaxHeight().aspectRatio(1f).clip(RoundedCornerShape(22.dp)).background(WalkmanColors.DeckSurfaceElevated)
                .pointerInput(showLyricsOverlay) { detectTapGestures(onTap={if(!showLyricsOverlay)tap?.invoke()}) }
                .pointerInput(showLyricsOverlay) {
                    detectDragGestures(onDragStart={dx=0f},onDragCancel={dx=0f},onDragEnd={
                        if(kotlin.math.abs(dx)>threshold) { haptics.performHapticFeedback(HapticFeedbackType.LongPress);if(dx<0)next?.invoke()else previous?.invoke() };dx=0f
                    },onDrag={change,amount-> if(kotlin.math.abs(amount.x)>kotlin.math.abs(amount.y)){dx+=amount.x;change.consume()} })
                },contentAlignment=Alignment.Center) {
                when {
                    showLyricsOverlay && lyrics!=null -> OfflineLyricsView(lyrics,positionMs,onSeekToMs,Modifier.fillMaxSize())
                    visualMode==DeckVisualMode.SPECTRUM -> OledSpectrumCanvas(visualizerSnapshot,isPlaying,Modifier.fillMaxSize())
                    visualMode==DeckVisualMode.VU_METER -> SonyVuMeterCanvas(visualizerSnapshot,isPlaying,Modifier.fillMaxSize())
                    thumbnail!=null -> Image(thumbnail!!,"$title cover",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                    else -> PolishedMissingArtworkPlaceholder(title,onEditTagsAndCover)
                }
                if(lyrics!=null && onToggleLyrics!=null) Box(Modifier.fillMaxSize().padding(10.dp)) { LyricsOverlayControls(showLyricsOverlay,onToggleLyrics) }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).then(if(onTitleClick!=null)Modifier.clickable(onClick=onTitleClick)else Modifier)) {
                Text(title,color=WalkmanColors.TextPrimary,fontWeight=FontWeight.Bold,fontSize=23.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(artist,color=WalkmanColors.TextSecondary,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(onToggleFavorite!=null) IconButton(onClick=onToggleFavorite,modifier=Modifier.size(48.dp)) {
                Icon(if(isFavorite)Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,if(isFavorite)"Remove favorite" else "Add favorite",tint=if(isFavorite)WalkmanColors.AccentWarm else WalkmanColors.TextSecondary)
            }
        }
        if(formatLabel.isNotBlank()) Text(formatLabel,color=WalkmanColors.TextSecondary,fontSize=11.sp,modifier=Modifier.fillMaxWidth(),maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

@Composable
fun BoxScope.LyricsOverlayControls(
    showLyricsOverlay: Boolean,
    onToggleLyrics: () -> Unit
) {
    Row(
        modifier = Modifier
            .align(Alignment.TopEnd)
            .clip(RoundedCornerShape(9.dp))
            .background(
                if (showLyricsOverlay) WalkmanColors.Accent.copy(alpha = 0.22f)
                else Color(0xCC06090F)
            )
            .border(
                1.dp,
                if (showLyricsOverlay) WalkmanColors.Accent else Color(0xFF283448),
                RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onToggleLyrics)
            .heightIn(min=48.dp).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Lyrics,
            contentDescription = "Lyrics",
            tint = if (showLyricsOverlay) WalkmanColors.Accent else WalkmanColors.LedCyan,
            modifier = Modifier.size(12.dp)
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = if (showLyricsOverlay) "COVER" else "LYRICS",
            color = if (showLyricsOverlay) WalkmanColors.Accent else WalkmanColors.TextPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
    }

}

@Composable
fun PolishedMissingArtworkPlaceholder(
    title: String,
    onFixCover: (() -> Unit)?
) {
    val initials = remember(title) {
        title.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifBlank { "WM" }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0xFF121C2D), Color(0xFF05070B))
                    )
                )
                .border(1.5.dp, WalkmanColors.Accent.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .border(1.dp, WalkmanColors.AccentWarm.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = WalkmanColors.Accent.copy(alpha = 0.35f),
                    modifier = Modifier.size(52.dp)
                )
                Text(
                    text = initials,
                    color = WalkmanColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (onFixCover != null) {
            Text(
                text = "+ ADD COVER ART",
                color = WalkmanColors.LedCyan,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF0C1524))
                    .border(1.dp, WalkmanColors.LedCyan.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                    .clickable(onClick = onFixCover)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        } else {
            Text(
                text = "OFFLINE AUDIO",
                color = WalkmanColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp
            )
        }
    }
}
