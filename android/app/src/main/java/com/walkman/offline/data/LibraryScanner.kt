package com.walkman.offline.data

import android.content.ContentUris
import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.provider.DocumentsContract
import android.util.AtomicFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LibraryScanner(
    private val context: Context,
    private val preferences: WalkmanPreferences
) {

    private val scanMutex = Mutex()
    private val cacheMutex = Mutex()
    @Volatile private var tracksByPath: Map<String, AudioTrack> = emptyMap()

    fun canReadSharedAudio(): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(context, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun canReadFullStorage(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    private val cacheFile: File
        get() = File(context.filesDir, "walkman_library_cache.json")

    @Volatile
    var cachedTracksSnapshot: List<AudioTrack> = emptyList()
        private set

    suspend fun loadCachedTracks(): List<AudioTrack> = withContext(Dispatchers.IO) {
        if (cachedTracksSnapshot.isNotEmpty()) return@withContext cachedTracksSnapshot
        val f = cacheFile
        if (!f.exists()) return@withContext emptyList()
        val parsed = runCatching {
            val raw = AtomicFile(f).openRead().bufferedReader().use { it.readText() }.trim()
            if (!raw.startsWith("{")) return@runCatching emptyList() // Upgrade stale v1/v2 cache via clean full scan
            val root = JSONObject(raw)
            if (root.optInt("v", 1) != CACHE_SCHEMA_VERSION) return@runCatching emptyList()
            val arr = root.optJSONArray("tracks") ?: return@runCatching emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val energy = if (o.has("energy") && !o.isNull("energy")) o.getDouble("energy").toFloat() else null
                    val bpm = if (o.has("bpm") && !o.isNull("bpm")) o.getInt("bpm") else null
                    add(
                        AudioTrack(
                            id = o.getLong("id"),
                            uriString = o.getString("uri"),
                            filePath = o.optString("path", ""),
                            title = o.getString("title"),
                            artist = o.getString("artist"),
                            album = o.getString("album"),
                            albumArtUriString = o.optString("art").takeIf { it.isNotBlank() },
                            folderPath = o.optString("folderPath", ""),
                            folderName = o.optString("folderName", "Music"),
                            storageVolume = o.optString("vol", "Device"),
                            durationMs = o.optLong("dur", 0L),
                            formatLabel = o.optString("fmt", "AUDIO"),
                            sizeBytes = o.optLong("size", 0L),
                            lastModifiedSec = o.optLong("mod", 0L),
                            addedAtSec = o.optLong("added", o.optLong("mod", 0L)),
                            energyScore = energy,
                            estimatedBpm = bpm,
                            tempoTier = energy?.let { TempoTierClassifier.classify(it) }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
        val deduped = parsed.distinctBy { normalizeDedupKey(it.filePath, it.uriString) }
        cachedTracksSnapshot = deduped
        tracksByPath = deduped.associateBy { canonicalizePath(it.filePath).ifBlank { it.filePath } }
        deduped
    }

    suspend fun saveCachedTracks(tracks: List<AudioTrack>) = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
        cachedTracksSnapshot = tracks
        tracksByPath = tracks.associateBy { canonicalizePath(it.filePath).ifBlank { it.filePath } }
        runCatching {
            val arr = JSONArray()
            tracks.forEach { t ->
                val o = JSONObject().apply {
                    put("id", t.id)
                    put("uri", t.uriString)
                    put("path", t.filePath)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("album", t.album)
                    put("art", t.albumArtUriString ?: "")
                    put("folderPath", t.folderPath)
                    put("folderName", t.folderName)
                    put("vol", t.storageVolume)
                    put("dur", t.durationMs)
                    put("fmt", t.formatLabel)
                    put("size", t.sizeBytes)
                    put("mod", t.lastModifiedSec)
                    put("added", t.addedAtSec)
                    if (t.energyScore != null) put("energy", t.energyScore.toDouble())
                    if (t.estimatedBpm != null) put("bpm", t.estimatedBpm)
                }
                arr.put(o)
            }
            val root = JSONObject().apply {
                put("v", CACHE_SCHEMA_VERSION)
                put("tracks", arr)
            }
            val atomic = AtomicFile(cacheFile)
            val stream = atomic.startWrite()
            try { stream.write(root.toString().toByteArray()); atomic.finishWrite(stream) }
            catch (e: Exception) { atomic.failWrite(stream); throw e }
        }
        }
    }

    suspend fun getMediaStoreFingerprint(): String = withContext(Dispatchers.IO) {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATE_MODIFIED)
        var count = 0
        var maxMod = 0L
        runCatching {
            context.contentResolver.query(collection, projection, null, null, null)?.use { c ->
                count = c.count
                val modCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                while (c.moveToNext()) {
                    if (modCol >= 0) {
                        val m = c.getLong(modCol)
                        if (m > maxMod) maxMod = m
                    }
                }
            }
        }
        val managerFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) 1 else 0
        val safFlag = preferences.settings.value.safMusicTreeUri.orEmpty().hashCode()
        "$CACHE_SCHEMA_VERSION:$managerFlag:$safFlag:$count:$maxMod"
    }

    /**
     * Fast combined MediaStore + storage folder mtime signature to detect
     * newly added/deleted/moved local audio files across the entire storage,
     * including `.nomedia` folders and nested directories.
     */
    suspend fun quickLibraryFingerprint(): String = withContext(Dispatchers.IO) {
        val msSig = getMediaStoreFingerprint()
        val volumes = discoverStorageVolumes()
        var maxDirMod = 0L
        var dirCount = 0
        var inspected = 0
        val maxInspected = 200
        for (vol in volumes) {
            val root = File(vol.path)
            if (!root.exists() || !root.canRead()) continue
            val rootMod = root.lastModified()
            if (rootMod > maxDirMod) maxDirMod = rootMod
            val children = root.listFiles() ?: continue
            for (child in children) {
                if (!child.isDirectory) continue
                val nameLower = child.name.lowercase()
                if (isSystemJunkDir(nameLower, child.absolutePath)) continue
                dirCount++
                val m = child.lastModified()
                if (m > maxDirMod) maxDirMod = m
                if (inspected < maxInspected && child.canRead()) {
                    inspected++
                    val subDirs = child.listFiles()
                    if (subDirs != null) {
                        for (sub in subDirs) {
                            if (!sub.isDirectory) continue
                            val subLower = sub.name.lowercase()
                            if (isSystemJunkDir(subLower, sub.absolutePath)) continue
                            dirCount++
                            val sm = sub.lastModified()
                            if (sm > maxDirMod) maxDirMod = sm
                        }
                    }
                }
            }
        }
        "$msSig:$dirCount:$maxDirMod"
    }

    fun discoverStorageVolumes(): List<StorageVolumeInfo> {
        val result = mutableListOf<StorageVolumeInfo>()
        val seenPaths = mutableSetOf<String>()

        fun addVolume(absPath: String, label: String, isRemovable: Boolean) {
            val canonical = canonicalizePath(absPath)
            if (absPath.isBlank() || !seenPaths.add(canonical)) return
            val stat = runCatching { StatFs(absPath) }.getOrNull()
            result.add(
                StorageVolumeInfo(
                    label = label,
                    path = absPath,
                    isRemovable = isRemovable,
                    freeBytes = stat?.availableBytes ?: 0L,
                    totalBytes = stat?.totalBytes ?: 0L
                )
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes?.forEach { vol ->
                val dir = vol.directory ?: return@forEach
                addVolume(
                    absPath = dir.absolutePath,
                    label = vol.getDescription(context) ?: if (vol.isRemovable) "microSD Card" else "Internal Storage",
                    isRemovable = vol.isRemovable
                )
            }
        }

        // Fallback via getExternalFilesDirs for Android 9-10 (Nokia 3.4 ships on Android 10)
        context.getExternalFilesDirs(null).forEachIndexed { index, appDir ->
            if (appDir == null) return@forEachIndexed
            val rootPath = appDir.absolutePath.substringBefore("/Android/data")
            if (rootPath.isNotBlank()) {
                val isRemovable = index > 0 || Environment.isExternalStorageRemovable(appDir)
                addVolume(
                    absPath = rootPath,
                    label = if (isRemovable) "microSD Card" else "Internal Storage",
                    isRemovable = isRemovable
                )
            }
        }

        // Fallback for primary storage & secondary removable/USB OTG mounts under /storage
        runCatching {
            @Suppress("DEPRECATION")
            val primary = Environment.getExternalStorageDirectory()
            if (primary != null && primary.exists() && primary.canRead()) {
                addVolume(primary.absolutePath, "Internal Storage", isRemovable = false)
            }
        }
        runCatching {
            File("/storage").listFiles()?.forEach { dir ->
                if (dir.isDirectory && dir.canRead() &&
                    !dir.name.equals("self", ignoreCase = true) &&
                    !dir.name.equals("emulated", ignoreCase = true)
                ) {
                    addVolume(dir.absolutePath, "External Storage (${dir.name})", isRemovable = true)
                }
            }
        }
        return result
    }

    suspend fun scanAllTracks(safTreeUri: String? = null): List<AudioTrack> = withContext(Dispatchers.IO) {
        scanMutex.withLock {
        coroutineContext.ensureActive()
        val volumes = discoverStorageVolumes()
        val oldByKey = (cachedTracksSnapshot.ifEmpty { loadCachedTracks() }).associateBy { normalizeDedupKey(it.filePath,it.uriString) }
        val aliases = LinkedHashMap<String,String>()
        val tracksByKey = LinkedHashMap<String, AudioTrack>()
        val seenUris = HashSet<String>()
        val indexedPaths = HashSet<String>()

        fun addIfAbsent(track: AudioTrack) {
            val key = normalizeDedupKey(track.filePath, track.uriString)
            if (track.uriString in seenUris) return
            val chosen = tracksByKey[key]
            if (chosen != null && chosen.uriString != track.uriString) aliases[track.uriString] = chosen.uriString
            oldByKey[key]?.let { old -> if(old.uriString != (chosen ?: track).uriString) aliases[old.uriString]=(chosen ?: track).uriString }
            if (chosen == null) {
                tracksByKey[key] = track
                seenUris.add(track.uriString)
                if (track.filePath.isNotBlank()) {
                    indexedPaths.add(track.filePath)
                    indexedPaths.add(track.filePath.lowercase())
                    indexedPaths.add(canonicalizePath(track.filePath))
                }
            }
        }

        if (canReadSharedAudio()) {
            scanMediaStore(volumes).forEach { addIfAbsent(it) }
            scanMediaStoreFiles(volumes, indexedPaths).forEach { addIfAbsent(it) }
        }

        // Scan FULL storage across ALL volumes (Internal Storage, microSD Card, USB/OTG) without folder blacklists
        volumes.forEach { vol ->
            val rootDir = File(vol.path)
            if (rootDir.exists() && rootDir.canRead()) {
                scanDirectoryIterative(rootDir, vol.label, indexedPaths).forEach { addIfAbsent(it) }
            }
        }

        // Also scan app-private Music folders (including removable SD card /Android/data/.../files/Music)
        context.getExternalFilesDirs(Environment.DIRECTORY_MUSIC).forEachIndexed { index, dir ->
            if (dir != null && dir.exists()) {
                val volLabel = if (index > 0 || Environment.isExternalStorageRemovable(dir)) "microSD Card" else "Internal Storage"
                scanDirectoryIterative(dir, volLabel, indexedPaths).forEach { addIfAbsent(it) }
            }
        }

        val privateMusic = File(context.filesDir,"Music")
        if (privateMusic.isDirectory) scanDirectoryIterative(privateMusic,"App storage",indexedPaths).forEach(::addIfAbsent)

        // Scan optional SAF folder on microSD / custom directory if user selected one
        if (!safTreeUri.isNullOrBlank()) {
            runCatching {
                val tree = DocumentFile.fromTreeUri(context, Uri.parse(safTreeUri))
                if (tree != null && tree.exists()) {
                    scanDocumentTree(tree, "microSD (SAF)").forEach { addIfAbsent(it) }
                }
            }
        }

        val sorted = tracksByKey.values.sortedWith(
            compareBy<AudioTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.album }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        )
        coroutineContext.ensureActive()
        preferences.migrateSourceAliases(aliases)
        saveCachedTracks(sorted)
        sorted
        }
    }

    private fun scanMediaStore(volumes: List<StorageVolumeInfo>): List<AudioTrack> {
        val tracks = mutableListOf<AudioTrack>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.IS_MUSIC
        )

        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"
        context.contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val displayCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val modCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val addedCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val isMusicCol = cursor.getColumnIndex(MediaStore.Audio.Media.IS_MUSIC)

            val albumArtBase = Uri.parse("content://media/external/audio/albumart")

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val filePath = cursor.getString(dataCol) ?: ""
                val displayName = if (displayCol >= 0) cursor.getString(displayCol) ?: "" else ""
                val durationMs = cursor.getLong(durCol)
                val isMusic = if (isMusicCol >= 0) cursor.getInt(isMusicCol) == 1 else true

                val extFromPath = filePath.substringAfterLast('.', "").uppercase()
                val ext = extFromPath.ifBlank { displayName.substringAfterLast('.', "").uppercase() }
                val mime = cursor.getString(mimeCol) ?: ""
                if (!shouldIncludeTrackPath(filePath, ext, mime, isMusic, durationMs)) continue

                val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                val albumId = cursor.getLong(albumIdCol)
                val albumArtUri = if (albumId > 0) ContentUris.withAppendedId(albumArtBase, albumId) else null
                val folderFile = if (filePath.isNotBlank()) File(filePath).parentFile else null
                val folderPath = folderFile?.absolutePath ?: "/Unknown"
                val folderName = folderFile?.name ?: "Music"
                val volumeLabel = resolveVolumeLabel(filePath, volumes)
                val sizeBytes = cursor.getLong(sizeCol)
                val modSec = cursor.getLong(modCol)
                val cachedTempo = preferences.getCachedTempo("${uri}|$sizeBytes|$modSec")

                tracks.add(
                    AudioTrack(
                        id = id,
                        uriString = uri.toString(),
                        filePath = filePath,
                        title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() }
                            ?: File(filePath).nameWithoutExtension.ifBlank {
                                displayName.substringBeforeLast('.').ifBlank { "Track $id" }
                            },
                        artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                            ?: "Unknown Artist",
                        album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                            ?: folderName,
                        albumArtUriString = albumArtUri?.toString(),
                        folderPath = folderPath,
                        folderName = folderName,
                        storageVolume = volumeLabel,
                        durationMs = durationMs,
                        formatLabel = formatBadge(ext, mime),
                        sizeBytes = sizeBytes,
                        lastModifiedSec = modSec,
                        addedAtSec = if (addedCol >= 0) cursor.getLong(addedCol) else modSec,
                        energyScore = cachedTempo?.energyScore,
                        estimatedBpm = cachedTempo?.estimatedBpm,
                        tempoTier = cachedTempo?.let { TempoTierClassifier.classify(it.energyScore) }
                    )
                )
            }
        }
        return tracks
    }

    /**
     * Queries MediaStore.Files for audio extensions OS MediaScanner failed to classify as MediaStore.Audio
     * (e.g. DSF, DFF, AIFF, WavPack, APE, TTA, Opus, MKA, ALAC).
     */
    private fun scanMediaStoreFiles(
        volumes: List<StorageVolumeInfo>,
        alreadyIndexedPaths: Set<String>
    ): List<AudioTrack> {
        val tracks = mutableListOf<AudioTrack>()
        val filesUri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} != ? AND ${MediaStore.Files.FileColumns.MEDIA_TYPE} != ?"
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        runCatching {
            context.contentResolver.query(filesUri, projection, selection, selectionArgs, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val displayCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val modCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val filePath = if (dataCol >= 0) cursor.getString(dataCol) ?: "" else ""
                    if (filePath.isNotBlank() && (
                            filePath in alreadyIndexedPaths ||
                            filePath.lowercase() in alreadyIndexedPaths ||
                            canonicalizePath(filePath) in alreadyIndexedPaths
                        )
                    ) {
                        continue
                    }
                    val displayName = if (displayCol >= 0) cursor.getString(displayCol) ?: "" else ""
                    val ext = filePath.substringAfterLast('.', "")
                        .ifBlank { displayName.substringAfterLast('.', "") }
                        .uppercase()
                    if (ext !in SUPPORTED_EXTENSIONS) continue

                    val sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    if (sizeBytes in 1L..1024L) continue
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""
                    if (!shouldIncludeTrackPath(filePath, ext, mime, isMusic = false, durationMs = 0L)) continue

                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(filesUri, id)
                    val fileObj = if (filePath.isNotBlank()) File(filePath) else null
                    val usableUri = if (fileObj != null && fileObj.canRead()) Uri.fromFile(fileObj) else contentUri
                    val folderFile = fileObj?.parentFile
                    val folderPath = folderFile?.absolutePath ?: "/Device"
                    val folderName = folderFile?.name ?: "Music"
                    val modSec = if (modCol >= 0) cursor.getLong(modCol) else 0L
                    val title = fileObj?.nameWithoutExtension
                        ?: displayName.substringBeforeLast('.').ifBlank { "Track $id" }

                    tracks.add(
                        AudioTrack(
                            id = id,
                            uriString = usableUri.toString(),
                            filePath = filePath,
                            title = title,
                            artist = "Unknown Artist",
                            album = folderName,
                            albumArtUriString = null,
                            folderPath = folderPath,
                            folderName = folderName,
                            storageVolume = resolveVolumeLabel(filePath, volumes),
                            durationMs = 0L,
                            formatLabel = formatBadge(ext, mime),
                            sizeBytes = sizeBytes,
                            lastModifiedSec = modSec, addedAtSec = preferences.firstSeen(usableUri.toString())
                        )
                    )
                }
            }
        }
        return tracks
    }

    private suspend fun scanDirectoryIterative(
        rootDir: File,
        volumeLabel: String,
        alreadyIndexedPaths: Set<String>
    ): List<AudioTrack> {
        val result = mutableListOf<AudioTrack>()
        val queue = ArrayDeque<File>()
        val seenDirs = HashSet<String>()
        queue.add(rootDir)

        while (queue.isNotEmpty()) {
            coroutineContext.ensureActive()
            val dir = queue.removeFirst()
            val canonical = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            if (!seenDirs.add(canonical)) continue
            val files = dir.listFiles() ?: continue

            for (file in files) {
                coroutineContext.ensureActive()
                val name = file.name
                val nameLower = name.lowercase()
                if (file.isDirectory) {
                    if (!isSystemJunkDir(nameLower, file.absolutePath)) {
                        queue.addLast(file)
                    }
                } else if (
                    !name.startsWith("._") &&
                    !name.startsWith(".trashed-", ignoreCase = true) &&
                    !name.startsWith(".pending-", ignoreCase = true) &&
                    file.extension.uppercase() in SUPPORTED_EXTENSIONS &&
                    file.length() > 1024L &&
                    shouldIncludeTrackPath(file.path, file.extension, "", false, 0)
                ) {
                    val absPath = file.absolutePath
                    if (absPath in alreadyIndexedPaths ||
                        absPath.lowercase() in alreadyIndexedPaths ||
                        canonicalizePath(absPath) in alreadyIndexedPaths
                    ) continue
                    result.add(buildFileTrack(file, volumeLabel))
                }
            }
        }
        return result
    }

    private fun buildFileTrack(file: File, volumeLabel: String): AudioTrack {
        val absPath = file.absolutePath
        val uri = Uri.fromFile(file)
        val modSec = file.lastModified() / 1000L
        val cached = tracksByPath[canonicalizePath(absPath)] ?: tracksByPath[absPath]
        if (cached != null && cached.sizeBytes == file.length() && cached.lastModifiedSec == modSec) return cached
        val meta = extractBasicMetadata(absPath)
        val cachedTempo = preferences.getCachedTempo("${uri}|${file.length()}|$modSec")
        return AudioTrack(
            id = absPath.hashCode().toLong(),
            uriString = uri.toString(),
            filePath = absPath,
            title = meta.title ?: file.nameWithoutExtension,
            artist = meta.artist ?: "Unknown Artist",
            album = meta.album ?: (file.parentFile?.name ?: "Walkman"),
            albumArtUriString = null,
            folderPath = file.parentFile?.absolutePath ?: "/Music",
            folderName = file.parentFile?.name ?: "Walkman",
            storageVolume = volumeLabel,
            durationMs = meta.durationMs,
            formatLabel = formatBadge(file.extension.uppercase(), ""),
            sizeBytes = file.length(),
            lastModifiedSec = modSec,
            addedAtSec = preferences.firstSeen(uri.toString()),
            energyScore = cachedTempo?.energyScore,
            estimatedBpm = cachedTempo?.estimatedBpm,
            tempoTier = cachedTempo?.let { TempoTierClassifier.classify(it.energyScore) }
        )
    }

    private suspend fun scanDocumentTree(rootDir: DocumentFile, volumeLabel: String): List<AudioTrack> {
        val result = mutableListOf<AudioTrack>()
        val queue = ArrayDeque<DocumentFile>()
        queue.add(rootDir)
        val seen = HashSet<String>()
        while (queue.isNotEmpty()) {
            coroutineContext.ensureActive()
            val dir = queue.removeFirst()
            if (!seen.add(dir.uri.toString())) continue
            for (doc in dir.listFiles()) {
                if (doc.isDirectory) {
                    queue.addLast(doc)
                } else {
                    val name = doc.name ?: continue
                    val ext = name.substringAfterLast('.', "").uppercase()
                    if (ext in SUPPORTED_EXTENSIONS) {
                        val uri = doc.uri
                        val size = doc.length()
                        val mod = doc.lastModified() / 1000L
                        val cachedTempo = preferences.getCachedTempo("${uri}|$size|$mod")
                        result.add(
                            AudioTrack(
                                id = uri.toString().hashCode().toLong(),
                                uriString = uri.toString(),
                                filePath = documentFilePath(uri) ?: uri.toString(),
                                title = name.substringBeforeLast('.'),
                                artist = "microSD Library",
                                album = dir.name ?: "microSD",
                                albumArtUriString = null,
                                folderPath = dir.uri.toString(),
                                folderName = dir.name ?: "microSD",
                                storageVolume = volumeLabel,
                                durationMs = 0L,
                                formatLabel = formatBadge(ext, doc.type ?: ""),
                                sizeBytes = size,
                                lastModifiedSec = mod,
                                addedAtSec = preferences.firstSeen(uri.toString()),
                                energyScore = cachedTempo?.energyScore,
                                estimatedBpm = cachedTempo?.estimatedBpm,
                                tempoTier = cachedTempo?.let { TempoTierClassifier.classify(it.energyScore) }
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    private data class BasicMeta(val title: String?, val artist: String?, val album: String?, val durationMs: Long)

    private fun extractBasicMetadata(path: String): BasicMeta {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            BasicMeta(
                title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            )
        } catch (_: Exception) {
            BasicMeta(null, null, null, 0L)
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun resolveVolumeLabel(filePath: String, volumes: List<StorageVolumeInfo>): String {
        val matched = volumes.firstOrNull { filePath.startsWith(it.path) }
        return when {
            matched != null -> if (matched.isRemovable) "microSD Card" else "Internal Storage"
            filePath.contains("/storage/emulated/", ignoreCase = true) -> "Internal Storage"
            filePath.startsWith("/storage/") -> "microSD Card"
            else -> "Device Storage"
        }
    }

    private fun documentFilePath(uri: Uri): String? = runCatching {
        if (uri.authority != "com.android.externalstorage.documents") return@runCatching null
        val id = DocumentsContract.getDocumentId(uri)
        val volume = id.substringBefore(':')
        val relative = id.substringAfter(':', "")
        val root = if (volume.equals("primary", true)) Environment.getExternalStorageDirectory() else File("/storage/$volume")
        val file = File(root, relative).canonicalFile
        file.path.takeIf { it.startsWith(root.canonicalPath + "/") }
    }.getOrNull()

    private fun formatBadge(ext: String, mime: String): String {
        return when {
            ext == "FLAC" || mime.contains("flac", ignoreCase = true) -> "FLAC"
            ext == "ALAC" || mime.contains("alac", ignoreCase = true) -> "ALAC"
            ext == "AIFF" || ext == "AIF" || ext == "AIFC" -> "AIFF"
            ext == "DSF" || ext == "DFF" -> "DSD"
            ext == "WAV" || mime.contains("wav", ignoreCase = true) -> "WAV"
            ext == "WV" -> "WAVPACK"
            ext == "APE" -> "APE"
            ext == "TTA" -> "TTA"
            ext == "OGG" || ext == "OGA" || ext == "OPUS" -> ext
            ext == "M4A" || ext == "AAC" || ext == "M4B" -> if (ext == "M4A") "M4A/AAC" else ext
            ext == "MKA" || ext == "WEBA" -> ext
            ext == "EAC3" || ext == "EC3" -> "E-AC3"
            ext == "AC3" || ext == "DTS" || ext == "THD" || ext == "MLP" -> ext
            ext == "MP3" || mime.contains("mpeg", ignoreCase = true) -> "MP3"
            ext.isNotBlank() -> ext
            else -> "AUDIO"
        }
    }

    companion object {
        const val CACHE_SCHEMA_VERSION = 5

        val SUPPORTED_EXTENSIONS = setOf(
            "FLAC", "MP3", "M4A", "AAC", "OGG", "OGA", "OPUS", "WAV",
            "AIFF", "AIF", "AIFC", "ALAC", "DSF", "DFF", "WV", "APE", "TTA",
            "WMA", "MKA", "WEBA", "AC3", "EC3", "EAC3", "DTS", "THD", "MLP",
            "MP2", "MP4", "M4B", "3GP", "AMR", "AWB", "SPX", "CAF", "MPC"
        )

        private val JUNK_DIR_NAMES = setOf(
            "lost.dir", "system volume information", "android_secure",
            ".thumbnails", ".trash", ".trashed", ".cache", ".android_secure",
            ".git", ".gradle", ".tmp", ".recycle"
        )

        internal fun isSystemJunkDir(nameLower: String, fullPath: String): Boolean {
            if (nameLower in JUNK_DIR_NAMES || nameLower.startsWith(".trash")) return true
            val normalized = fullPath.replace('\\', '/').lowercase(java.util.Locale.ROOT)
            return normalized.endsWith("/android/data") ||
                normalized.endsWith("/android/obb") ||
                normalized.endsWith("/android/.trash") ||
                normalized.contains("/android/data/") ||
                normalized.contains("/android/obb/") ||
                normalized.contains("/.thumbnails/")
        }

        internal fun canonicalizePath(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isBlank() || trimmed.startsWith("content://")) return trimmed
            val normalizedPrefix = when {
                trimmed.startsWith("/sdcard/", ignoreCase = true) ->
                    "/storage/emulated/0/" + trimmed.substring("/sdcard/".length)
                trimmed.equals("/sdcard", ignoreCase = true) -> "/storage/emulated/0"
                trimmed.startsWith("/mnt/user/0/emulated/0/", ignoreCase = true) ->
                    "/storage/emulated/0/" + trimmed.substring("/mnt/user/0/emulated/0/".length)
                else -> trimmed
            }
            val file = File(normalizedPrefix)
            val resolved = if (file.exists()) runCatching { file.canonicalPath }.getOrElse { normalizedPrefix } else normalizedPrefix
            return resolved.lowercase(java.util.Locale.ROOT)
        }

        fun normalizeDedupKey(filePath: String, uriString: String): String {
            if (filePath.startsWith("content://")) return filePath.trim()
            val canonical = canonicalizePath(filePath)
            return canonical.ifBlank { uriString.trim() }
        }

        fun shouldIncludeTrackPath(
            filePath: String,
            ext: String,
            mime: String,
            isMusic: Boolean,
            durationMs: Long
        ): Boolean {
            val normalized = filePath.replace('\\', '/').lowercase(java.util.Locale.ROOT)
            val fileName = normalized.substringAfterLast('/')
            if (fileName.startsWith("._") || fileName.startsWith(".trashed-") || fileName.startsWith(".pending-")) {
                return false
            }
            val isExcludedSystemOrSandbox =
                normalized.startsWith("/system/") ||
                normalized.startsWith("/product/") ||
                normalized.startsWith("/vendor/") ||
                normalized.startsWith("/apex/") ||
                normalized.contains("/android/data/") ||
                normalized.contains("/android/obb/") ||
                normalized.contains("/.thumbnails/") ||
                normalized.contains("/.trash/") ||
                normalized.contains("/whatsapp stickers/")

            if (isExcludedSystemOrSandbox) return false
            if (durationMs in 1L..999L && !isMusic) return false

            val isSupportedMime = mime.startsWith("audio/", ignoreCase = true) ||
                mime.equals("application/ogg", ignoreCase = true) ||
                mime.equals("application/flac", ignoreCase = true) ||
                mime.equals("application/x-flac", ignoreCase = true) ||
                mime.equals("application/x-matroska", ignoreCase = true)
            return ext.uppercase() in SUPPORTED_EXTENSIONS || isSupportedMime
        }
    }
}

object TempoTierClassifier {
    fun classify(energyScore: Float): TempoTier {
        return when {
            energyScore < 0.36f -> TempoTier.CALM
            energyScore < 0.68f -> TempoTier.GROOVE
            else -> TempoTier.ENERGETIC
        }
    }
}
