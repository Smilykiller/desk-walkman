package com.walkman.offline

import android.Manifest
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import com.walkman.offline.ui.components.MiniPlayer
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import net.oxog.phonebox.deskpanel.BuildConfig
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.walkman.offline.audio.DeckVisualMode
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.ui.components.TagAndCoverFixerDialog
import com.walkman.offline.ui.screens.CommuteModeOverlay
import com.walkman.offline.ui.screens.DeckScreen
import com.walkman.offline.ui.screens.DownloaderScreen
import com.walkman.offline.ui.screens.LibraryScreen
import com.walkman.offline.ui.screens.PocketLockOverlay
import com.walkman.offline.ui.screens.SettingsScreen
import com.walkman.offline.ui.theme.WalkmanColors
import com.walkman.offline.ui.theme.WalkmanTheme

class WalkmanActivity : ComponentActivity(), SensorEventListener {

    private fun returnToPhoneBox() {
        val intent = Intent(this, net.oxog.phonebox.deskpanel.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_page", "walkman")
        }
        startActivity(intent)
        finish()
    }

    private val viewModel: WalkmanViewModel by viewModels()

    private var sensorManager: SensorManager? = null
    private var proximitySensor: Sensor? = null
    private val proximityHandler = Handler(Looper.getMainLooper())
    private var pendingPocketLockRunnable: Runnable? = null
    private var armedAfterUncover: Boolean = true
    private var lastManualUnlockMs: Long = 0L
    private val selectedTabState = mutableIntStateOf(0)
    private val backupStatusState = mutableStateOf<String?>(null)
    private var lastAllFilesAccess: Boolean = false
    private var pendingEditorUri: String? = null
    private val editingTagTrackState = mutableStateOf<AudioTrack?>(null)
    private val pickedCoverUriState = mutableStateOf<Uri?>(null)

    private val pickCoverImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            pickedCoverUriState.value = uri
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                runCatching { withContext(Dispatchers.IO) {
                    val json=viewModel.preferences.exportBackupJson()
                    require(json.toByteArray().size<=16*1024*1024) { "Backup exceeds 16 MB; remove oversized custom covers first" }
                    (contentResolver.openOutputStream(uri) ?: error("Unable to open destination")).use { it.write(json.toByteArray(Charsets.UTF_8)) }
                } }.onSuccess { backupStatusState.value="Backup exported, including tags and covers" }
                    .onFailure { backupStatusState.value="Export failed: ${it.message}" }
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                runCatching { withContext(Dispatchers.IO) {
                    val bytes=java.io.ByteArrayOutputStream()
                    (contentResolver.openInputStream(uri) ?: error("Unable to read backup")).use { input ->
                        val buffer=ByteArray(16*1024)
                        while(true) { val n=input.read(buffer);if(n<0)break
                            require(bytes.size()+n<=16*1024*1024) { "Backup is larger than 16 MB" };bytes.write(buffer,0,n) }
                    }
                    viewModel.preferences.importBackupJson(bytes.toString("UTF-8"))
                } }.onSuccess { result ->
                    backupStatusState.value="Restored ${result.playlistCount} playlists and ${result.favoriteCount} favorites"
                    viewModel.refreshLibrary(true)
                }.onFailure { backupStatusState.value="Restore failed: ${it.message}" }
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        viewModel.refreshLibrary(force = true)
    }

    private val deleteRequestLauncher: androidx.activity.result.ActivityResultLauncher<IntentSenderRequest> = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onMediaStoreDeleteConfirmed(result.resultCode == RESULT_OK) { sender ->
            deleteRequestLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }

    private val safFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.preferences.update { it.copy(safMusicTreeUri = uri.toString()) }
            viewModel.refreshLibrary(force = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedTabState.intValue=savedInstanceState?.getInt("selectedTab",0) ?: 0
        pendingEditorUri=savedInstanceState?.getString("editorUri")
        pickedCoverUriState.value=savedInstanceState?.getString("pickedCover")?.let(Uri::parse)
        lastAllFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        proximitySensor = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

        // Pressing Back from any non-Deck screen returns to Deck; pressing Back on Deck exits in mobile mode.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val prefs = viewModel.preferences
                when {
                    prefs.settings.value.commuteModeEnabled -> {
                        prefs.update { it.copy(commuteModeEnabled = false) }
                    }
                    prefs.settings.value.pocketLockEnabled -> {
                        // Pocket-Lock stays locked until explicit hold-to-unlock
                    }
                    selectedTabState.intValue != 0 -> {
                        selectedTabState.intValue = 0
                    }
                    !BuildConfig.IS_HOME_LAUNCHER -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })

        requestRequiredPermissions()

        setContent {
            WalkmanTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val settings by viewModel.preferences.settings.collectAsStateWithLifecycle()
                val playlists by viewModel.preferences.playlists.collectAsStateWithLifecycle()
                val playCounts by viewModel.preferences.playCounts.collectAsStateWithLifecycle()
                val favoriteUris by viewModel.preferences.favoriteUris.collectAsStateWithLifecycle()
                val recentTrackUris by viewModel.preferences.recentTrackUris.collectAsStateWithLifecycle()
                val backupStatus by backupStatusState
                val eqState by viewModel.equalizerController.eqState.collectAsStateWithLifecycle()
                val downloadTasks by viewModel.trackDownloader.tasks.collectAsStateWithLifecycle()
                val downloadBatchCompletePrompt by viewModel.trackDownloader.downloadBatchCompletePrompt.collectAsStateWithLifecycle()
                val sleepRemaining by viewModel.sleepTimerRemainingSec.collectAsStateWithLifecycle()
                val activeOutputRoute by viewModel.activeOutputRoute.collectAsStateWithLifecycle()
                val availableAudioOutputs by viewModel.availableAudioOutputs.collectAsStateWithLifecycle()
                val activeAudioFormatLabel by viewModel.activeAudioFormatLabel.collectAsStateWithLifecycle()

                var selectedTab by selectedTabState
                val screenState=rememberSaveableStateHolder()
                val snackbar=remember { SnackbarHostState() }
                LaunchedEffect(uiState.message) { uiState.message?.let { snackbar.showSnackbar(it);viewModel.clearMessage() } }
                LaunchedEffect(uiState.tracks) { pendingEditorUri?.let { uri ->
                    uiState.tracks.firstOrNull { it.uriString==uri }?.let { editingTagTrackState.value=it;pendingEditorUri=null }
                } }

                LaunchedEffect(Unit) {
                    viewModel.refreshLibrary(force = false)
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    Scaffold(
                        containerColor = WalkmanColors.ChassisBlack,
                        snackbarHost={SnackbarHost(snackbar)},
                        bottomBar = {
                            Column {
                            if(selectedTab!=0) MiniPlayer(uiState,{selectedTab=0},{viewModel.playPause()},{viewModel.skipNext()})
                            NavigationBar(containerColor = WalkmanColors.DeckSurface) {
                                val navItems = listOf(
                                    Triple("Deck", Icons.Rounded.Album, 0),
                                    Triple("Library", Icons.Rounded.LibraryMusic, 1),
                                    Triple("Downloads", Icons.Rounded.Download, 2),
                                    Triple("Settings", Icons.Rounded.Settings, 3),
                                    Triple("PhoneBox", Icons.Rounded.Dashboard, -1)
                                )
                                navItems.forEach { (label, icon, idx) ->
                                    NavigationBarItem(
                                        selected = selectedTab == idx,
                                        onClick = { if (idx == -1) returnToPhoneBox() else selectedTab = idx },
                                        icon = { Icon(icon, contentDescription = label) },
                                        label = { Text(label, fontSize = 11.sp,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = WalkmanColors.Accent,
                                            selectedTextColor = WalkmanColors.Accent,
                                            indicatorColor = WalkmanColors.TactileButton,
                                            unselectedIconColor = WalkmanColors.TextSecondary,
                                            unselectedTextColor = WalkmanColors.TextSecondary
                                        )
                                    )
                                }
                            }
                            }
                        }
                    ) { innerPadding ->
                        Box(modifier = Modifier.padding(innerPadding)) {
                            screenState.SaveableStateProvider(selectedTab) {
                            when (selectedTab) {
                                0 -> DeckScreen(
                                    uiState = uiState,
                                    settings = settings,
                                    eqState = eqState,
                                    eqPresets = viewModel.equalizerController.presets,
                                    sleepRemainingSec = sleepRemaining,
                                    activeOutputRoute = activeOutputRoute,
                                    availableOutputs = availableAudioOutputs,
                                    activeAudioFormatLabel = activeAudioFormatLabel,
                                    favoriteUris = favoriteUris,
                                    onToggleFavorite = { uri -> viewModel.preferences.toggleFavorite(uri) },
                                    onSelectAudioOutput = { deviceId -> viewModel.selectAudioOutput(deviceId) },
                                    onCycleVisualMode = {
                                        val nextMode = when (settings.deckVisualMode) {
                                            DeckVisualMode.ARTWORK -> DeckVisualMode.SPECTRUM
                                            DeckVisualMode.SPECTRUM -> DeckVisualMode.VU_METER
                                            DeckVisualMode.VU_METER -> DeckVisualMode.ARTWORK
                                        }
                                        viewModel.preferences.update { it.copy(deckVisualMode = nextMode,highResolutionOutput=false) }
                                    },
                                    onOpenTagEditor = { track ->
                                        pickedCoverUriState.value = null
                                        editingTagTrackState.value = track
                                    },
                                    onPlayPause = { viewModel.playPause() },
                                    onNext = { viewModel.skipNext() },
                                    onPrevious = { viewModel.skipPrevious() },
                                    onSeek = { viewModel.seekTo(it) },
                                    onSpeedChange = { viewModel.setPlaybackSpeed(it) },
                                    onToggleShuffle = { viewModel.toggleShuffle() },
                                    onCycleRepeat = { viewModel.cycleRepeatMode() },
                                    onSetSleepTimer = { viewModel.setSleepTimerMinutes(it) },
                                    onEnablePocketLock = {
                                        viewModel.preferences.update { it.copy(pocketLockEnabled = true) }
                                    },
                                    onEnableCommuteMode = {
                                        viewModel.preferences.update { it.copy(commuteModeEnabled = true) }
                                    },
                                    onApplyEq = { enabled, bands, bass, preset ->
                                        viewModel.applyEqualizer(enabled, bands, bass, preset)
                                    },
                                    onBuildSmartTempoQueue = { mode ->
                                        viewModel.buildAndPlaySmartTempoQueue(uiState.tracks, mode)
                                    },
                                    onSelectQueueIndex = { idx ->
                                        viewModel.selectQueueIndex(idx)
                                    },
                                    onRemoveFromQueue = { idx ->
                                        viewModel.removeFromQueue(idx)
                                    },
                                    onMoveQueueItem = { from, to ->
                                        viewModel.moveQueueItem(from, to)
                                    }
                                )

                                1 -> LibraryScreen(
                                    uiState = uiState,
                                    playlists = playlists,
                                    smartTempoMode = settings.smartTempoMode,
                                    sortBy = settings.librarySortBy,
                                    sortAscending = settings.librarySortAscending,
                                    playCounts = playCounts,
                                    favoriteUris = favoriteUris,
                                    recentTrackUris = recentTrackUris,
                                    onToggleFavorite = { uri -> viewModel.preferences.toggleFavorite(uri) },
                                    onFavoriteBatch = { viewModel.preferences.toggleFavorites(it) },
                                    onPlaylistBatch = { id,uris -> viewModel.preferences.addTracksToPlaylist(id,uris) },
                                    onSortChange = { sortBy, asc ->
                                        viewModel.preferences.update {
                                            it.copy(librarySortBy = sortBy, librarySortAscending = asc)
                                        }
                                    },
                                    onSearchChange = { viewModel.updateSearchQuery(it) },
                                    onRescanStorage = { viewModel.refreshLibrary(force = true) },
                                    onPickSdFolder = { safFolderLauncher.launch(null) },
                                    onPlayTracks = { list, idx ->
                                        viewModel.playQueue(list, idx)
                                        selectedTab = 0
                                    },
                                    onPlayNext = { track ->
                                        viewModel.playNextTrack(track)
                                    },
                                    onPlayNextBatch = { batch ->
                                        viewModel.playNextTracks(batch)
                                    },
                                    onCancelSmartTempo = viewModel::cancelTempoAnalysis,
                                    onBuildSmartTempo = { list, mode ->
                                        viewModel.buildAndPlaySmartTempoQueue(list, mode)
                                        selectedTab = 0
                                    },
                                    onCreatePlaylist = { viewModel.preferences.createPlaylist(it) },
                                    onDeletePlaylist = { viewModel.preferences.deletePlaylist(it) },
                                    onAddTrackToPlaylist = { plId, uri ->
                                        viewModel.preferences.addTrackToPlaylist(plId, uri)
                                    },
                                    onRemoveTrackFromPlaylist = { plId, uri ->
                                        viewModel.preferences.removeTrackFromPlaylist(plId, uri)
                                    },
                                    onEditTagsAndCover = { track ->
                                        pickedCoverUriState.value = null
                                        editingTagTrackState.value = track
                                    },
                                    onDeleteFromDisk = { track ->
                                        viewModel.deleteTrackFromDisk(track) { intentSender ->
                                            deleteRequestLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                                        }
                                    },
                                    onDeleteTracksFromDisk = { batch ->
                                        viewModel.deleteTracksFromDisk(batch) { intentSender ->
                                            deleteRequestLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                                        }
                                    }
                                )

                                2 -> DownloaderScreen(
                                    settings = settings,
                                    tasks = downloadTasks,
                                    onEngineSelect = { engine ->
                                        viewModel.preferences.update { it.copy(downloadEngine = engine) }
                                    },
                                    onToggleSaveToSd = { enabled ->
                                        viewModel.preferences.update { it.copy(saveDownloadsToSdCard = enabled) }
                                    },
                                    onPickSdFolder = { safFolderLauncher.launch(null) },
                                    onRetry = { viewModel.trackDownloader.retry(it) },
                                    onCancel = { viewModel.trackDownloader.cancel(it) },
                                    onEnqueueDownload = { rawUrls, customName ->
                                        viewModel.trackDownloader.enqueueUrls(rawUrls, customName)
                                    }
                                )

                                3 -> SettingsScreen(
                                    settings = settings,
                                    onHighResolution = { enabled -> viewModel.preferences.update { it.copy(highResolutionOutput=enabled,playbackSpeed=1f,deckVisualMode=DeckVisualMode.ARTWORK) } },
                                    volumes = uiState.storageVolumes,
                                    playlistCount = playlists.size,
                                    favoriteCount = favoriteUris.size,
                                    playCountEntries = playCounts.size,
                                    backupStatusMessage = backupStatus,
                                    onToggleAutoPocketProximity = { enabled ->
                                        viewModel.preferences.update { it.copy(autoPocketOnProximity = enabled) }
                                    },
                                    onToggleCustomLockscreen = { enabled ->
                                        viewModel.preferences.update { it.copy(customLockscreenEnabled = enabled) }
                                    },
                                    onToggleVolumeDoubleTap = { enabled ->
                                        viewModel.preferences.update { it.copy(volumeDoubleTapSkipEnabled = enabled) }
                                    },
                                    onSelectVolumeLongPressMs = { ms ->
                                        viewModel.preferences.update { it.copy(volumeLongPressMs = ms) }
                                    },
                                    onToggleBluetoothAutoPlay = { enabled ->
                                        viewModel.preferences.update { it.copy(autoPlayOnBluetooth = enabled) }
                                    },
                                    onSelectAssistAction = { action ->
                                        viewModel.preferences.update { it.copy(assistButtonAction = action) }
                                    },
                                    onSelectTempoMode = { mode ->
                                        viewModel.preferences.update { it.copy(smartTempoMode = mode) }
                                    },
                                    onExportBackup = {
                                        exportBackupLauncher.launch("walkman_backup.json")
                                    },
                                    onImportBackup = {
                                        importBackupLauncher.launch(arrayOf("application/json", "*/*"))
                                    }
                                )
                            }
                            }
                        }
                    }

                    if (settings.commuteModeEnabled) {
                        CommuteModeOverlay(
                            uiState = uiState,
                            onPlayPause = { viewModel.playPause() },
                            onNext = { viewModel.skipNext() },
                            onPrevious = { viewModel.skipPrevious() },
                            onToggleShuffle = { viewModel.toggleShuffle() },
                            onExit = {
                                viewModel.preferences.update { it.copy(commuteModeEnabled = false) }
                            }
                        )
                    }

                    if (settings.pocketLockEnabled) {
                        PocketLockOverlay(
                            uiState = uiState,
                            onUnlock = {
                                armedAfterUncover = false
                                lastManualUnlockMs = SystemClock.uptimeMillis()
                                cancelPendingPocketLock()
                                viewModel.preferences.update { it.copy(pocketLockEnabled = false) }
                            }
                        )
                    }

                    editingTagTrackState.value?.let { targetTrack ->
                        TagAndCoverFixerDialog(
                            track = targetTrack,
                            pickedCoverUri = pickedCoverUriState.value,
                            onPickCoverImage = {
                                pickCoverImageLauncher.launch(arrayOf("image/*"))
                            },
                            onSave = { newTitle, newArtist, newAlbum ->
                                viewModel.saveTrackTagAndCover(
                                    track = targetTrack,
                                    newTitle = newTitle,
                                    newArtist = newArtist,
                                    newAlbum = newAlbum,
                                    pickedCoverUri = pickedCoverUriState.value,
                                    onResult = { success -> if(success) {
                                        editingTagTrackState.value=null;pickedCoverUriState.value=null
                                        Toast.makeText(this@WalkmanActivity,"Track details saved",Toast.LENGTH_SHORT).show()
                                    } }
                                )

                            },
                            onDismiss = {
                                editingTagTrackState.value = null
                                pickedCoverUriState.value = null
                            }
                        )
                    }

                    if (downloadBatchCompletePrompt) {
                        AlertDialog(
                            onDismissRequest = { viewModel.trackDownloader.dismissOfflinePrompt() },
                            containerColor = WalkmanColors.DeckSurface,
                            title = {
                                Text(
                                    text = "DOWNLOADS COMPLETE • OFFLINE MODE",
                                    color = WalkmanColors.LedCyan,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            },
                            text = {
                                Text(
                                    text = "All queued tracks are saved offline. Turn off Wi-Fi or radios now for maximum battery life during listening.",
                                    color = WalkmanColors.TextSecondary,
                                    fontSize = 13.sp
                                )
                            },
                            confirmButton = {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = {
                                        viewModel.trackDownloader.dismissOfflinePrompt()
                                        runCatching {
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                                @Suppress("DEPRECATION")
                                                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                                                @Suppress("DEPRECATION")
                                                if (wm != null && wm.setWifiEnabled(false)) {
                                                    Toast.makeText(this@WalkmanActivity, "Wi-Fi turned off for battery saver", Toast.LENGTH_SHORT).show()
                                                    return@TextButton
                                                }
                                            }
                                            val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                                Intent(Settings.Panel.ACTION_WIFI)
                                            } else {
                                                Intent(Settings.ACTION_WIFI_SETTINGS)
                                            }
                                            startActivity(panelIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        }
                                    }) {
                                        Text("Wi-Fi Off", color = WalkmanColors.Accent, fontWeight = FontWeight.Bold)
                                    }
                                    TextButton(onClick = {
                                        viewModel.trackDownloader.dismissOfflinePrompt()
                                        runCatching {
                                            startActivity(
                                                Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }) {
                                        Text("Radios", color = WalkmanColors.LedCyan)
                                    }
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { viewModel.trackDownloader.dismissOfflinePrompt() }) {
                                    Text("Keep On", color = WalkmanColors.TextSecondary)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selectedTab",selectedTabState.intValue)
        outState.putString("editorUri",editingTagTrackState.value?.uriString ?: pendingEditorUri)
        outState.putString("pickedCover",pickedCoverUriState.value?.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        viewModel.setUiConsumerActive(true)
        viewModel.refreshLibrary(true)
        if(viewModel.trackDownloader.hasPending()) viewModel.trackDownloader.startService()
        val nowAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        if (nowAllFiles != lastAllFilesAccess) {
            lastAllFilesAccess = nowAllFiles
            viewModel.refreshLibrary(force = true)
        }
        proximitySensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    override fun onPause() {
        viewModel.setUiConsumerActive(false)
        viewModel.resetHardwareKeys()
        cancelPendingPocketLock()
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_PROXIMITY) return
        val maxRange = event.sensor.maximumRange.coerceAtLeast(1f)
        val distance = event.values.firstOrNull() ?: return
        val isCovered = distance < minOf(maxRange, 2.0f)

        val settings = viewModel.preferences.settings.value
        if (!isCovered) {
            cancelPendingPocketLock()
            if (SystemClock.uptimeMillis() - lastManualUnlockMs >= 2_000L) {
                armedAfterUncover = true
            }
            return
        }

        // Sensor is completely covered
        if (!settings.autoPocketOnProximity || settings.pocketLockEnabled || !armedAfterUncover) {
            return
        }
        if (SystemClock.uptimeMillis() - lastManualUnlockMs < 2_500L) {
            return
        }
        if (pendingPocketLockRunnable == null) {
            val runnable = Runnable {
                pendingPocketLockRunnable = null
                val latest = viewModel.preferences.settings.value
                if (latest.autoPocketOnProximity && !latest.pocketLockEnabled && armedAfterUncover) {
                    viewModel.preferences.update { it.copy(pocketLockEnabled = true) }
                }
            }
            pendingPocketLockRunnable = runnable
            proximityHandler.postDelayed(runnable, 1_400L)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun cancelPendingPocketLock() {
        pendingPocketLockRunnable?.let { proximityHandler.removeCallbacks(it) }
        pendingPocketLockRunnable = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (viewModel.onHardwareKeyEvent(event)) {
            return true
        }
        return super.onKeyDown(keyCode,event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if(viewModel.onHardwareKeyEvent(event)) return true
        return super.onKeyUp(keyCode,event)
    }

    private fun requestRequiredPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.READ_MEDIA_AUDIO
            needed += Manifest.permission.POST_NOTIFICATIONS
        } else {
            needed += Manifest.permission.READ_EXTERNAL_STORAGE
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                needed += Manifest.permission.WRITE_EXTERNAL_STORAGE
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
