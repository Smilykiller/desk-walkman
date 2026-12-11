package com.walkman.offline.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.walkman.offline.PlaybackUiState
import com.walkman.offline.playback.WalkmanArtworkProvider
import com.walkman.offline.ui.theme.WalkmanColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MiniPlayer(state: PlaybackUiState, onOpen: () -> Unit, onPlayPause: () -> Unit, onNext: () -> Unit) {
    val track=state.currentTrack ?: return
    val context=LocalContext.current
    var artwork by remember(track.uriString, track.albumArtUriString) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(track.uriString, track.albumArtUriString) {
        artwork = withContext(Dispatchers.IO) { WalkmanArtworkProvider.loadTrackBitmap(context,track.uri,track.albumArtUri,96) }?.asImageBitmap()
    }
    Column(Modifier.padding(horizontal=12.dp,vertical=6.dp).clip(RoundedCornerShape(18.dp))
        .background(WalkmanColors.DeckSurfaceElevated).clickable(onClick=onOpen)) {
        Row(Modifier.fillMaxWidth().padding(start=10.dp,end=4.dp,top=8.dp,bottom=7.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(WalkmanColors.TactileButton),contentAlignment=Alignment.Center) {
                artwork?.let { Image(it,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
                    ?: Icon(Icons.Rounded.MusicNote,null,tint=WalkmanColors.Accent)
            }
            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                Text(track.title,color=WalkmanColors.TextPrimary,fontWeight=FontWeight.SemiBold,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(track.artist,color=WalkmanColors.TextSecondary,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            IconButton(onClick=onPlayPause) { Icon(if(state.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,if(state.playWhenReady)"Pause" else "Play",tint=WalkmanColors.Accent) }
            IconButton(onClick=onNext) { Icon(Icons.Rounded.SkipNext,"Next track",tint=WalkmanColors.TextPrimary) }
        }
        LinearProgressIndicator(progress={ if(state.durationMs>0)(state.positionMs.toFloat()/state.durationMs).coerceIn(0f,1f)else 0f },
            modifier=Modifier.fillMaxWidth().height(2.dp),color=WalkmanColors.Accent,trackColor=WalkmanColors.TactileBorder)
    }
}
