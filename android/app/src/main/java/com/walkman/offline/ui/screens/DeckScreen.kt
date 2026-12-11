package com.walkman.offline.ui.screens

import android.media.MediaMetadataRetriever
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.walkman.offline.PlaybackUiState
import com.walkman.offline.audio.DeckVisualMode
import com.walkman.offline.audio.EqPreset
import com.walkman.offline.audio.EqState
import com.walkman.offline.audio.WalkmanVisualizerBridge
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.LyricsRepository
import com.walkman.offline.data.SmartTempoMode
import com.walkman.offline.data.TrackLyrics
import com.walkman.offline.data.WalkmanSettings
import com.walkman.offline.hardware.DeviceShortcuts
import com.walkman.offline.playback.AudioOutputKind
import com.walkman.offline.playback.AudioOutputOption
import com.walkman.offline.playback.WalkmanPlaybackService
import com.walkman.offline.ui.components.RetroCassetteDeck
import com.walkman.offline.ui.theme.WalkmanColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DeckScreen(
    uiState: PlaybackUiState,
    settings: WalkmanSettings,
    eqState: EqState,
    eqPresets: List<EqPreset>,
    sleepRemainingSec: Long,
    activeOutputRoute: String,
    availableOutputs: List<AudioOutputOption>,
    activeAudioFormatLabel: String,
    favoriteUris: Set<String>,
    onToggleFavorite: (String) -> Unit,
    onSelectAudioOutput: (Int) -> Unit,
    onCycleVisualMode: () -> Unit,
    onOpenTagEditor: (AudioTrack) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSetSleepTimer: (Int) -> Unit,
    onEnablePocketLock: () -> Unit,
    onEnableCommuteMode: () -> Unit,
    onApplyEq: (Boolean, List<Int>, Int, Int) -> Unit,
    onBuildSmartTempoQueue: (SmartTempoMode) -> Unit,
    onSelectQueueIndex: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit
) {
    var showEqSheet by rememberSaveable { mutableStateOf(false) }
    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var showSleepDialog by rememberSaveable { mutableStateOf(false) }
    var showTrackDetailsSheet by rememberSaveable { mutableStateOf(false) }
    var showOutputPickerDialog by rememberSaveable { mutableStateOf(false) }
    var expandSpeedPicker by rememberSaveable { mutableStateOf(false) }
    var showLyricsOverlay by rememberSaveable { mutableStateOf(false) }
    var trackLyrics by remember { mutableStateOf<TrackLyrics?>(null) }
    val track=uiState.currentTrack
    val context=LocalContext.current
    val lifecycleOwner=LocalLifecycleOwner.current
    val activeOption=availableOutputs.firstOrNull { it.isActive }
    val visualizerSnapshot by WalkmanVisualizerBridge.snapshot.collectAsStateWithLifecycle()
    LaunchedEffect(track?.uriString,track?.lastModifiedSec,track?.sizeBytes) {
        showLyricsOverlay=false
        trackLyrics=LyricsRepository.loadLyricsForTrack(context,track)
    }
    val needsVisualizer=settings.deckVisualMode!=DeckVisualMode.ARTWORK && uiState.isPlaying && !showLyricsOverlay && !settings.pocketLockEnabled && !settings.commuteModeEnabled
    DisposableEffect(lifecycleOwner,needsVisualizer) {
        val observer=LifecycleEventObserver { _,event ->
            if(event==Lifecycle.Event.ON_RESUME) WalkmanVisualizerBridge.setUiActive(needsVisualizer)
            if(event==Lifecycle.Event.ON_PAUSE) WalkmanVisualizerBridge.setUiActive(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        WalkmanVisualizerBridge.setUiActive(needsVisualizer && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer);WalkmanVisualizerBridge.setUiActive(false) }
    }
    var dragging by remember { mutableStateOf(false) }
    var preview by remember { mutableFloatStateOf(0f) }
    val duration=uiState.durationMs.coerceAtLeast(1)
    val progress=(uiState.positionMs.toFloat()/duration).coerceIn(0f,1f)
    BoxWithConstraints(Modifier.fillMaxSize().background(WalkmanColors.ChassisBlack)) {
        val stage=(maxHeight*0.36f).coerceIn(156.dp,256.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=22.dp,vertical=10.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("WALKMAN",color=WalkmanColors.TextPrimary,fontWeight=FontWeight.ExtraBold,fontSize=23.sp,letterSpacing=2.sp)
                    Text("YOUR OFFLINE COLLECTION",color=WalkmanColors.TextSecondary,fontSize=10.sp,letterSpacing=1.2.sp)
                }
                IconButton(onClick=onEnablePocketLock) { Icon(Icons.Rounded.Lock,"Pocket lock",tint=WalkmanColors.TextSecondary) }
                IconButton(onClick=onEnableCommuteMode) { Icon(Icons.Rounded.DirectionsCar,"Commute controls",tint=WalkmanColors.TextSecondary) }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=onCycleVisualMode) { Icon(Icons.Rounded.GraphicEq,null,Modifier.size(16.dp));Spacer(Modifier.width(6.dp));Text(settings.deckVisualMode.label,fontSize=12.sp) }
                TextButton(onClick={showOutputPickerDialog=true}) { Icon(iconForOutputKind(activeOption?.kind),null,Modifier.size(16.dp));Spacer(Modifier.width(6.dp));Text(activeOutputRoute,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=150.dp)) }
            }
            RetroCassetteDeck(title=track?.title ?: "Your music, offline",artist=track?.artist ?: "Open Library to choose a track",
                formatLabel=listOfNotNull(track?.formatLabel,activeAudioFormatLabel.takeIf(String::isNotBlank)).joinToString(" · "),
                isPlaying=uiState.isPlaying,playbackSpeed=uiState.playbackSpeed,progressFraction=progress,positionMs=uiState.positionMs,
                storageBadge=track?.storageVolume ?: "",trackUri=track?.uri,albumArtUri=track?.albumArtUri,artworkStageHeight=stage,
                isFavorite=track!=null && track.uriString in favoriteUris,visualMode=settings.deckVisualMode,visualizerSnapshot=visualizerSnapshot,
                lyrics=trackLyrics,showLyricsOverlay=showLyricsOverlay,onToggleLyrics={showLyricsOverlay=!showLyricsOverlay},onSeekToMs=onSeek,
                onEditTagsAndCover=track?.let { { onOpenTagEditor(it) } },onToggleFavorite=track?.let { { onToggleFavorite(it.uriString) } },
                onTitleClick={if(track!=null)showTrackDetailsSheet=true},onArtworkTap=onPlayPause,onArtworkSwipeNext=onNext,onArtworkSwipePrevious=onPrevious)
            if(uiState.isBuffering) Text("Loading audio...",color=WalkmanColors.TextSecondary,fontSize=12.sp)
            Column(Modifier.fillMaxWidth()) {
                Slider(value=if(dragging)preview else progress,onValueChange={dragging=true;preview=it},
                    onValueChangeFinished={onSeek((preview*duration).toLong());dragging=false},enabled=track!=null && uiState.durationMs>0,
                    modifier=Modifier.fillMaxWidth().semantics { contentDescription="Playback position" })
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text(formatTime(if(dragging)(preview*duration).toLong() else uiState.positionMs),fontSize=12.sp,color=WalkmanColors.TextSecondary)
                    Text(formatTime(uiState.durationMs),fontSize=12.sp,color=WalkmanColors.TextSecondary)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=onToggleShuffle,modifier=Modifier.semantics { stateDescription=if(uiState.shuffleEnabled)"Shuffle on" else "Shuffle off" }) { Icon(Icons.Rounded.Shuffle,"Shuffle",tint=if(uiState.shuffleEnabled)WalkmanColors.Accent else WalkmanColors.TextSecondary) }
                IconButton(onClick=onPrevious,modifier=Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipPrevious,"Previous track",Modifier.size(34.dp),tint=WalkmanColors.TextPrimary) }
                FilledIconButton(onClick=onPlayPause,enabled=track!=null,modifier=Modifier.size(76.dp),colors=IconButtonDefaults.filledIconButtonColors(containerColor=WalkmanColors.Accent,contentColor=Color(0xFF102522))) {
                    Icon(if(uiState.playWhenReady)Icons.Rounded.Pause else Icons.Rounded.PlayArrow,if(uiState.playWhenReady)"Pause" else "Play",Modifier.size(38.dp))
                }
                IconButton(onClick=onNext,modifier=Modifier.size(56.dp)) { Icon(Icons.Rounded.SkipNext,"Next track",Modifier.size(34.dp),tint=WalkmanColors.TextPrimary) }
                IconButton(onClick=onCycleRepeat,modifier=Modifier.semantics { stateDescription=when(uiState.repeatMode){Player.REPEAT_MODE_ALL->"Repeat all";Player.REPEAT_MODE_ONE->"Repeat one";else->"Repeat off"} }) {
                    Icon(if(uiState.repeatMode==Player.REPEAT_MODE_ONE)Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,"Repeat",tint=if(uiState.repeatMode!=Player.REPEAT_MODE_OFF)WalkmanColors.Accent else WalkmanColors.TextSecondary)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top=4.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                TextButton(onClick={showEqSheet=true}) { Icon(Icons.Rounded.Equalizer,null,Modifier.size(17.dp));Spacer(Modifier.width(5.dp));Text("Sound",fontSize=12.sp) }
                TextButton(onClick={expandSpeedPicker=true}) { Text(formatSpeedBadge(uiState.playbackSpeed),fontSize=12.sp) }
                TextButton(onClick={showSleepDialog=true}) { Icon(Icons.Rounded.Timer,null,Modifier.size(17.dp));Spacer(Modifier.width(5.dp));Text(if(sleepRemainingSec>0)formatTime(sleepRemainingSec*1000) else "Sleep",fontSize=12.sp) }
                TextButton(onClick={showQueueSheet=true}) { Icon(Icons.AutoMirrored.Rounded.QueueMusic,null,Modifier.size(17.dp));Spacer(Modifier.width(5.dp));Text("Queue",fontSize=12.sp) }
            }
        }
    }
    if(expandSpeedPicker) ModalBottomSheet(onDismissRequest={expandSpeedPicker=false},containerColor=WalkmanColors.DeckSurface) {
        Column(Modifier.fillMaxWidth().padding(24.dp)) {
            Text("Playback speed",fontSize=22.sp,fontWeight=FontWeight.Bold)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(0.5f,0.75f,1f,1.25f,1.5f,1.75f,2f).forEach { speed ->
                    FilterChip(selected=kotlin.math.abs(uiState.playbackSpeed-speed)<0.02f,onClick={onSpeedChange(speed);expandSpeedPicker=false},label={Text(formatSpeedBadge(speed))})
                }
            }
            Text("Sound processing uses the compatible PCM path.",color=WalkmanColors.TextSecondary,fontSize=12.sp)
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showEqSheet) {
        ModalBottomSheet(
            onDismissRequest = { showEqSheet = false },
            containerColor = WalkmanColors.DeckSurface
        ) {
            EqualizerSheetContent(
                eqState = eqState,
                presets = eqPresets,
                onApplyEq = onApplyEq
            )
        }
    }

    if (showQueueSheet) {
        ModalBottomSheet(
            onDismissRequest = { showQueueSheet = false },
            containerColor = WalkmanColors.DeckSurface
        ) {
            QueueAndTempoSheetContent(
                uiState = uiState,
                smartTempoMode = settings.smartTempoMode,
                onBuildSmartTempo = onBuildSmartTempoQueue,
                onSelectIndex = { idx ->
                    onSelectQueueIndex(idx)
                    showQueueSheet = false
                },
                onRemoveIndex = onRemoveFromQueue,
                onMoveItem = onMoveQueueItem
            )
        }
    }

    if (showTrackDetailsSheet && track != null) {
        ModalBottomSheet(
            onDismissRequest = { showTrackDetailsSheet = false },
            containerColor = WalkmanColors.DeckSurface
        ) {
            TrackFileDetailsSheet(
                track = track,
                activeOutputRoute = activeOutputRoute,
                activeAudioFormatLabel = activeAudioFormatLabel,
                onEditTagsAndCover = {
                    showTrackDetailsSheet = false
                    onOpenTagEditor(track)
                }
            )
        }
    }

    if (showOutputPickerDialog) {
        val options = availableOutputs.ifEmpty {
            listOf(
                AudioOutputOption(
                    deviceId = WalkmanPlaybackService.AUDIO_DEVICE_AUTO,
                    label = activeOutputRoute,
                    subtitle = "Active System Route",
                    kind = AudioOutputKind.SPEAKER,
                    isActive = true,
                    isSelectableInPlayer = true
                )
            )
        }
        AlertDialog(
            onDismissRequest = { showOutputPickerDialog = false },
            containerColor = WalkmanColors.DeckSurface,
            title = {
                Column {
                    Text(
                        text = "AUDIO OUTPUT DEVICE",
                        color = WalkmanColors.Accent,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Playing via: $activeOutputRoute",
                        color = WalkmanColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { opt ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (opt.isActive) WalkmanColors.ActiveRowBg else WalkmanColors.TactileButton
                                )
                                .border(
                                    1.dp,
                                    if (opt.isActive) WalkmanColors.Accent else WalkmanColors.TactileBorder,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    if (opt.isSelectableInPlayer) {
                                        onSelectAudioOutput(opt.deviceId)
                                        showOutputPickerDialog = false
                                    } else {
                                        showOutputPickerDialog = false
                                        DeviceShortcuts.openSystemMediaOutput(context)
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = iconForOutputKind(opt.kind),
                                    contentDescription = null,
                                    tint = if (opt.isActive) WalkmanColors.Accent else WalkmanColors.TextSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = opt.label,
                                        color = if (opt.isActive) WalkmanColors.Accent else WalkmanColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = opt.subtitle,
                                        color = WalkmanColors.TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (opt.isActive) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Active",
                                    tint = WalkmanColors.LedGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSelectAudioOutput(WalkmanPlaybackService.AUDIO_DEVICE_AUTO)
                        showOutputPickerDialog = false
                    }
                ) {
                    Text("Auto Default", color = WalkmanColors.LedCyan, fontSize = 12.sp)
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showOutputPickerDialog = false
                            DeviceShortcuts.openSystemMediaOutput(context)
                        }
                    ) {
                        Text("BT / System", color = WalkmanColors.TextPrimary, fontSize = 12.sp)
                    }
                    TextButton(onClick = { showOutputPickerDialog = false }) {
                        Text("Close", color = WalkmanColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        )
    }

    if (showSleepDialog) {
        ModalBottomSheet(
            onDismissRequest = { showSleepDialog = false },
            containerColor = WalkmanColors.DeckSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Sleep Timer",
                    color = WalkmanColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0, 15, 30, 45, 60).forEach { mins ->
                        Button(
                            onClick = {
                                onSetSleepTimer(mins)
                                showSleepDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = WalkmanColors.TactileButton,
                                contentColor = WalkmanColors.TextPrimary
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text = if (mins == 0) "Off" else "${mins}m", fontSize = 12.sp)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
@androidx.compose.foundation.layout.ExperimentalLayoutApi
private fun EqualizerSheetContent(
    eqState: EqState,
    presets: List<EqPreset>,
    onApplyEq: (Boolean, List<Int>, Int, Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max=620.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Equalizer & Bass Boost",
                    color = WalkmanColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                Text(
                    text = when {
                        eqState.attachedSessionId==0 -> "Saved for your next playback"
                        eqState.equalizerAvailable && eqState.bassBoostAvailable -> "Equalizer and bass boost available"
                        eqState.equalizerAvailable -> "Equalizer available; bass boost unsupported"
                        eqState.bassBoostAvailable -> "Bass boost available; equalizer unsupported"
                        else -> "Sound effects unavailable on this output"
                    },
                    color = if (eqState.attachedSessionId != 0) WalkmanColors.LedGreen else WalkmanColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            Switch(
                checked = eqState.enabled,
                onCheckedChange = { enabled ->
                    onApplyEq(enabled, eqState.bandLevelsMb, eqState.bassBoostStrength, eqState.presetIndex)
                }
            )
        }

        // Preset Pills
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.take(3).forEachIndexed { idx, preset ->
                FilterChip(
                    selected = eqState.presetIndex == idx,
                    onClick = { onApplyEq(true, preset.bandLevelsMb, preset.bassBoostStrength, idx) },
                    label = { Text(preset.name, fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = WalkmanColors.Accent,
                        selectedLabelColor = Color.Black
                    )
                )
            }
        }
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.drop(3).forEachIndexed { offset, preset ->
                val idx = offset + 3
                FilterChip(
                    selected = eqState.presetIndex == idx,
                    onClick = { onApplyEq(true, preset.bandLevelsMb, preset.bassBoostStrength, idx) },
                    label = { Text(preset.name, fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = WalkmanColors.Accent,
                        selectedLabelColor = Color.Black
                    )
                )
            }
        }

        // Band Sliders
        val minMb = eqState.minLevelMb.toFloat()
        val maxMb = eqState.maxLevelMb.toFloat()
        eqState.bandCenterHz.forEachIndexed { idx, hz ->
            val currentVal = eqState.bandLevelsMb.getOrElse(idx) { 0 }.toFloat()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (hz >= 1000) "${hz / 1000}kHz" else "${hz}Hz",
                    color = WalkmanColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.width(52.dp)
                )
                Slider(
                    value = currentVal.coerceIn(minMb, maxMb),
                    onValueChange = { newVal ->
                        val nextBands = eqState.bandLevelsMb.toMutableList()
                        while (nextBands.size <= idx) nextBands.add(0)
                        nextBands[idx] = newVal.toInt()
                        onApplyEq(eqState.enabled, nextBands, eqState.bassBoostStrength, -1)
                    },
                    valueRange = minMb..maxMb,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = WalkmanColors.Accent,
                        activeTrackColor = WalkmanColors.Accent
                    )
                )
                Text(
                    text = "${currentVal.toInt() / 100}dB",
                    color = WalkmanColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.width(42.dp)
                )
            }
        }

        // Bass Boost Slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "BASS",
                color = WalkmanColors.Accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                modifier = Modifier.width(52.dp)
            )
            Slider(
                value = eqState.bassBoostStrength.toFloat(),
                onValueChange = { v ->
                    onApplyEq(eqState.enabled, eqState.bandLevelsMb, v.toInt(), -1)
                },
                valueRange = 0f..1000f,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = WalkmanColors.Accent,
                    activeTrackColor = WalkmanColors.Accent
                )
            )
            Text(
                text = "${eqState.bassBoostStrength / 10}%",
                color = WalkmanColors.TextPrimary,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier.width(42.dp)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun QueueAndTempoSheetContent(
    uiState: PlaybackUiState,
    smartTempoMode: SmartTempoMode,
    onBuildSmartTempo: (SmartTempoMode) -> Unit,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit
) {
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    var draggedIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(470.dp)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Active Queue (${uiState.queue.size})",
                    color = WalkmanColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
                Text(
                    text = if (uiState.isBuildingTempoQueue) {
                        uiState.tempoProgressText
                    } else {
                        "Hold the handle to reorder"
                    },
                    color = if (uiState.isBuildingTempoQueue) WalkmanColors.Accent else WalkmanColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            Button(
                onClick = { onBuildSmartTempo(smartTempoMode) },
                enabled = !uiState.isBuildingTempoQueue && uiState.tracks.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = WalkmanColors.Accent,
                    contentColor = Color.Black
                )
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Smart Tempo", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(uiState.queue.size) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { startOffset ->
                            val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                startOffset.y >= info.offset && startOffset.y <= info.offset + info.size
                            }
                            if (hit != null) {
                                draggedIndex = hit.index
                                dragOffsetY = 0f
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val curIdx = draggedIndex ?: return@detectDragGesturesAfterLongPress
                            dragOffsetY += dragAmount.y

                            val visible = listState.layoutInfo.visibleItemsInfo
                            val curInfo = visible.firstOrNull { it.index == curIdx } ?: return@detectDragGesturesAfterLongPress
                            val curCenterY = curInfo.offset + curInfo.size / 2f + dragOffsetY

                            val nextInfo = visible.firstOrNull { it.index == curIdx + 1 }
                            val prevInfo = visible.firstOrNull { it.index == curIdx - 1 }

                            if (dragOffsetY > 0f && nextInfo != null && curCenterY > nextInfo.offset + nextInfo.size / 2f) {
                                onMoveItem(curIdx, curIdx + 1)
                                draggedIndex = curIdx + 1
                                dragOffsetY -= nextInfo.size
                            } else if (dragOffsetY < 0f && prevInfo != null && curCenterY < prevInfo.offset + prevInfo.size / 2f) {
                                onMoveItem(curIdx, curIdx - 1)
                                draggedIndex = curIdx - 1
                                dragOffsetY += prevInfo.size
                            }
                        },
                        onDragEnd = {
                            draggedIndex = null
                            dragOffsetY = 0f
                        },
                        onDragCancel = {
                            draggedIndex = null
                            dragOffsetY = 0f
                        }
                    )
                }
        ) {
            itemsIndexed(uiState.queue, key={idx,_ -> uiState.queueEntryIds.getOrElse(idx) { "queue_$idx" }}) { idx, item ->
                val isCurrent = idx == uiState.currentIndex
                val isNextUp = uiState.currentIndex >= 0 && idx == uiState.currentIndex + 1
                val isDragging = idx == draggedIndex

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragging) dragOffsetY else 0f
                            scaleX = if (isDragging) 1.03f else 1f
                            scaleY = if (isDragging) 1.03f else 1f
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            when {
                                isDragging -> Color(0xFF1A2233)
                                isCurrent -> WalkmanColors.ActiveRowBg
                                else -> WalkmanColors.TactileButton
                            }
                        )
                        .border(
                            width = if (isDragging || isCurrent) 1.5.dp else 1.dp,
                            color = when {
                                isDragging -> WalkmanColors.AccentWarm
                                isCurrent -> WalkmanColors.Accent
                                isNextUp -> WalkmanColors.LedCyan.copy(alpha = 0.5f)
                                else -> Color.Transparent
                            },
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable { if (draggedIndex == null) onSelectIndex(idx) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = "Hold to drag",
                        tint = if (isDragging) WalkmanColors.Accent else WalkmanColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = item.title,
                                color = if (isCurrent) WalkmanColors.Accent else WalkmanColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isNextUp) {
                                Text(
                                    text = "NEXT",
                                    color = WalkmanColors.LedCyan,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp
                                )
                            }
                        }
                        Text(
                            text = item.artist,
                            color = WalkmanColors.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                    if (item.tempoTier != null && item.estimatedBpm != null) {
                        Text(
                            text = "${item.tempoTier.label} • ${item.estimatedBpm}",
                            color = WalkmanColors.LedCyan,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                    IconButton(onClick = { onRemoveIndex(idx) }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Remove from queue",
                            tint = WalkmanColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactModeChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(WalkmanColors.TactileButton)
            .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = label, tint = WalkmanColors.Accent, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(5.dp))
        Text(label, color = WalkmanColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun TactileSquareButton(
    icon: ImageVector,
    contentDescription: String,
    sizeDp: Int,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(WalkmanColors.TactileButton)
            .border(1.5.dp, WalkmanColors.TactileBorder, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = WalkmanColors.TextPrimary,
            modifier = Modifier.size(32.dp)
        )
    }
}

@Composable
private fun DeckUtilityButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) WalkmanColors.ActiveRowBg else WalkmanColors.TactileButton)
            .border(
                1.dp,
                if (active) WalkmanColors.Accent else WalkmanColors.TactileBorder,
                RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) WalkmanColors.Accent else WalkmanColors.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = if (active) WalkmanColors.Accent else WalkmanColors.TextSecondary,
            fontSize = 10.sp,
            maxLines = 1
        )
    }
}

fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

@Composable
private fun TrackFileDetailsSheet(
    track: AudioTrack,
    activeOutputRoute: String,
    activeAudioFormatLabel: String,
    onEditTagsAndCover: () -> Unit
) {
    val context = LocalContext.current
    var extraMeta by remember(track.uriString) { mutableStateOf<Map<String, String>>(emptyMap()) }

    LaunchedEffect(track.uriString) {
        extraMeta = withContext(Dispatchers.IO) {
            val map = linkedMapOf<String, String>()
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, track.uri)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() }?.let {
                    map["Album Artist"] = it
                }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.takeIf { it.isNotBlank() }?.let {
                    map["Genre"] = it
                }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.takeIf { it.isNotBlank() }?.let {
                    map["Year"] = it
                }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.takeIf { it.isNotBlank() }?.let {
                    map["Track #"] = it
                }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.let { bps ->
                    if (bps > 0) map["Bitrate"] = "${bps / 1000} kbps"
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()?.let { sr ->
                        if (sr > 0) map["Sample Rate"] = "$sr Hz"
                    }
                    mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.let { bits ->
                        if (bits > 0) map["Bit Depth"] = "$bits-bit"
                    }
                }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.takeIf { it.isNotBlank() }?.let {
                    map["MIME Type"] = it
                }
            } catch (_: Exception) {
                // Ignore retriever failures on SAF/unusual streams
            } finally {
                runCatching { mmr.release() }
            }
            map
        }
    }

    val sizeText = when {
        track.sizeBytes >= 1024L * 1024L -> "%.2f MB (%d bytes)".format(track.sizeBytes / (1024.0 * 1024.0), track.sizeBytes)
        track.sizeBytes > 0L -> "${track.sizeBytes / 1024L} KB"
        else -> "Unknown"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "TRACK FILE DETAILS",
            color = WalkmanColors.Accent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp
        )
        Text(
            text = track.title,
            color = WalkmanColors.TextPrimary,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 18.sp
        )

        DetailRow("Artist", track.artist)
        DetailRow("Album", track.album)
        DetailRow("Format", listOf(track.formatLabel, activeAudioFormatLabel).filter { it.isNotBlank() }.joinToString(" • "))
        DetailRow("Duration", formatTime(track.durationMs))
        DetailRow("File Size", sizeText)
        DetailRow("Storage Volume", track.storageVolume)
        DetailRow("Folder", track.folderName)
        DetailRow("Audio Output", activeOutputRoute)
        if (track.tempoTier != null && track.estimatedBpm != null) {
            DetailRow("Smart Tempo", "${track.tempoTier.label} (~${track.estimatedBpm} BPM)")
        }
        extraMeta.forEach { (k, v) ->
            DetailRow(k, v)
        }
        DetailRow("Path / URI", track.filePath.ifBlank { track.uriString })
        Spacer(modifier = Modifier.height(6.dp))
        Button(
            onClick = onEditTagsAndCover,
            colors = ButtonDefaults.buttonColors(
                containerColor = WalkmanColors.Accent,
                contentColor = Color.Black
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Edit Title / Artist / Cover Art", fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.height(18.dp))
    }
}

fun formatSpeedBadge(speed: Float): String {
    return when {
        kotlin.math.abs(speed - 1.0f) < 0.04f -> "1x"
        kotlin.math.abs(speed - 1.5f) < 0.04f -> "1.5x"
        kotlin.math.abs(speed - 0.75f) < 0.04f -> "0.75x"
        kotlin.math.abs(speed - 1.25f) < 0.04f -> "1.25x"
        kotlin.math.abs(speed - 1.75f) < 0.04f -> "1.75x"
        else -> "${speed}x"
    }
}

private fun iconForOutputKind(kind: AudioOutputKind?): ImageVector = when (kind) {
    AudioOutputKind.BLUETOOTH -> Icons.Rounded.Bluetooth
    AudioOutputKind.WIRED -> Icons.Rounded.Headphones
    AudioOutputKind.USB_DAC -> Icons.Rounded.Usb
    AudioOutputKind.SPEAKER, null -> Icons.Rounded.Smartphone
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(WalkmanColors.TactileButton)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = WalkmanColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            modifier = Modifier.width(110.dp)
        )
        Text(
            text = value,
            color = WalkmanColors.TextPrimary,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f)
        )
    }
}
