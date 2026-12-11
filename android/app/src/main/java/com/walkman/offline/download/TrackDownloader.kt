package com.walkman.offline.download

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.URLUtil
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.walkman.offline.data.DownloadEngine
import com.walkman.offline.data.WalkmanPreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class DownloadStatus { QUEUED, DOWNLOADING, COMPLETED, FAILED, CANCELLED, PAUSED }

data class DownloadTaskItem(
    val id: String, val url: String, val fileName: String, val engine: DownloadEngine,
    val progressPercent: Int = 0, val downloadedBytes: Long = 0L, val totalBytes: Long = -1L,
    val status: DownloadStatus = DownloadStatus.QUEUED, val statusMessage: String = "Queued",
    val batchId: String = "", val managerId: Long = 0L
)

/** Persistent transfers. Destination writes only ever read a complete, validated staging file. */
class TrackDownloader(private val context: Context, private val preferences: WalkmanPreferences) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val calls = ConcurrentHashMap<String, okhttp3.Call>()
    private val permits = Semaphore(2)
    private val storeLock = Any()
    private val stageDir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir, "transfers").apply { mkdirs() }
    private val taskFile = android.util.AtomicFile(File(context.filesDir, "downloads_v2.json"))
    private val client = OkHttpClient.Builder().connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS).callTimeout(60, TimeUnit.MINUTES)
        .followRedirects(true).followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            check(chain.request().url.isHttps) { "Only secure HTTPS downloads are supported" }
            chain.proceed(chain.request())
        }.build()
    private val _tasks = MutableStateFlow(load())
    val tasks: StateFlow<List<DownloadTaskItem>> = _tasks.asStateFlow()
    private val _downloadBatchCompletePrompt = MutableStateFlow(false)
    val downloadBatchCompletePrompt: StateFlow<Boolean> = _downloadBatchCompletePrompt.asStateFlow()
    private val _libraryUpdates = MutableSharedFlow<Unit>(extraBufferCapacity = 32)
    val libraryUpdates = _libraryUpdates.asSharedFlow()

    fun dismissOfflinePrompt() { _downloadBatchCompletePrompt.value = false }
    fun hasPending() = tasks.value.any { it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED) }

    private fun load(): List<DownloadTaskItem> = runCatching {
        val arr = JSONArray(taskFile.openRead().bufferedReader().use { it.readText() })
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val state = DownloadStatus.valueOf(o.getString("status"))
            DownloadTaskItem(o.getString("id"), o.getString("url"), o.getString("name"), DownloadEngine.valueOf(o.getString("engine")),
                status = if (state == DownloadStatus.DOWNLOADING) DownloadStatus.PAUSED else state,
                statusMessage = if (state in setOf(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED)) "Interrupted — ready to resume" else o.optString("message"),
                batchId = o.optString("batch"), managerId = o.optLong("manager"))
        }
    }.getOrDefault(emptyList())

    private fun persist() = synchronized(storeLock) {
        val arr = JSONArray(tasks.value.map { t -> JSONObject().put("id",t.id).put("url",t.url).put("name",t.fileName)
            .put("engine",t.engine.name).put("status",t.status.name).put("message",t.statusMessage).put("batch",t.batchId).put("manager",t.managerId) })
        val stream = taskFile.startWrite()
        try { stream.write(arr.toString().toByteArray()); taskFile.finishWrite(stream) }
        catch (e: Exception) { taskFile.failWrite(stream); throw e }
    }

    private fun persistSafely() {
        try { persist() } catch (_: Exception) {
            _tasks.update { list -> list.map { if(it.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING))
                it.copy(status=DownloadStatus.PAUSED,statusMessage="Storage is full; free space before resuming") else it } }
            pauseAll()
        }
    }

    private fun update(id: String, change: (DownloadTaskItem) -> DownloadTaskItem) {
        val previous = tasks.value.firstOrNull { it.id == id }
        _tasks.update { list -> list.map { if (it.id == id) change(it) else it } }
        val next = tasks.value.firstOrNull { it.id == id }
        if (previous?.status != next?.status || previous?.managerId != next?.managerId || previous?.fileName != next?.fileName) scope.launch { persistSafely() }
        if (next?.status == DownloadStatus.COMPLETED) {
            val batch = tasks.value.filter { it.batchId == next.batchId }
            if (batch.isNotEmpty() && batch.all { it.status == DownloadStatus.COMPLETED }) _downloadBatchCompletePrompt.value = true
        }
    }

    fun enqueueUrls(rawInput: String, customTitle: String? = null) {
        val urls = rawInput.lineSequence().map(String::trim).filter { it.isNotBlank() && !it.startsWith("#") }.take(200).map(::normalizeDirectUrl).toList()
        val batch = UUID.randomUUID().toString()
        val new = urls.map { url ->
            val title = customTitle?.takeIf { urls.size == 1 && it.isNotBlank() } ?: URLUtil.guessFileName(url,null,null)
            val allowed = isAllowedUrl(url)
            DownloadTaskItem(UUID.randomUUID().toString(),url,sanitizeFileName(title,fallbackExtensionFromUrl(url)),preferences.settings.value.downloadEngine,
                status = if (allowed) DownloadStatus.QUEUED else DownloadStatus.FAILED,
                statusMessage = if (allowed) "Queued" else "Use a direct HTTPS audio link",batchId=batch)
        }
        _tasks.update { new + it.filter { t -> t.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING,DownloadStatus.PAUSED) } + it.filterNot { t -> t.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING,DownloadStatus.PAUSED) }.take(100) }
        scope.launch { persistSafely() }
        if (new.any { it.status == DownloadStatus.QUEUED }) startService()
    }

    fun startService() {
        try { ContextCompat.startForegroundService(context, Intent(context, DownloadTransferService::class.java)) }
        catch (e: Exception) { tasks.value.filter { it.status == DownloadStatus.QUEUED }.forEach { t -> update(t.id) { it.copy(status=DownloadStatus.PAUSED,statusMessage="Open Downloads to resume: ${e.message}") } } }
    }

    fun resumePending() {
        tasks.value.filter { it.status in setOf(DownloadStatus.QUEUED,DownloadStatus.PAUSED,DownloadStatus.DOWNLOADING) }.forEach { task ->
            synchronized(jobs) {
                if (jobs[task.id]?.isActive == true) return@forEach
                jobs[task.id] = scope.launch(start=CoroutineStart.LAZY) {
                    val stage = File(stageDir, task.id + ".part")
                    try {
                        permits.withPermit {
                            update(task.id) { it.copy(status=DownloadStatus.DOWNLOADING,statusMessage="Connecting securely…") }
                            val current = tasks.value.first { it.id == task.id }
                            val source = if (current.engine == DownloadEngine.DOWNLOAD_MANAGER) downloadManaged(current,stage) else downloadHttp(current,stage)
                            ensureActive()
                            require(source.length() > 0L) { "Empty download" }
                            val mime = DownloadFiles.audioMime(source) ?: error("This link did not return a supported audio file")
                            AudioValidator.validate(source)
                            val destination = saveValidated(source, task.fileName, mime)
                            update(task.id) { it.copy(status=DownloadStatus.COMPLETED,progressPercent=100,downloadedBytes=source.length(),totalBytes=source.length(),statusMessage="Saved to $destination") }
                            _libraryUpdates.tryEmit(Unit)
                        }
                    } catch (e: CancellationException) {
                        if (tasks.value.firstOrNull { it.id == task.id }?.status != DownloadStatus.CANCELLED)
                            update(task.id) { it.copy(status=DownloadStatus.PAUSED,statusMessage="Paused — tap Resume") }
                        throw e
                    } catch (e: Exception) {
                        update(task.id) { it.copy(status=DownloadStatus.FAILED,statusMessage=e.message ?: "Download failed") }
                    } finally {
                        calls.remove(task.id)
                        val manager = tasks.value.firstOrNull { it.id == task.id }?.managerId ?: 0L
                        if(manager==0L || tasks.value.firstOrNull { it.id==task.id }?.status!=DownloadStatus.PAUSED) stage.delete()
                        if (manager > 0 && tasks.value.firstOrNull { it.id == task.id }?.status != DownloadStatus.PAUSED)
                            runCatching { (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(manager) }
                        synchronized(jobs) { if (jobs[task.id] === coroutineContext[Job]) jobs.remove(task.id) }
                    }
                }.also { it.start() }
            }
        }
    }

    fun cancel(id: String) {
        update(id) { it.copy(status=DownloadStatus.CANCELLED,statusMessage="Cancelled") }
        calls[id]?.cancel(); jobs[id]?.cancel()
        val manager = tasks.value.firstOrNull { it.id == id }?.managerId ?: 0L
        if (manager > 0) runCatching { (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(manager) }
    }

    fun retry(id: String) {
        update(id) { it.copy(status=DownloadStatus.QUEUED,managerId=0,progressPercent=0,statusMessage="Queued") }
        startService()
    }

    fun pauseAll() { calls.values.forEach(okhttp3.Call::cancel); jobs.values.forEach { it.cancel() } }

    private suspend fun downloadHttp(t: DownloadTaskItem, stage: File): File {
        val transferContext = currentCoroutineContext()
        val call = client.newCall(Request.Builder().url(t.url).header("User-Agent","WalkmanOffline/1.1").build())
        calls[t.id] = call
        call.execute().use { response ->
            require(response.isSuccessful) { "Server returned HTTP ${response.code}" }
            require(response.request.url.isHttps) { "Insecure redirect refused" }
            val body = response.body ?: error("Empty response")
            val total = body.contentLength()
            require(total <= DownloadFiles.MAX_BYTES) { "Track exceeds the 1 GB download limit" }
            require(stageDir.usableSpace > maxOf(total, 16L*1024*1024)) { "Not enough free storage" }
            body.byteStream().use { input -> stage.outputStream().use { output ->
                var last = 0L
                DownloadFiles.copyChecked(input,output,total,{ transferContext.ensureActive() }) { n ->
                    val now=System.currentTimeMillis()
                    if (now-last>400) { last=now; update(t.id) { it.copy(downloadedBytes=n,totalBytes=total,
                        progressPercent=if(total>0) (n*100/total).toInt().coerceIn(0,99) else 0,statusMessage="Downloading · ${n/1024} KB") } }
                }
            } }
        }
        return stage
    }

    private suspend fun downloadManaged(t: DownloadTaskItem, stage: File): File {
        val dm=context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val id=if(t.managerId>0) t.managerId else {
            stage.delete()
            dm.enqueue(DownloadManager.Request(Uri.parse(t.url)).setTitle("Walkman · ${t.fileName}")
                .setDescription("Downloading; Walkman will verify and save the audio")
                .setDestinationUri(Uri.fromFile(stage)).setAllowedOverRoaming(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)).also { id -> update(t.id) { it.copy(managerId=id) } }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                require(c.moveToFirst()) { "Download no longer exists — retry" }
                val state=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val n=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total=c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                require(total<=DownloadFiles.MAX_BYTES && n<=DownloadFiles.MAX_BYTES) { "Track exceeds the download limit" }
                if(state==DownloadManager.STATUS_FAILED) error("System download failed; tap Retry")
                if(state==DownloadManager.STATUS_SUCCESSFUL) return stage
                update(t.id) { it.copy(downloadedBytes=n,totalBytes=total,progressPercent=if(total>0)(n*100/total).toInt().coerceIn(0,99)else 0,
                    statusMessage=if(state==DownloadManager.STATUS_PAUSED) "Waiting for a network connection" else "Downloading · ${n/1024} KB") }
            } ?: error("Download status unavailable")
            delay(1000)
        }
    }

    private suspend fun saveValidated(stage: File, suggested: String, mime: String): String {
        val transferContext = currentCoroutineContext()
        val ext=extensionFromMime(mime) ?: "mp3"
        val name=sanitizeFileName(suggested.substringBeforeLast('.',suggested),ext).substringBeforeLast('.') + ".$ext"
        val settings=preferences.settings.value
        if(settings.saveDownloadsToSdCard && !settings.safMusicTreeUri.isNullOrBlank()) {
            val tree=DocumentFile.fromTreeUri(context,Uri.parse(settings.safMusicTreeUri)) ?: error("Choose the SD folder again")
            require(tree.canWrite()) { "The chosen SD folder is read-only; choose another destination" }
            val doc=tree.createFile(mime, UUID.randomUUID().toString().take(8)+"_"+name) ?: error("Unable to create audio file")
            try {
                val out=context.contentResolver.openOutputStream(doc.uri) ?: error("Unable to open destination")
                out.use { output -> stage.inputStream().use { DownloadFiles.copyChecked(it,output,stage.length(),{ transferContext.ensureActive() }) } }
            } catch(e:Exception) { doc.delete(); throw e }
            return tree.name ?: "Selected music folder"
        }
        val sd=context.getExternalFilesDirs(Environment.DIRECTORY_MUSIC).getOrNull(1)
        if(settings.saveDownloadsToSdCard && sd!=null) {
            val dir=File(sd,"WalkmanDownloads").apply { mkdirs() }
            val file=DownloadFiles.commitFile(stage,dir,name) { transferContext.ensureActive() }
            MediaScannerConnection.scanFile(context,arrayOf(file.path),arrayOf(mime),null)
            return "microSD / WalkmanDownloads"
        }
        if(Build.VERSION.SDK_INT>=29) {
            val resolver=context.contentResolver
            val values=ContentValues().apply { put(MediaStore.Audio.Media.DISPLAY_NAME,name);put(MediaStore.Audio.Media.MIME_TYPE,mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH,"Music/Walkman");put(MediaStore.Audio.Media.IS_MUSIC,1);put(MediaStore.Audio.Media.IS_PENDING,1) }
            val uri=resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,values) ?: error("Unable to create music entry")
            try {
                (resolver.openOutputStream(uri) ?: error("Unable to write music")).use { output -> stage.inputStream().use { DownloadFiles.copyChecked(it,output,stage.length(),{ transferContext.ensureActive() }) } }
                require(resolver.update(uri,ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING,0) },null,null)>0) { "Unable to publish audio file" }
            } catch(e:Exception) { resolver.delete(uri,null,null); throw e }
            return "Music / Walkman"
        }
        val dir=File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir,"Music"),"Walkman").apply { mkdirs() }
        DownloadFiles.commitFile(stage,dir,name) { transferContext.ensureActive() }
        return "Walkman app music"
    }
    companion object {
        fun normalizeDirectUrl(rawInput: String): String {
            var text=rawInput.trim().trim('"','\'','<','>')
            if(text.isBlank()) return ""
            if(!text.contains("://") && text.contains('.')) text="https://$text"
            val url=text.toHttpUrlOrNull() ?: return text
            val segments=url.pathSegments
            if(url.host=="drive.google.com") {
                val id=if(segments.size>=3 && segments[0]=="file" && segments[1]=="d") segments[2] else url.queryParameter("id")
                if(id!=null && id.matches(Regex("[A-Za-z0-9_-]+")))
                    return "https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t"
            }
            if(url.host=="dropbox.com" || url.host.endsWith(".dropbox.com")) return url.newBuilder().setQueryParameter("dl","1").build().toString()
            if(url.host=="github.com" && segments.size>=4 && segments[2]=="blob") {
                val path=segments.toMutableList().apply { removeAt(2) }.joinToString("/")
                return url.newBuilder().host("raw.githubusercontent.com").encodedPath("/$path").build().toString()
            }
            return text
        }

        fun isAllowedUrl(url: String): Boolean = url.toHttpUrlOrNull()?.let { it.isHttps && it.username.isEmpty() && it.password.isEmpty() } == true

        fun fallbackExtensionFromUrl(url: String): String {
            val clean = url.substringBefore('?').substringBefore('#')
            val ext = clean.substringAfterLast('.', "").lowercase()
            return if (ext in setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav")) ext else "mp3"
        }

        private fun extensionFromMime(mime: String): String? = when {
            mime.contains("flac") -> "flac"
            mime.contains("alac") -> "alac"
            mime.contains("aiff") -> "aiff"
            mime.contains("dsd") || mime.contains("dsf") -> "dsf"
            mime.contains("wavpack") -> "wv"
            mime.contains("ape") -> "ape"
            mime.contains("ac3") -> "ac3"
            mime.contains("dts") -> "dts"
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("mp4") || mime.contains("aac") || mime.contains("m4a") -> "m4a"
            mime.contains("ogg") -> "ogg"
            mime.contains("opus") -> "opus"
            mime.contains("wav") -> "wav"
            else -> null
        }

        private fun mimeTypeForExtension(ext: String): String = when (ext.lowercase()) {
            "flac" -> "audio/flac"
            "alac", "m4a", "aac", "m4b" -> "audio/mp4"
            "aiff", "aif", "aifc" -> "audio/aiff"
            "dsf", "dff" -> "audio/dsd"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "mka" -> "audio/x-matroska"
            "ac3" -> "audio/ac3"
            "dts" -> "audio/vnd.dts"
            "wv" -> "audio/x-wavpack"
            "ape" -> "audio/x-ape"
            "wma" -> "audio/x-ms-wma"
            else -> "audio/mpeg"
        }

        /**
         * Strictly strips any path segments or traversal sequences before writing to disk.
         */
        fun sanitizeFileName(rawName: String, fallbackExt: String): String {
            val baseOnly = File(rawName.replace('\\', '/')).name
                .replace("..", "_")
                .replace(Regex("[\\p{Cntrl}<>:\"|?*]"), "_")
                .trim()
                .trimStart('.')
            val candidate = if (baseOnly.isBlank() ||
                baseOnly.equals("download", ignoreCase = true) ||
                baseOnly.equals("download.bin", ignoreCase = true)
            ) {
                "track_${System.currentTimeMillis()}.$fallbackExt"
            } else {
                baseOnly
            }
            val full=if(candidate.contains('.')) candidate else "$candidate.$fallbackExt"
            val suffix=full.substringAfterLast('.',fallbackExt).take(12)
            var stem=full.substringBeforeLast('.').take(512)
            if(stem.lastOrNull()?.isHighSurrogate()==true) stem=stem.dropLast(1)
            while(stem.toByteArray(Charsets.UTF_8).size>180-suffix.length) {
                stem=stem.dropLast(if(stem.length>=2 && stem.last().isLowSurrogate() && stem[stem.lastIndex-1].isHighSurrogate())2 else 1)
            }
            return "$stem.$suffix"
        }
    }
}

class DownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // DownloadManager retains its own transfer. The foreground coordinator (or next app open)
        // reconciles and validates it before any file is published to the user's library.
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
    }
}
