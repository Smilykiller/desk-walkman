package com.walkman.offline.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.walkman.offline.PlaybackUiState
import com.walkman.offline.WalkmanViewModel
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.LibrarySortBy
import com.walkman.offline.data.SmartTempoMode
import com.walkman.offline.data.UserPlaylist
import com.walkman.offline.ui.theme.WalkmanColors

@Composable
fun LibraryScreen(
    uiState: PlaybackUiState,
    playlists: List<UserPlaylist>,
    smartTempoMode: SmartTempoMode,
    sortBy: LibrarySortBy,
    sortAscending: Boolean,
    playCounts: Map<String, Int>,
    favoriteUris: Set<String>,
    recentTrackUris: List<String>,
    onToggleFavorite: (String) -> Unit,
    onFavoriteBatch: (Set<String>) -> Unit,
    onPlaylistBatch: (String, List<String>) -> Unit,
    onSortChange: (LibrarySortBy, Boolean) -> Unit,
    onSearchChange: (String) -> Unit,
    onRescanStorage: () -> Unit,
    onPickSdFolder: () -> Unit,
    onPlayTracks: (List<AudioTrack>, Int) -> Unit,
    onPlayNext: (AudioTrack) -> Unit,
    onPlayNextBatch: (List<AudioTrack>) -> Unit,
    onBuildSmartTempo: (List<AudioTrack>, SmartTempoMode) -> Unit,
    onCancelSmartTempo: () -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    onAddTrackToPlaylist: (String, String) -> Unit,
    onRemoveTrackFromPlaylist: (String, String) -> Unit,
    onEditTagsAndCover: (AudioTrack) -> Unit,
    onDeleteFromDisk: (AudioTrack) -> Unit,
    onDeleteTracksFromDisk: (List<AudioTrack>) -> Unit
) {
    var selectedSubTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedArtist by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCreatePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var showSortMenu by rememberSaveable { mutableStateOf(false) }
    var trackPendingDiskDelete by remember { mutableStateOf<AudioTrack?>(null) }
    var selectedUris by rememberSaveable { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchPlaylistDialog by remember { mutableStateOf(false) }
    var tracksPendingBatchDelete by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }

    BackHandler(selectedUris.isNotEmpty() || selectedFolderPath!=null || selectedArtist!=null || selectedAlbum!=null || selectedPlaylistId!=null) {
        when { selectedUris.isNotEmpty()->selectedUris=emptySet()
            selectedFolderPath!=null->selectedFolderPath=null
            selectedArtist!=null->selectedArtist=null
            selectedAlbum!=null->selectedAlbum=null
            selectedPlaylistId!=null->selectedPlaylistId=null }
    }

    val query = uiState.searchQuery.trim().lowercase()
    val filteredTracks = remember(uiState.tracks, query, sortBy, sortAscending, playCounts) {
        val searched = if (query.isBlank()) uiState.tracks
        else uiState.tracks.filter {
            it.title.lowercase().contains(query) ||
                it.artist.lowercase().contains(query) ||
                it.album.lowercase().contains(query) ||
                it.folderName.lowercase().contains(query)
        }
        WalkmanViewModel.sortTracks(searched, sortBy, sortAscending, playCounts)
    }
    val trackByUri = remember(uiState.tracks) { uiState.tracks.associateBy { it.uriString } }
    val selectedTracks = remember(selectedUris, trackByUri) {
        selectedUris.mapNotNull { trackByUri[it] }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(WalkmanColors.ChassisBlack)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Storage & Action Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Your library",
                    color = WalkmanColors.Accent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp
                )
                val sdInfo = uiState.storageVolumes.firstOrNull { it.isRemovable }
                Text(
                    text = if (sdInfo != null) {
                        "${uiState.tracks.size} tracks • SD Free: ${sdInfo.freeBytes / (1024 * 1024 * 1024)} GB"
                    } else {
                        "${uiState.tracks.size} tracks • ${uiState.storageVolumes.size} volume(s)"
                    },
                    color = WalkmanColors.TextSecondary,
                    fontSize = 12.sp
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(WalkmanColors.TactileButton)
                            .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(10.dp))
                            .clickable { showSortMenu = true }
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                            contentDescription = "Sort",
                            tint = WalkmanColors.Accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = sortBy.label,
                            color = WalkmanColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = if (sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                            contentDescription = null,
                            tint = WalkmanColors.Accent,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        LibrarySortBy.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (option == sortBy) "✓ ${option.label}" else option.label,
                                        color = if (option == sortBy) WalkmanColors.Accent else WalkmanColors.TextPrimary
                                    )
                                },
                                onClick = {
                                    val defaultAsc = when (option) {
                                        LibrarySortBy.TITLE_AZ -> true
                                        LibrarySortBy.MOST_PLAYED, LibrarySortBy.NEWLY_ADDED -> false
                                    }
                                    onSortChange(option, if (option == sortBy) sortAscending else defaultAsc)
                                    showSortMenu = false
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (sortAscending) "✓ Ascending (↑)" else "Ascending (↑)",
                                    color = if (sortAscending) WalkmanColors.LedCyan else WalkmanColors.TextPrimary
                                )
                            },
                            onClick = {
                                onSortChange(sortBy, true)
                                showSortMenu = false
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (!sortAscending) "✓ Descending (↓)" else "Descending (↓)",
                                    color = if (!sortAscending) WalkmanColors.LedCyan else WalkmanColors.TextPrimary
                                )
                            },
                            onClick = {
                                onSortChange(sortBy, false)
                                showSortMenu = false
                            }
                        )
                    }
                }
                IconButton(onClick = onPickSdFolder) {
                    Icon(Icons.Rounded.SdStorage, contentDescription = "Pick SD Folder", tint = WalkmanColors.TextPrimary)
                }
                IconButton(onClick = onRescanStorage) {
                    if (uiState.isScanning) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = WalkmanColors.Accent)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Rescan", tint = WalkmanColors.Accent)
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF071320))
                    .border(1.dp, WalkmanColors.LedCyan.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .clickable {
                        runCatching {
                            ctx.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                                    .setData(Uri.parse("package:${ctx.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Missing a folder? Choose it with the folder button, or allow broader storage access.",
                    color = WalkmanColors.TextPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "GRANT",
                    color = WalkmanColors.LedCyan,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }

        if(!uiState.hasAudioPermission) {
            Text("Audio permission is off. App downloads and your chosen folders remain available; allow Music access in Android app settings to see other songs.",color=WalkmanColors.AccentWarm,fontSize=12.sp)
        }
        // Fast Search Bar
        OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchChange,
            placeholder = { Text("Search tracks, artists, albums, folders...", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = WalkmanColors.Accent,
                unfocusedBorderColor = WalkmanColors.TactileBorder,
                focusedContainerColor = WalkmanColors.DeckSurface,
                unfocusedContainerColor = WalkmanColors.DeckSurface,
                focusedTextColor = WalkmanColors.TextPrimary,
                unfocusedTextColor = WalkmanColors.TextPrimary
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )

        // Smart Tempo Queue Banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(WalkmanColors.ActiveRowBg)
                .border(1.dp, WalkmanColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                .clickable(enabled = !uiState.isBuildingTempoQueue && filteredTracks.isNotEmpty()) {
                    onBuildSmartTempo(filteredTracks, smartTempoMode)
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (uiState.isBuildingTempoQueue) uiState.tempoProgressText else "Smart Tempo Queue (${smartTempoMode.label})",
                    color = WalkmanColors.Accent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = "Analyzes local audio energy & arranges Calm -> Energetic",
                    color = WalkmanColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            if(uiState.isBuildingTempoQueue) TextButton(onClick=onCancelSmartTempo) { Text("Cancel") }
            else Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = WalkmanColors.Accent)
        }

        // Category Tabs
        val tabs = listOf("Tracks", "Favorites", "Recent", "Folders", "Artists", "Albums", "Playlists")
        ScrollableTabRow(
            selectedTabIndex = selectedSubTab,
            containerColor = WalkmanColors.ChassisBlack,
            contentColor = WalkmanColors.Accent,
            edgePadding = 0.dp
        ) {
            tabs.forEachIndexed { idx, label ->
                Tab(
                    selected = selectedSubTab == idx,
                    onClick = {
                        selectedSubTab = idx
                        selectedFolderPath = null
                        selectedArtist = null
                        selectedAlbum = null
                        selectedPlaylistId = null
                    },
                    text = {
                        val badgeLabel = when (idx) {
                            1 -> if (favoriteUris.isNotEmpty()) "$label (${uiState.tracks.count { it.uriString in favoriteUris }})" else label
                            else -> label
                        }
                        Text(
                            badgeLabel,
                            fontSize = 13.sp,
                            color = if (selectedSubTab == idx) WalkmanColors.Accent else WalkmanColors.TextSecondary
                        )
                    }
                )
            }
        }

        val favoriteTracks = remember(filteredTracks, favoriteUris) {
            filteredTracks.filter { it.uriString in favoriteUris }
        }
        val recentTracks = remember(uiState.tracks, recentTrackUris, query) {
            val byUri = uiState.tracks.associateBy { it.uriString }
            recentTrackUris.mapNotNull { byUri[it] }.let { list ->
                if (query.isBlank()) list
                else list.filter {
                    it.title.lowercase().contains(query) ||
                        it.artist.lowercase().contains(query) ||
                        it.album.lowercase().contains(query) ||
                        it.folderName.lowercase().contains(query)
                }
            }
        }

        val onToggleSelectTrack: (String) -> Unit = { uri ->
            selectedUris = if (uri in selectedUris) selectedUris - uri else selectedUris + uri
        }

        if (selectedUris.isNotEmpty()) {
            BatchSelectionActionBar(
                selectedCount = selectedTracks.size,
                onPlayNext = {
                    onPlayNextBatch(selectedTracks)
                    selectedUris = emptySet()
                },
                onFavorite = {
                    onFavoriteBatch(selectedUris)
                    selectedUris = emptySet()
                },
                onAddToPlaylist = { showBatchPlaylistDialog = true },
                onDelete = { tracksPendingBatchDelete = selectedTracks },
                onClear = { selectedUris = emptySet() }
            )
        }

        when (selectedSubTab) {
            0 -> TrackListView(
                tracks = filteredTracks,
                currentTrackUri = uiState.currentTrack?.uri?.toString(),
                favoriteUris = favoriteUris,
                selectedUris = selectedUris,
                playlists = playlists,
                onPlayAt = { idx -> onPlayTracks(filteredTracks, idx) },
                onToggleSelect = onToggleSelectTrack,
                onPlayNext = onPlayNext,
                onToggleFavorite = onToggleFavorite,
                onAddToPlaylist = onAddTrackToPlaylist,
                onEditTagsAndCover = onEditTagsAndCover,
                onRequestDeleteDisk = { trackPendingDiskDelete = it }
            )

            1 -> {
                if (favoriteTracks.isNotEmpty()) {
                    PlayAllRow(
                        label = "Favorite Tracks (${favoriteTracks.size})",
                        onPlayAll = { onPlayTracks(favoriteTracks, 0) }
                    )
                }
                TrackListView(
                    tracks = favoriteTracks,
                    currentTrackUri = uiState.currentTrack?.uri?.toString(),
                    favoriteUris = favoriteUris,
                    selectedUris = selectedUris,
                    playlists = playlists,
                    emptyMessage = "No favorites yet.\nTap the heart icon on Deck or any track row to save it here.",
                    onPlayAt = { idx -> onPlayTracks(favoriteTracks, idx) },
                    onToggleSelect = onToggleSelectTrack,
                    onPlayNext = onPlayNext,
                    onToggleFavorite = onToggleFavorite,
                    onAddToPlaylist = onAddTrackToPlaylist,
                    onEditTagsAndCover = onEditTagsAndCover,
                    onRequestDeleteDisk = { trackPendingDiskDelete = it }
                )
            }

            2 -> {
                if (recentTracks.isNotEmpty()) {
                    PlayAllRow(
                        label = "Recently Played (${recentTracks.size})",
                        onPlayAll = { onPlayTracks(recentTracks, 0) }
                    )
                }
                TrackListView(
                    tracks = recentTracks,
                    currentTrackUri = uiState.currentTrack?.uri?.toString(),
                    favoriteUris = favoriteUris,
                    selectedUris = selectedUris,
                    playlists = playlists,
                    emptyMessage = "No recent plays recorded yet.\nStart playing a track and it will appear here.",
                    onPlayAt = { idx -> onPlayTracks(recentTracks, idx) },
                    onToggleSelect = onToggleSelectTrack,
                    onPlayNext = onPlayNext,
                    onToggleFavorite = onToggleFavorite,
                    onAddToPlaylist = onAddTrackToPlaylist,
                    onEditTagsAndCover = onEditTagsAndCover,
                    onRequestDeleteDisk = { trackPendingDiskDelete = it }
                )
            }

            3 -> {
                if (selectedFolderPath == null) {
                    val folders = remember(filteredTracks) {
                        filteredTracks.groupBy { it.folderPath }
                            .entries
                            .sortedBy { it.value.firstOrNull()?.folderName?.lowercase() ?: "" }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(folders, key = { it.key }) { (path, folderTracks) ->
                            val first = folderTracks.first()
                            GroupRowItem(
                                icon = Icons.Rounded.Folder,
                                title = first.folderName,
                                subtitle = "${folderTracks.size} tracks • ${first.storageVolume} • ${first.folderPath}",
                                onClick = { selectedFolderPath = path }
                            )
                        }
                    }
                } else {
                    val folderTracks = filteredTracks.filter { it.folderPath == selectedFolderPath }
                    BackGroupHeader(
                        title = folderTracks.firstOrNull()?.folderName ?: "Folder",
                        onBack = { selectedFolderPath = null },
                        onPlayAll = { onPlayTracks(folderTracks, 0) }
                    )
                    TrackListView(
                        tracks = folderTracks,
                        currentTrackUri = uiState.currentTrack?.uri?.toString(),
                        favoriteUris = favoriteUris,
                        selectedUris = selectedUris,
                        playlists = playlists,
                        onPlayAt = { idx -> onPlayTracks(folderTracks, idx) },
                        onToggleSelect = onToggleSelectTrack,
                        onPlayNext = onPlayNext,
                        onToggleFavorite = onToggleFavorite,
                        onAddToPlaylist = onAddTrackToPlaylist,
                        onEditTagsAndCover = onEditTagsAndCover,
                        onRequestDeleteDisk = { trackPendingDiskDelete = it }
                    )
                }
            }

            4 -> {
                if (selectedArtist == null) {
                    val artists = remember(filteredTracks) { filteredTracks.groupBy { it.artist } }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(artists.entries.toList()) { (artist, artistTracks) ->
                            GroupRowItem(
                                icon = Icons.Rounded.Person,
                                title = artist,
                                subtitle = "${artistTracks.size} tracks",
                                onClick = { selectedArtist = artist }
                            )
                        }
                    }
                } else {
                    val artistTracks = filteredTracks.filter { it.artist == selectedArtist }
                    BackGroupHeader(
                        title = selectedArtist ?: "Artist",
                        onBack = { selectedArtist = null },
                        onPlayAll = { onPlayTracks(artistTracks, 0) }
                    )
                    TrackListView(
                        tracks = artistTracks,
                        currentTrackUri = uiState.currentTrack?.uri?.toString(),
                        favoriteUris = favoriteUris,
                        selectedUris = selectedUris,
                        playlists = playlists,
                        onPlayAt = { idx -> onPlayTracks(artistTracks, idx) },
                        onToggleSelect = onToggleSelectTrack,
                        onPlayNext = onPlayNext,
                        onToggleFavorite = onToggleFavorite,
                        onAddToPlaylist = onAddTrackToPlaylist,
                        onEditTagsAndCover = onEditTagsAndCover,
                        onRequestDeleteDisk = { trackPendingDiskDelete = it }
                    )
                }
            }

            5 -> {
                if (selectedAlbum == null) {
                    val albums = remember(filteredTracks) { filteredTracks.groupBy { it.artist + "\u0000" + it.album } }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(albums.entries.toList()) { (album, albumTracks) ->
                            GroupRowItem(
                                icon = Icons.Rounded.Album,
                                title = albumTracks.first().album,
                                subtitle = "${albumTracks.first().artist} • ${albumTracks.size} tracks",
                                onClick = { selectedAlbum = album }
                            )
                        }
                    }
                } else {
                    val albumTracks = filteredTracks.filter { it.artist + "\u0000" + it.album == selectedAlbum }
                    BackGroupHeader(
                        title = selectedAlbum?.substringAfter("\u0000") ?: "Album",
                        onBack = { selectedAlbum = null },
                        onPlayAll = { onPlayTracks(albumTracks, 0) }
                    )
                    TrackListView(
                        tracks = albumTracks,
                        currentTrackUri = uiState.currentTrack?.uri?.toString(),
                        favoriteUris = favoriteUris,
                        selectedUris = selectedUris,
                        playlists = playlists,
                        onPlayAt = { idx -> onPlayTracks(albumTracks, idx) },
                        onToggleSelect = onToggleSelectTrack,
                        onPlayNext = onPlayNext,
                        onToggleFavorite = onToggleFavorite,
                        onAddToPlaylist = onAddTrackToPlaylist,
                        onEditTagsAndCover = onEditTagsAndCover,
                        onRequestDeleteDisk = { trackPendingDiskDelete = it }
                    )
                }
            }

            6 -> {
                val smartMixes = remember(uiState.tracks, playCounts) {
                    WalkmanViewModel.buildSmartMixes(uiState.tracks, playCounts)
                }
                if (selectedPlaylistId == null) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Button(
                                onClick = { showCreatePlaylistDialog = true },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = WalkmanColors.TactileButton,
                                    contentColor = WalkmanColors.Accent
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Create Custom Playlist")
                            }
                        }

                        item {
                            Text(
                                text = "AUTO-UPDATING SMART MIXES",
                                color = WalkmanColors.LedCyan,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        items(smartMixes, key = { it.id }) { mix ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF070C14))
                                    .border(1.dp, WalkmanColors.LedCyan.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                    .clickable { selectedPlaylistId = mix.id }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = WalkmanColors.LedCyan)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(mix.name, color = WalkmanColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                                        Text("${mix.tracks.size} tracks • ${mix.subtitle}", color = WalkmanColors.TextSecondary, fontSize = 12.sp)
                                    }
                                }
                            }
                        }

                        if (playlists.isNotEmpty()) {
                            item {
                                Text(
                                    text = "MY PLAYLISTS",
                                    color = WalkmanColors.Accent,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                        }
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(WalkmanColors.DeckSurface)
                                    .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(12.dp))
                                    .clickable { selectedPlaylistId = pl.id }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = WalkmanColors.Accent)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column {
                                        Text(pl.name, color = WalkmanColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                                        Text("${pl.trackUris.size} tracks", color = WalkmanColors.TextSecondary, fontSize = 12.sp)
                                    }
                                }
                                IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete", tint = WalkmanColors.TextSecondary)
                                }
                            }
                        }
                    }
                } else {
                    val activeSmartMix = smartMixes.firstOrNull { it.id == selectedPlaylistId }
                    val pl = playlists.firstOrNull { it.id == selectedPlaylistId }
                    val activeTitle = activeSmartMix?.name ?: pl?.name ?: "Playlist"
                    val plTracks = when {
                        activeSmartMix != null -> activeSmartMix.tracks
                        pl != null -> pl.trackUris.mapNotNull { trackByUri[it] }.filter { query.isBlank() || (it.title + " " + it.artist + " " + it.album).lowercase().contains(query) }
                        else -> emptyList()
                    }

                    BackGroupHeader(
                        title = activeTitle,
                        onBack = { selectedPlaylistId = null },
                        onPlayAll = { onPlayTracks(plTracks, 0) }
                    )
                    TrackListView(
                        tracks = plTracks,
                        currentTrackUri = uiState.currentTrack?.uri?.toString(),
                        favoriteUris = favoriteUris,
                        selectedUris = selectedUris,
                        playlists = playlists,
                        onPlayAt = { idx -> onPlayTracks(plTracks, idx) },
                        onToggleSelect = onToggleSelectTrack,
                        onPlayNext = onPlayNext,
                        onToggleFavorite = onToggleFavorite,
                        onAddToPlaylist = onAddTrackToPlaylist,
                        onRemoveFromActivePlaylist = pl?.let { activePl ->
                            { trackUri -> onRemoveTrackFromPlaylist(activePl.id, trackUri) }
                        },
                        onEditTagsAndCover = onEditTagsAndCover,
                        onRequestDeleteDisk = { trackPendingDiskDelete = it }
                    )
                }
            }
        }
    }

    if (showBatchPlaylistDialog && selectedTracks.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showBatchPlaylistDialog = false },
            containerColor = WalkmanColors.DeckSurface,
            title = { Text("Add ${selectedTracks.size} Tracks to Playlist", color = WalkmanColors.TextPrimary) },
            text = {
                if (playlists.isEmpty()) {
                    Text(
                        "Create a custom playlist in the Playlists tab first.",
                        color = WalkmanColors.TextSecondary,
                        fontSize = 13.sp
                    )
                } else {
                    Column(Modifier.heightIn(max=420.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        playlists.forEach { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF0A0F18))
                                    .clickable {
                                        onPlaylistBatch(pl.id,selectedTracks.map { it.uriString })
                                        showBatchPlaylistDialog = false
                                        selectedUris = emptySet()
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = WalkmanColors.Accent)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(pl.name, color = WalkmanColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBatchPlaylistDialog = false }) {
                    Text("Close", color = WalkmanColors.TextSecondary)
                }
            }
        )
    }

    if (tracksPendingBatchDelete.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { tracksPendingBatchDelete = emptyList() },
            containerColor = WalkmanColors.DeckSurface,
            title = { Text("Delete ${tracksPendingBatchDelete.size} Tracks from Disk?", color = WalkmanColors.TextPrimary) },
            text = {
                Text(
                    "Permanently delete ${tracksPendingBatchDelete.size} selected audio files from storage? This cannot be undone.",
                    color = WalkmanColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteTracksFromDisk(tracksPendingBatchDelete)
                    tracksPendingBatchDelete = emptyList()
                    selectedUris = emptySet()
                }) {
                    Text("Delete All", color = WalkmanColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { tracksPendingBatchDelete = emptyList() }) {
                    Text("Cancel", color = WalkmanColors.TextSecondary)
                }
            }
        )
    }

    trackPendingDiskDelete?.let { pending ->
        AlertDialog(
            onDismissRequest = { trackPendingDiskDelete = null },
            containerColor = WalkmanColors.DeckSurface,
            title = { Text("Delete Track from Disk?", color = WalkmanColors.TextPrimary) },
            text = {
                Text(
                    "Permanently delete '${pending.title}' from storage? This cannot be undone.",
                    color = WalkmanColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteFromDisk(pending)
                    trackPendingDiskDelete = null
                }) {
                    Text("Delete", color = WalkmanColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { trackPendingDiskDelete = null }) {
                    Text("Cancel", color = WalkmanColors.TextSecondary)
                }
            }
        )
    }

    if (showCreatePlaylistDialog) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreatePlaylistDialog = false },
            containerColor = WalkmanColors.DeckSurface,
            title = { Text("New Playlist", color = WalkmanColors.TextPrimary) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("e.g. Commute FLACs") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onCreatePlaylist(newName)
                    showCreatePlaylistDialog = false
                }) {
                    Text("Create", color = WalkmanColors.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistDialog = false }) {
                    Text("Cancel", color = WalkmanColors.TextSecondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackListView(
    tracks: List<AudioTrack>,
    currentTrackUri: String?,
    favoriteUris: Set<String>,
    selectedUris: Set<String>,
    playlists: List<UserPlaylist>,
    emptyMessage: String = "No offline tracks found.\nInsert microSD or tap Refresh / SD icon above.",
    onPlayAt: (Int) -> Unit,
    onToggleSelect: (String) -> Unit,
    onPlayNext: (AudioTrack) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onAddToPlaylist: (String, String) -> Unit,
    onRemoveFromActivePlaylist: ((String) -> Unit)? = null,
    onEditTagsAndCover: (AudioTrack) -> Unit,
    onRequestDeleteDisk: (AudioTrack) -> Unit
) {
    if (tracks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = emptyMessage,
                color = WalkmanColors.TextSecondary,
                fontSize = 13.sp
            )
        }
        return
    }
    val selectionMode = selectedUris.isNotEmpty()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(tracks, key = { _, t -> "${t.id}_${t.uri}" }) { idx, track ->
            val isCurrent = track.uri.toString() == currentTrackUri
            val isFav = track.uriString in favoriteUris
            val isSelected = track.uriString in selectedUris
            var menuExpanded by remember { mutableStateOf(false) }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        when {
                            isSelected -> WalkmanColors.LedCyan.copy(alpha = 0.14f)
                            isCurrent -> WalkmanColors.ActiveRowBg
                            else -> WalkmanColors.DeckSurface
                        }
                    )
                    .border(
                        1.dp,
                        when {
                            isSelected -> WalkmanColors.LedCyan
                            isCurrent -> WalkmanColors.Accent
                            else -> WalkmanColors.TactileBorder
                        },
                        RoundedCornerShape(12.dp)
                    )
                    .combinedClickable(
                        onClick = {
                            if (selectionMode) onToggleSelect(track.uriString)
                            else onPlayAt(idx)
                        },
                        onLongClick = { onToggleSelect(track.uriString) }
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when {
                        selectionMode && isSelected -> Icons.Rounded.CheckCircle
                        selectionMode -> Icons.Rounded.RadioButtonUnchecked
                        else -> Icons.Rounded.MusicNote
                    },
                    contentDescription = null,
                    tint = when {
                        isSelected -> WalkmanColors.LedCyan
                        isCurrent -> WalkmanColors.Accent
                        else -> WalkmanColors.TextSecondary
                    },
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = if (isCurrent) WalkmanColors.Accent else WalkmanColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${track.artist} • ${track.formatLabel} • ${track.storageVolume}",
                        color = WalkmanColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { onToggleFavorite(track.uriString) },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isFav) "Unfavorite" else "Favorite",
                        tint = if (isFav) WalkmanColors.AccentWarm else WalkmanColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Track Options", tint = WalkmanColors.TextSecondary)
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text("Play Next") },
                            onClick = {
                                onPlayNext(track)
                                menuExpanded = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Edit Tags / Cover Art") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                onEditTagsAndCover(track)
                                menuExpanded = false
                            }
                        )
                        if (onRemoveFromActivePlaylist != null) {
                            DropdownMenuItem(
                                text = { Text("Remove from Playlist") },
                                onClick = {
                                    onRemoveFromActivePlaylist(track.uriString)
                                    menuExpanded = false
                                }
                            )
                        }
                        playlists.forEach { pl ->
                            DropdownMenuItem(
                                text = { Text("Add to ${pl.name}") },
                                onClick = {
                                    onAddToPlaylist(pl.id, track.uriString)
                                    menuExpanded = false
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Delete from Disk", color = WalkmanColors.DangerRed) },
                            onClick = {
                                onRequestDeleteDisk(track)
                                menuExpanded = false
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupRowItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(WalkmanColors.DeckSurface)
            .border(1.dp, WalkmanColors.TactileBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = WalkmanColors.Accent)
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(title, color = WalkmanColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = WalkmanColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlayAllRow(label: String, onPlayAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = WalkmanColors.LedCyan,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp
        )
        Button(
            onClick = onPlayAll,
            colors = ButtonDefaults.buttonColors(containerColor = WalkmanColors.Accent, contentColor = Color.Black)
        ) {
            Text("Play All", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun BackGroupHeader(title: String, onBack: () -> Unit, onPlayAll: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onBack) {
            Text("< Back ($title)", color = WalkmanColors.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Button(
            onClick = onPlayAll,
            colors = ButtonDefaults.buttonColors(containerColor = WalkmanColors.Accent, contentColor = Color.Black)
        ) {
            Text("Play All", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun BatchSelectionActionBar(
    selectedCount: Int,
    onPlayNext: () -> Unit,
    onFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF071320))
            .border(1.dp, WalkmanColors.LedCyan.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClear, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Clear selection", tint = WalkmanColors.TextSecondary, modifier = Modifier.size(16.dp))
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "$selectedCount SEL",
                color = WalkmanColors.LedCyan,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPlayNext) {
                Text("Next", color = WalkmanColors.TextPrimary, fontSize = 11.sp)
            }
            IconButton(onClick = onFavorite, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Favorite, contentDescription = "Favorite Selected", tint = WalkmanColors.AccentWarm, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onAddToPlaylist, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Add to Playlist", tint = WalkmanColors.LedCyan, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Delete, contentDescription = "Delete Selected", tint = WalkmanColors.DangerRed, modifier = Modifier.size(18.dp))
            }
        }
    }
}
