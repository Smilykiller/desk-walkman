package com.walkman.offline.data

import android.content.Context
import android.content.SharedPreferences
import com.walkman.offline.audio.DeckVisualMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

enum class AssistButtonAction(val label: String) {
    PLAY_PAUSE("Play / Pause"),
    NEXT_TRACK("Skip Next"),
    PREVIOUS_TRACK("Skip Previous"),
    TOGGLE_POCKET_LOCK("Toggle Pocket-Lock"),
    TOGGLE_COMMUTE("Toggle Commute Mode")
}

enum class DownloadEngine(val label: String) {
    OKHTTP("Direct download"),
    DOWNLOAD_MANAGER("System download")
}

enum class SmartTempoMode(val label: String) {
    CALM_TO_ENERGETIC("Warm-up (Calm -> Peak)"),
    ENERGETIC_TO_CALM("Cool-down (Peak -> Calm)"),
    WAVE("Wave Arc (Calm -> Peak -> Calm)")
}

enum class LibrarySortBy(val label: String) {
    TITLE_AZ("A–Z"),
    MOST_PLAYED("Most Played"),
    NEWLY_ADDED("Newly Added")
}

data class TempoStatsCache(
    val energyScore: Float,
    val estimatedBpm: Int
)

data class BackupImportResult(
    val playlistCount: Int,
    val favoriteCount: Int,
    val playCountEntries: Int,
    val recentCount: Int
)

data class TrackTagOverride(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val customArtPath: String? = null
)

data class WalkmanSettings(
    val eqEnabled: Boolean = true,
    val eqPresetIndex: Int = 1, // 0=Flat, 1=Walkman Warm, 2=Bass Heavy, 3=Vocal, 4=Rock, 5=Electronic, -1=Custom
    val eqBandLevelsMb: List<Int> = listOf(200, 100, 0, 150, 250),
    val bassBoostStrength: Int = 250,
    val playbackSpeed: Float = 1.0f,
    val highResolutionOutput: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = 0, // 0=OFF, 1=ONE, 2=ALL
    val pocketLockEnabled: Boolean = false,
    val autoPocketOnProximity: Boolean = true,
    val volumeDoubleTapSkipEnabled: Boolean = true,
    val volumeLongPressMs: Long = 480L,
    val commuteModeEnabled: Boolean = false,
    val autoPlayOnBluetooth: Boolean = true,
    val assistButtonAction: AssistButtonAction = AssistButtonAction.PLAY_PAUSE,
    val downloadEngine: DownloadEngine = DownloadEngine.OKHTTP,
    val safMusicTreeUri: String? = null,
    val saveDownloadsToSdCard: Boolean = true,
    val smartTempoMode: SmartTempoMode = SmartTempoMode.CALM_TO_ENERGETIC,
    val librarySortBy: LibrarySortBy = LibrarySortBy.TITLE_AZ,
    val librarySortAscending: Boolean = true,
    val customLockscreenEnabled: Boolean = true,
    val deckVisualMode: DeckVisualMode = DeckVisualMode.ARTWORK,
    val lastPlayedUri: String? = null,
    val lastPlayedPositionMs: Long = 0L
)

class WalkmanPreferences(private val context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<WalkmanSettings> = _settings.asStateFlow()

    private val _playlists = MutableStateFlow(loadPlaylists())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    private fun loadSettings(): WalkmanSettings {
        val defaultBands = listOf(200, 100, 0, 150, 250)
        val bandStr = prefs.getString(KEY_EQ_BANDS, null)
        val bands = if (!bandStr.isNullOrBlank()) {
            bandStr.split(",").mapNotNull { it.trim().toIntOrNull() }.ifEmpty { defaultBands }
        } else {
            defaultBands
        }
        val assistAction = runCatching {
            AssistButtonAction.valueOf(
                prefs.getString(KEY_ASSIST_ACTION, AssistButtonAction.PLAY_PAUSE.name)
                    ?: AssistButtonAction.PLAY_PAUSE.name
            )
        }.getOrDefault(AssistButtonAction.PLAY_PAUSE)

        val dlEngine = runCatching {
            DownloadEngine.valueOf(
                prefs.getString(KEY_DOWNLOAD_ENGINE, DownloadEngine.OKHTTP.name)
                    ?: DownloadEngine.OKHTTP.name
            )
        }.getOrDefault(DownloadEngine.OKHTTP)

        val tempoMode = runCatching {
            SmartTempoMode.valueOf(
                prefs.getString(KEY_TEMPO_MODE, SmartTempoMode.CALM_TO_ENERGETIC.name)
                    ?: SmartTempoMode.CALM_TO_ENERGETIC.name
            )
        }.getOrDefault(SmartTempoMode.CALM_TO_ENERGETIC)

        val sortBy = runCatching {
            LibrarySortBy.valueOf(
                prefs.getString(KEY_SORT_BY, LibrarySortBy.TITLE_AZ.name)
                    ?: LibrarySortBy.TITLE_AZ.name
            )
        }.getOrDefault(LibrarySortBy.TITLE_AZ)

        val visualMode = runCatching {
            DeckVisualMode.valueOf(
                prefs.getString(KEY_VISUAL_MODE, DeckVisualMode.ARTWORK.name)
                    ?: DeckVisualMode.ARTWORK.name
            )
        }.getOrDefault(DeckVisualMode.ARTWORK)

        return WalkmanSettings(
            eqEnabled = prefs.getBoolean(KEY_EQ_ENABLED, true),
            eqPresetIndex = prefs.getInt(KEY_EQ_PRESET, 1),
            eqBandLevelsMb = bands,
            bassBoostStrength = prefs.getInt(KEY_BASS_BOOST, 250).coerceIn(0, 1000),
            playbackSpeed = prefs.getFloat(KEY_PLAYBACK_SPEED, 1.0f).takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1f,
            highResolutionOutput = prefs.getBoolean("high_resolution_pcm",false),
            shuffleEnabled = prefs.getBoolean(KEY_SHUFFLE, false),
            repeatMode = prefs.getInt(KEY_REPEAT_MODE, 0).coerceIn(0,2),
            pocketLockEnabled = prefs.getBoolean(KEY_POCKET_LOCK, false),
            autoPocketOnProximity = prefs.getBoolean(KEY_AUTO_POCKET_PROX, true),
            volumeDoubleTapSkipEnabled = prefs.getBoolean(KEY_VOL_DOUBLE_TAP, true),
            volumeLongPressMs = prefs.getLong(KEY_VOL_LONG_PRESS_MS, 480L).coerceIn(300L, 900L),
            commuteModeEnabled = prefs.getBoolean(KEY_COMMUTE_MODE, false),
            autoPlayOnBluetooth = prefs.getBoolean(KEY_AUTO_PLAY_BT, true),
            assistButtonAction = assistAction,
            downloadEngine = dlEngine,
            safMusicTreeUri = prefs.getString(KEY_SAF_TREE_URI, null),
            saveDownloadsToSdCard = prefs.getBoolean(KEY_SAVE_TO_SD, true),
            smartTempoMode = tempoMode,
            librarySortBy = sortBy,
            librarySortAscending = prefs.getBoolean(KEY_SORT_ASC, true),
            customLockscreenEnabled = prefs.getBoolean(KEY_CUSTOM_LOCKSCREEN, true),
            deckVisualMode = visualMode,
            lastPlayedUri = prefs.getString(KEY_LAST_URI, null),
            lastPlayedPositionMs = prefs.getLong(KEY_LAST_POS, 0L)
        )
    }

    @Synchronized
    fun update(transform: (WalkmanSettings) -> WalkmanSettings) {
        val next = transform(_settings.value)
        persistSettings(next)
        _settings.value = next
    }

    private fun persistSettings(s: WalkmanSettings) {
        prefs.edit()
            .putBoolean(KEY_EQ_ENABLED, s.eqEnabled)
            .putInt(KEY_EQ_PRESET, s.eqPresetIndex)
            .putString(KEY_EQ_BANDS, s.eqBandLevelsMb.joinToString(","))
            .putInt(KEY_BASS_BOOST, s.bassBoostStrength)
            .putFloat(KEY_PLAYBACK_SPEED, s.playbackSpeed)
            .putBoolean("high_resolution_pcm",s.highResolutionOutput)
            .putBoolean(KEY_SHUFFLE, s.shuffleEnabled)
            .putInt(KEY_REPEAT_MODE, s.repeatMode)
            .putBoolean(KEY_POCKET_LOCK, s.pocketLockEnabled)
            .putBoolean(KEY_AUTO_POCKET_PROX, s.autoPocketOnProximity)
            .putBoolean(KEY_VOL_DOUBLE_TAP, s.volumeDoubleTapSkipEnabled)
            .putLong(KEY_VOL_LONG_PRESS_MS, s.volumeLongPressMs)
            .putBoolean(KEY_COMMUTE_MODE, s.commuteModeEnabled)
            .putBoolean(KEY_AUTO_PLAY_BT, s.autoPlayOnBluetooth)
            .putString(KEY_ASSIST_ACTION, s.assistButtonAction.name)
            .putString(KEY_DOWNLOAD_ENGINE, s.downloadEngine.name)
            .putString(KEY_SAF_TREE_URI, s.safMusicTreeUri)
            .putBoolean(KEY_SAVE_TO_SD, s.saveDownloadsToSdCard)
            .putString(KEY_TEMPO_MODE, s.smartTempoMode.name)
            .putString(KEY_SORT_BY, s.librarySortBy.name)
            .putBoolean(KEY_SORT_ASC, s.librarySortAscending)
            .putBoolean(KEY_CUSTOM_LOCKSCREEN, s.customLockscreenEnabled)
            .putString(KEY_VISUAL_MODE, s.deckVisualMode.name)
            .putString(KEY_LAST_URI, s.lastPlayedUri)
            .putLong(KEY_LAST_POS, s.lastPlayedPositionMs)
            .apply()
    }

    private fun loadPlaylists(): List<UserPlaylist> {
        val raw = prefs.getString(KEY_PLAYLISTS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val urisArr = obj.optJSONArray("tracks") ?: JSONArray()
                    val uris = buildList {
                        for (j in 0 until urisArr.length()) {
                            add(urisArr.getString(j))
                        }
                    }
                    add(
                        UserPlaylist(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            trackUris = uris
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun createPlaylist(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val newList = _playlists.value + UserPlaylist(
            id = java.util.UUID.randomUUID().toString(),
            name = trimmed,
            trackUris = emptyList()
        )
        savePlaylists(newList)
    }

    @Synchronized
    fun toggleFavorites(uris: Collection<String>) {
        val remove = uris.isNotEmpty() && uris.all { it in _favoriteUris.value }
        saveFavorites(if (remove) _favoriteUris.value - uris.toSet() else _favoriteUris.value + uris)
    }

    @Synchronized
    fun addTracksToPlaylist(id: String, uris: Collection<String>) {
        savePlaylists(_playlists.value.map { if (it.id == id) it.copy(trackUris = (it.trackUris + uris).distinct()) else it })
    }

    @Synchronized
    fun removeReferences(uris: Set<String>) {
        savePlaylists(_playlists.value.map { it.copy(trackUris = it.trackUris.filterNot(uris::contains)) })
        saveFavorites(_favoriteUris.value - uris)
        saveRecentTracks(_recentTrackUris.value.filterNot(uris::contains))
        savePlayCounts(_playCounts.value - uris)
        saveTagOverrides(_tagOverrides.value - uris)
    }

    /** Remap references only when scanning proved two URIs identify the same physical path. */
    @Synchronized
    fun migrateSourceAliases(aliases: Map<String,String>) {
        if(aliases.isEmpty()) return
        fun resolve(uri:String):String { var result=uri;val seen=HashSet<String>();while(seen.add(result)) { result=aliases[result] ?: return result };return uri }
        savePlaylists(_playlists.value.map { it.copy(trackUris=it.trackUris.map(::resolve).distinct()) })
        saveFavorites(_favoriteUris.value.map(::resolve).toSet())
        saveRecentTracks(_recentTrackUris.value.map(::resolve).distinct())
        val counts=LinkedHashMap<String,Int>()
        _playCounts.value.forEach { (uri,count) -> val target=resolve(uri);counts[target]=((counts[target] ?: 0).toLong()+count).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
        savePlayCounts(counts)
        val tags=_tagOverrides.value.toMutableMap()
        aliases.forEach { (old,_) -> tags.remove(old)?.let { val resolved = resolve(old); if (!tags.containsKey(resolved)) tags[resolved] = it } }
        saveTagOverrides(tags)
        prefs.getString("playback_snapshot_v2",null)?.let { json -> runCatching {
            val arr=JSONArray(json);for(i in 0 until arr.length()) { val item=arr.getJSONObject(i);item.put("uri",resolve(item.getString("uri"))) }
            savePlaybackSnapshot(arr.toString())
        } }
        _settings.value.lastPlayedUri?.let { uri -> if(resolve(uri)!=uri) update { it.copy(lastPlayedUri=resolve(uri)) } }
    }

    fun firstSeen(uri: String): Long {
        val key = "first_seen_$uri"
        return prefs.getLong(key, 0L).takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000L).also {
            prefs.edit().putLong(key, it).apply()
        }
    }

    fun savePlaybackCursor(entryId: String,position: Long) { prefs.edit().putString("cursor_entry",entryId).putLong("cursor_position",position).apply() }
    fun playbackCursor(): Pair<String?,Long> = prefs.getString("cursor_entry",null) to prefs.getLong("cursor_position",0)

    fun savePlaybackSnapshot(json: String) { prefs.edit().putString("playback_snapshot_v2", json).apply() }
    fun playbackSnapshot(): String? = prefs.getString("playback_snapshot_v2", null)

    fun deletePlaylist(playlistId: String) {
        savePlaylists(_playlists.value.filterNot { it.id == playlistId })
    }

    fun addTrackToPlaylist(playlistId: String, trackUri: String) {
        val updated = _playlists.value.map { pl ->
            if (pl.id == playlistId && trackUri !in pl.trackUris) {
                pl.copy(trackUris = pl.trackUris + trackUri)
            } else {
                pl
            }
        }
        savePlaylists(updated)
    }

    fun removeTrackFromPlaylist(playlistId: String, trackUri: String) {
        val updated = _playlists.value.map { pl ->
            if (pl.id == playlistId) {
                pl.copy(trackUris = pl.trackUris.filterNot { it == trackUri })
            } else {
                pl
            }
        }
        savePlaylists(updated)
    }

    private fun savePlaylists(list: List<UserPlaylist>) {
        val arr = JSONArray()
        list.forEach { pl ->
            val obj = JSONObject()
            obj.put("id", pl.id)
            obj.put("name", pl.name)
            obj.put("tracks", JSONArray(pl.trackUris))
            arr.put(obj)
        }
        prefs.edit().putString(KEY_PLAYLISTS_JSON, arr.toString()).apply()
        _playlists.value = list
    }

    fun getCachedTempo(trackKey: String): TempoStatsCache? {
        val raw = prefs.getString("$KEY_TEMPO_PREFIX$trackKey", null) ?: return null
        val parts = raw.split("|")
        if (parts.size != 2) return null
        val energy = parts[0].toFloatOrNull() ?: return null
        val bpm = parts[1].toIntOrNull() ?: return null
        return TempoStatsCache(energy, bpm)
    }

    fun putCachedTempo(trackKey: String, energyScore: Float, estimatedBpm: Int) {
        prefs.edit().putString("$KEY_TEMPO_PREFIX$trackKey", "$energyScore|$estimatedBpm").apply()
    }

    fun removeTrackReferences(trackUri: String, sizeBytes: Long, lastModifiedSec: Long) {
        if (trackUri.isBlank()) return
        if (trackUri in _favoriteUris.value) {
            saveFavorites(_favoriteUris.value - trackUri)
        }
        if (trackUri in _recentTrackUris.value) {
            saveRecentTracks(_recentTrackUris.value.filterNot { it == trackUri })
        }
        if (trackUri in _playCounts.value) {
            savePlayCounts(_playCounts.value - trackUri)
        }
        val tempoKey = "$KEY_TEMPO_PREFIX$trackUri|$sizeBytes|$lastModifiedSec"
        if (prefs.contains(tempoKey)) {
            prefs.edit().remove(tempoKey).apply()
        }
        val override = _tagOverrides.value[trackUri]
        if (override != null) {
            // Cover cleanup is owned by the artwork repository; never delete an unchecked preference path.
            saveTagOverrides(_tagOverrides.value - trackUri)
        }
    }

    private val _tagOverrides = MutableStateFlow(loadTagOverrides())
    val tagOverrides: StateFlow<Map<String, TrackTagOverride>> = _tagOverrides.asStateFlow()

    private fun loadTagOverrides(): Map<String, TrackTagOverride> {
        val raw = prefs.getString(KEY_TAG_OVERRIDES_JSON, null) ?: return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val uri = keys.next()
                    val obj = root.optJSONObject(uri) ?: continue
                    put(
                        uri,
                        TrackTagOverride(
                            title = obj.optString("title").takeIf { it.isNotBlank() },
                            artist = obj.optString("artist").takeIf { it.isNotBlank() },
                            album = obj.optString("album").takeIf { it.isNotBlank() },
                            customArtPath = obj.optString("artPath").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun saveTagOverride(trackUri: String, override: TrackTagOverride) {
        if (trackUri.isBlank()) return
        val next = _tagOverrides.value.toMutableMap()
        val hasValues = !override.title.isNullOrBlank() ||
            !override.artist.isNullOrBlank() ||
            !override.album.isNullOrBlank() ||
            !override.customArtPath.isNullOrBlank()
        if (hasValues) {
            next[trackUri] = override
        } else {
            next.remove(trackUri)
        }
        saveTagOverrides(next)
    }

    private fun saveTagOverrides(map: Map<String, TrackTagOverride>) {
        val previous=_tagOverrides.value
        val root = JSONObject()
        map.forEach { (uri, ov) ->
            val obj = JSONObject()
            ov.title?.let { obj.put("title", it) }
            ov.artist?.let { obj.put("artist", it) }
            ov.album?.let { obj.put("album", it) }
            ov.customArtPath?.let { obj.put("artPath", it) }
            root.put(uri, obj)
        }
        prefs.edit().putString(KEY_TAG_OVERRIDES_JSON, root.toString()).apply()
        _tagOverrides.value = map
        removeObsoleteCovers(previous,map)
    }

    private fun removeObsoleteCovers(previous: Map<String,TrackTagOverride>, next: Map<String,TrackTagOverride>) {
        val retained=next.values.mapNotNull { it.customArtPath }.toSet()
        val directory=java.io.File(context.filesDir,"custom_covers").canonicalFile
        previous.values.mapNotNull { it.customArtPath }.distinct().filterNot(retained::contains).forEach { path ->
            runCatching { val file=java.io.File(path).canonicalFile;if(file.parentFile==directory) file.delete() }
        }
    }

    fun applyTagOverrides(tracks: List<AudioTrack>): List<AudioTrack> {
        return applyTagOverridesToList(tracks, _tagOverrides.value)
    }

    private val _playCounts = MutableStateFlow(loadPlayCounts())
    val playCounts: StateFlow<Map<String, Int>> = _playCounts.asStateFlow()

    private val _favoriteUris = MutableStateFlow(loadFavorites())
    val favoriteUris: StateFlow<Set<String>> = _favoriteUris.asStateFlow()

    private val _recentTrackUris = MutableStateFlow(loadRecentTracks())
    val recentTrackUris: StateFlow<List<String>> = _recentTrackUris.asStateFlow()

    private fun loadFavorites(): Set<String> {
        val raw = prefs.getString(KEY_FAVORITES_JSON, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }.getOrDefault(emptySet())
    }

    fun toggleFavorite(trackUri: String) {
        if (trackUri.isBlank()) return
        val next = _favoriteUris.value.toMutableSet().apply {
            if (!add(trackUri)) remove(trackUri)
        }
        saveFavorites(next)
    }

    private fun saveFavorites(favs: Set<String>) {
        val arr = JSONArray()
        favs.forEach { arr.put(it) }
        prefs.edit().putString(KEY_FAVORITES_JSON, arr.toString()).apply()
        _favoriteUris.value = favs
    }

    private fun loadRecentTracks(): List<String> {
        val raw = prefs.getString(KEY_RECENT_URIS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun recordRecentTrack(trackUri: String) {
        if (trackUri.isBlank()) return
        val updated = (listOf(trackUri) + _recentTrackUris.value.filterNot { it == trackUri })
            .take(MAX_RECENT_TRACKS)
        saveRecentTracks(updated)
    }

    private fun saveRecentTracks(recent: List<String>) {
        val arr = JSONArray()
        recent.forEach { arr.put(it) }
        prefs.edit().putString(KEY_RECENT_URIS_JSON, arr.toString()).apply()
        _recentTrackUris.value = recent
    }

    private fun loadPlayCounts(): Map<String, Int> {
        val raw = prefs.getString(KEY_PLAY_COUNTS_JSON, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, obj.optInt(k, 0))
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun incrementPlayCount(trackUri: String) {
        if (trackUri.isBlank()) return
        val next = _playCounts.value.toMutableMap()
        next[trackUri] = ((next[trackUri] ?: 0).toLong()+1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        savePlayCounts(next)
        recordRecentTrack(trackUri)
    }

    private fun savePlayCounts(counts: Map<String, Int>) {
        val obj = JSONObject()
        counts.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString(KEY_PLAY_COUNTS_JSON, obj.toString()).apply()
        _playCounts.value = counts
    }

    fun exportBackupJson(): String {
        val root = JSONObject()
        root.put("version", 2)
        root.put("exportedAtMs", System.currentTimeMillis())
        val referenceIndex=JSONObject()
        runCatching { val cache=JSONObject(android.util.AtomicFile(java.io.File(context.filesDir,"walkman_library_cache.json")).openRead().bufferedReader().use { it.readText() })
            cache.optJSONArray("tracks")?.let { arr -> for(i in 0 until arr.length()) { val t=arr.getJSONObject(i)
                referenceIndex.put(t.getString("uri"),JSONObject().put("name",java.io.File(t.optString("path")).name).put("size",t.optLong("size")).put("duration",t.optLong("dur")))
            } }
        }
        root.put("trackReferences",referenceIndex)

        val playlistsArr = JSONArray()
        _playlists.value.forEach { pl ->
            playlistsArr.put(
                JSONObject().apply {
                    put("id", pl.id)
                    put("name", pl.name)
                    put("tracks", JSONArray(pl.trackUris))
                }
            )
        }
        root.put("playlists", playlistsArr)
        root.put("favorites", JSONArray(_favoriteUris.value.toList()))
        root.put("recent", JSONArray(_recentTrackUris.value))

        val countsObj = JSONObject()
        _playCounts.value.forEach { (uri, count) -> countsObj.put(uri, count) }
        root.put("playCounts", countsObj)

        val overrides = JSONObject()
        _tagOverrides.value.forEach { (uri, ov) ->
            val obj = JSONObject().put("title", ov.title).put("artist", ov.artist).put("album", ov.album)
            ov.customArtPath?.let { path ->
                val file = java.io.File(path)
                if (file.exists() && file.length() <= 512_000L) obj.put("cover", android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP))
            }
            overrides.put(uri, obj)
        }
        root.put("overrides", overrides)
        val settings = _settings.value
        root.put("audioSettings", JSONObject().put("eqEnabled", settings.eqEnabled)
            .put("eqBands", JSONArray(settings.eqBandLevelsMb)).put("bass", settings.bassBoostStrength)
            .put("speed", settings.playbackSpeed.toDouble()).put("highResolution",settings.highResolutionOutput).put("visual", settings.deckVisualMode.name))
        return root.toString(2).also { require(it.toByteArray().size <= 16*1024*1024) { "Backup exceeds 16 MB; reduce embedded cover artwork before exporting" } }
    }

    fun importBackupJson(rawJson: String): BackupImportResult {
        require(rawJson.toByteArray().size <= 16 * 1024 * 1024) { "Backup is larger than 16 MB" }
        val root = JSONObject(rawJson)
        require(root.optInt("version", 0) in 1..2) { "Unsupported backup version" }
        require(root.has("playlists") && root.has("favorites")) { "This is not a Walkman backup" }
        require((root.optJSONArray("playlists")?.length() ?: 0) <= 1000) { "Too many playlists" }
        require((root.optJSONArray("favorites")?.length() ?: 0) <= 100_000) { "Too many favorites" }

        val remap=HashMap<String,String>()
        root.optJSONObject("trackReferences")?.let { refs ->
            val local=runCatching { JSONObject(android.util.AtomicFile(java.io.File(context.filesDir,"walkman_library_cache.json")).openRead().bufferedReader().use { it.readText() }).getJSONArray("tracks") }.getOrNull()
            fun key(name:String,size:Long)=name.lowercase(java.util.Locale.ROOT)+"|"+size
            val candidates=HashMap<String,MutableList<String>>()
            local?.let { arr -> for(i in 0 until arr.length()) { val t=arr.getJSONObject(i); val name=java.io.File(t.optString("path")).name;val size=t.optLong("size")
                if(name.isNotBlank() && size>0) candidates.getOrPut(key(name,size)){mutableListOf()}.add(t.getString("uri"))
            } }
            refs.keys().forEach { uri -> val ref=refs.getJSONObject(uri);candidates[key(ref.optString("name"),ref.optLong("size"))]?.distinct()?.singleOrNull()?.let { remap[uri]=it } }
        }
        fun resolve(uri:String)=remap[uri] ?: uri
        val incomingPlaylists = mutableListOf<UserPlaylist>()
        val plArr = root.optJSONArray("playlists")
        if (plArr != null) {
            for (i in 0 until plArr.length()) {
                val obj = plArr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { "pl_${System.currentTimeMillis()}_$i" }
                val name = obj.optString("name").trim()
                if (name.isEmpty()) continue
                require(name.length <= 200) { "Playlist name is too long" }
                val tracksArr = obj.optJSONArray("tracks")
                require((tracksArr?.length() ?: 0) <= 50_000) { "Playlist is too large" }
                val tracks = buildList {
                    if (tracksArr != null) {
                        for (j in 0 until tracksArr.length()) {
                            tracksArr.optString(j).takeIf { it.isNotBlank() }?.let { add(resolve(it)) }
                        }
                    }
                }
                incomingPlaylists.add(UserPlaylist(id = id, name = name, trackUris = tracks))
            }
        }

        val incomingFavs = buildSet {
            val favArr = root.optJSONArray("favorites")
            if (favArr != null) {
                for (i in 0 until favArr.length()) {
                    favArr.optString(i).takeIf { it.isNotBlank() }?.let { add(resolve(it)) }
                }
            }
        }

        val incomingRecent = buildList {
            val recArr = root.optJSONArray("recent")
            if (recArr != null) {
                for (i in 0 until recArr.length()) {
                    recArr.optString(i).takeIf { it.isNotBlank() }?.let { add(resolve(it)) }
                }
            }
        }

        val incomingCounts = buildMap {
            val countsObj = root.optJSONObject("playCounts")
            if (countsObj != null) {
                val keys = countsObj.keys()
                while (keys.hasNext()) {
                    val uri = keys.next()
                    val count = countsObj.optInt(uri, 0)
                    if (uri.isNotBlank() && count > 0) put(resolve(uri), count)
                }
            }
        }

        val mergedPlaylists = mergePlaylists(_playlists.value, incomingPlaylists)
        val mergedFavorites = _favoriteUris.value + incomingFavs
        val mergedCounts = mergePlayCounts(_playCounts.value, incomingCounts)
        val mergedRecent = mergeRecentTracks(_recentTrackUris.value, incomingRecent)

        // Validate all imported cover bytes before changing the existing library.
        val nextOverrides = _tagOverrides.value.toMutableMap()
        val incomingOverrides = root.optJSONObject("overrides")
        val decoded = mutableListOf<Pair<String, ByteArray>>()
        incomingOverrides?.keys()?.forEach { originalUri ->
            val uri=resolve(originalUri)
            val obj = incomingOverrides.getJSONObject(originalUri)
            val cover = obj.optString("cover")
            if (cover.isNotBlank()) {
                require(cover.length <= 700_000) { "Cover is too large" }
                val bytes = android.util.Base64.decode(cover, android.util.Base64.DEFAULT)
                require(bytes.size <= 512_000 && bytes.size >= 4 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte()) { "Invalid backup cover" }
                decoded += uri to bytes
            }
            nextOverrides[uri] = TrackTagOverride(obj.optString("title").takeIf { it.isNotBlank() },
                obj.optString("artist").takeIf { it.isNotBlank() }, obj.optString("album").takeIf { it.isNotBlank() },
                nextOverrides[uri]?.customArtPath)
        }
        val created = mutableListOf<java.io.File>()
        try {
            decoded.forEach { (uri, bytes) ->
                val dir = java.io.File(context.applicationContext.filesDir, "custom_covers").apply { mkdirs() }
                val file = java.io.File(dir, java.util.UUID.randomUUID().toString() + ".jpg")
                file.writeBytes(bytes); created += file
                nextOverrides[uri] = nextOverrides.getValue(uri).copy(customArtPath = file.path)
            }
            val editor = prefs.edit()
                .putString(KEY_PLAYLISTS_JSON, JSONArray(mergedPlaylists.map { pl -> JSONObject().put("id", pl.id).put("name", pl.name).put("tracks", JSONArray(pl.trackUris)) }).toString())
                .putString(KEY_FAVORITES_JSON, JSONArray(mergedFavorites.toList()).toString())
                .putString(KEY_PLAY_COUNTS_JSON, JSONObject(mergedCounts).toString())
                .putString(KEY_RECENT_URIS_JSON, JSONArray(mergedRecent).toString())
            val tags = JSONObject()
            nextOverrides.forEach { (uri, ov) -> tags.put(uri, JSONObject().put("title", ov.title).put("artist", ov.artist).put("album", ov.album).put("artPath", ov.customArtPath)) }
            require(editor.putString(KEY_TAG_OVERRIDES_JSON, tags.toString()).commit()) { "Unable to save backup" }
        } catch (e: Exception) { created.forEach { it.delete() }; throw e }
        _playlists.value = mergedPlaylists; _favoriteUris.value = mergedFavorites
        _playCounts.value = mergedCounts; _recentTrackUris.value = mergedRecent
        val previousOverrides=_tagOverrides.value
        _tagOverrides.value = nextOverrides
        removeObsoleteCovers(previousOverrides,nextOverrides)
        root.optJSONObject("audioSettings")?.let { a ->
            update { it.copy(eqEnabled = a.optBoolean("eqEnabled", it.eqEnabled),
                highResolutionOutput = a.optBoolean("highResolution",false),
                eqBandLevelsMb = a.optJSONArray("eqBands")?.let { arr -> (0 until minOf(arr.length(), 16)).map { i -> arr.optInt(i).coerceIn(-1500,1500) } } ?: it.eqBandLevelsMb,
                bassBoostStrength = a.optInt("bass", it.bassBoostStrength).coerceIn(0,1000),
                playbackSpeed = a.optDouble("speed", 1.0).takeIf(Double::isFinite)?.toFloat()?.coerceIn(0.5f,2f) ?: 1f,
                deckVisualMode = runCatching { DeckVisualMode.valueOf(a.optString("visual")) }.getOrDefault(it.deckVisualMode)) }
        }

        return BackupImportResult(
            playlistCount = mergedPlaylists.size,
            favoriteCount = mergedFavorites.size,
            playCountEntries = mergedCounts.size,
            recentCount = mergedRecent.size
        )
    }

    companion object {
        private const val MAX_RECENT_TRACKS = 60
        private const val PREFS_NAME = "walkman_prefs"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_EQ_PRESET = "eq_preset"
        private const val KEY_EQ_BANDS = "eq_bands"
        private const val KEY_BASS_BOOST = "bass_boost"
        private const val KEY_PLAYBACK_SPEED = "playback_speed"
        private const val KEY_SHUFFLE = "shuffle"
        private const val KEY_REPEAT_MODE = "repeat_mode"
        private const val KEY_POCKET_LOCK = "pocket_lock"
        private const val KEY_AUTO_POCKET_PROX = "auto_pocket_prox"
        private const val KEY_VOL_DOUBLE_TAP = "vol_double_tap"
        private const val KEY_VOL_LONG_PRESS_MS = "vol_long_press_ms"
        private const val KEY_COMMUTE_MODE = "commute_mode"
        private const val KEY_AUTO_PLAY_BT = "auto_play_bt"
        private const val KEY_ASSIST_ACTION = "assist_action"
        private const val KEY_DOWNLOAD_ENGINE = "download_engine"
        private const val KEY_SAF_TREE_URI = "saf_tree_uri"
        private const val KEY_SAVE_TO_SD = "save_to_sd"
        private const val KEY_TEMPO_MODE = "tempo_mode"
        private const val KEY_SORT_BY = "library_sort_by"
        private const val KEY_SORT_ASC = "library_sort_asc"
        private const val KEY_CUSTOM_LOCKSCREEN = "custom_lockscreen"
        private const val KEY_VISUAL_MODE = "deck_visual_mode"
        private const val KEY_LAST_URI = "last_uri"
        private const val KEY_LAST_POS = "last_pos"
        private const val KEY_PLAYLISTS_JSON = "playlists_json"
        private const val KEY_PLAY_COUNTS_JSON = "play_counts_json"
        private const val KEY_FAVORITES_JSON = "favorites_json"
        private const val KEY_RECENT_URIS_JSON = "recent_uris_json"
        private const val KEY_TAG_OVERRIDES_JSON = "tag_overrides_json"
        private const val KEY_TEMPO_PREFIX = "tempo_v1_"

        fun applyTagOverridesToList(
            tracks: List<AudioTrack>,
            overrides: Map<String, TrackTagOverride>
        ): List<AudioTrack> {
            if (overrides.isEmpty()) return tracks
            return tracks.map { t ->
                val ov = overrides[t.uriString] ?: return@map t
                val resolvedArtUri = ov.customArtPath
                    ?.takeIf { java.io.File(it).exists() }
                    ?.let { android.net.Uri.fromFile(java.io.File(it)).toString() }
                    ?: t.albumArtUriString
                t.copy(
                    title = ov.title ?: t.title,
                    artist = ov.artist ?: t.artist,
                    album = ov.album ?: t.album,
                    albumArtUriString = resolvedArtUri
                )
            }
        }

        fun mergePlaylists(existing: List<UserPlaylist>, incoming: List<UserPlaylist>): List<UserPlaylist> {
            val result = ArrayList<UserPlaylist>()
            val used = HashSet<String>()
            fun unique(pl: UserPlaylist): UserPlaylist {
                val id = pl.id.takeIf { it.isNotBlank() && used.add(it) } ?: java.util.UUID.randomUUID().toString().also(used::add)
                return pl.copy(id = id, trackUris = pl.trackUris.distinct())
            }
            existing.forEach { result += unique(it) }
            incoming.forEach { inc ->
                val byId = result.indexOfFirst { it.id == inc.id && it.name.equals(inc.name, true) }
                val sameNames = result.indices.filter { result[it].name.equals(inc.name, true) }
                val index = if (byId >= 0) byId else sameNames.singleOrNull() ?: -1
                if (index >= 0) result[index] = result[index].copy(trackUris = (result[index].trackUris + inc.trackUris).distinct())
                else result += unique(inc)
            }
            return result
        }

        fun mergePlayCounts(existing: Map<String, Int>, incoming: Map<String, Int>): Map<String, Int> {
            val merged = existing.toMutableMap()
            incoming.forEach { (uri, count) ->
                merged[uri] = maxOf(merged[uri] ?: 0, count)
            }
            return merged
        }

        fun mergeRecentTracks(existing: List<String>, incoming: List<String>): List<String> {
            return (existing + incoming).distinct().take(MAX_RECENT_TRACKS)
        }
    }
}
