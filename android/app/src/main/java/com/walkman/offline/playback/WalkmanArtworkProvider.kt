package com.walkman.offline.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import net.oxog.phonebox.deskpanel.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * Read-only ContentProvider + memory-bounded bitmap loader for album cover art:
 * - Caches UI thumbnails in a 10 MB LruCache using RGB_565 (50% lower bitmap RAM).
 * - Decodes albumArtUri streams via two-pass InputStream bounds check (zero full-file ByteArray bloat).
 * - Caps disk artwork_cache at 60 files / 12 MB for Android Lockscreen & Media3 Notifications.
 */
class WalkmanArtworkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("Read-only artwork provider")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only artwork provider")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException("Read-only artwork provider")

    @Synchronized
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if(mode != "r") throw SecurityException("Read-only artwork")
        val ctx=context ?: throw FileNotFoundException()
        val token=uri.lastPathSegment.orEmpty()
        if(uri.pathSegments.size!=2 || uri.pathSegments.first()!="cover" || !token.matches(Regex("[a-f0-9]{64}")) || uri.query!=null)
            throw FileNotFoundException("Unknown artwork ID")
        val dir=File(ctx.cacheDir,CACHE_DIR_NAME).apply { mkdirs() }
        val cached=File(dir,"$token.jpg")
        if(!cached.exists() || cached.length()==0L) {
            val sources=synchronized(sourceRegistry) { sourceRegistry[token] } ?: throw FileNotFoundException("Artwork is no longer available")
            val temporary=File.createTempFile("cover-",".tmp",dir)
            try {
                if(!writeArtworkJpegToFile(ctx,sources.first,sources.second,temporary)) throw FileNotFoundException("No cover for this track")
                if(!temporary.renameTo(cached)) throw FileNotFoundException("Unable to cache cover")
                pruneCacheIfNeeded(dir,60,12L*1024*1024)
            } finally { temporary.delete() }
        }
        return ParcelFileDescriptor.open(cached,ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun writeArtworkJpegToFile(ctx: Context, trackUri: Uri?, artUri: Uri?, outFile: File): Boolean {
        val bitmap = decodeUncachedBitmap(ctx, trackUri, artUri, maxDim = 480) ?: return false
        return try {
            outFile.outputStream().buffered().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)
            }
            outFile.length() > 0L
        } finally {
            bitmap.recycle()
        }
    }

    private fun pruneCacheIfNeeded(dir: File, maxFiles: Int, maxTotalBytes: Long) {
        val files = dir.listFiles()?.filter { it.extension=="jpg" }?.toMutableList() ?: return
        files.sortBy { it.lastModified() }
        var totalSize = files.sumOf { it.length() }
        while (files.size > maxFiles || totalSize > maxTotalBytes) {
            val oldest = files.removeFirstOrNull() ?: break
            totalSize -= oldest.length()
            oldest.delete()
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val sourceRegistry = object : LinkedHashMap<String, Pair<Uri?,Uri?>>(128,0.75f,true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Uri?,Uri?>>?): Boolean = size>20_000
        }
        private const val CACHE_DIR_NAME = "artwork_cache"
        private const val CUSTOM_COVERS_DIR = "custom_covers"
        private const val PARAM_TRACK = "track"
        private const val PARAM_ART = "art"
        const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.artwork"

        private val memoryCache = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
        }

        fun clearMemoryCache() {
            memoryCache.evictAll()
        }

        /**
         * Saves a user-picked offline cover image into private filesDir/custom_covers/<sha256>.jpg
         * downsampled to 512px JPEG and evicts any stale cached artwork for that track.
         */
        fun saveCustomCoverFromUri(context: Context, trackUri: String, imageUri: Uri): String? {
            val decoded = decodeSampledFromContentUri(context, imageUri, maxDim = 512) ?: return null
            return try {
                val dir = File(context.filesDir, CUSTOM_COVERS_DIR).apply { mkdirs() }
                val hash = MessageDigest.getInstance("SHA-256")
                    .digest(trackUri.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val outFile = File(dir, "$hash-${java.util.UUID.randomUUID()}.jpg")
                outFile.outputStream().use { stream ->
                    decoded.compress(Bitmap.CompressFormat.JPEG, 88, stream)
                }
                memoryCache.evictAll()
                runCatching {
                    File(context.cacheDir, CACHE_DIR_NAME).listFiles()?.forEach { it.delete() }
                }
                outFile.absolutePath
            } catch (_: Throwable) {
                null
            } finally {
                decoded.recycle()
            }
        }

        fun buildArtworkUri(trackUri: Uri?, albumArtUri: Uri?): Uri? {
            val track=trackUri?.takeIf { it.scheme in setOf("file","content") && it.authority!=AUTHORITY }
            val art=albumArtUri?.takeIf { it.scheme in setOf("file","content") && it.authority!=AUTHORITY }
            if(track==null && art==null) return null
            val key="$track|$art"
            val token=MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
            synchronized(sourceRegistry) { sourceRegistry[token]=track to art }
            return Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("cover").appendPath(token).build()
        }

        /**
         * Returns cached cover bitmap (or decodes using RGB_565 up to maxDim and stores in 10 MB LruCache).
         */
        fun loadTrackBitmap(
            context: Context,
            trackUri: Uri?,
            albumArtUri: Uri?,
            maxDim: Int = 384
        ): Bitmap? {
            val cacheKey = "${trackUri?.toString().orEmpty()}|${albumArtUri?.toString().orEmpty()}|$maxDim"
            memoryCache.get(cacheKey)?.let { cached ->
                if (!cached.isRecycled) return cached
            }
            val decoded = decodeUncachedBitmap(context, trackUri, albumArtUri, maxDim) ?: return null
            memoryCache.put(cacheKey, decoded)
            return decoded
        }

        private fun decodeUncachedBitmap(
            context: Context,
            trackUri: Uri?,
            albumArtUri: Uri?,
            maxDim: Int
        ): Bitmap? {
            if (albumArtUri != null && albumArtUri.scheme == "file") {
                val path = albumArtUri.path
                if (!path.isNullOrBlank() && path.contains(CUSTOM_COVERS_DIR)) {
                    val file = File(path)
                    if (file.exists() && file.canRead()) {
                        decodeSampledFromContentUri(context, albumArtUri, maxDim)?.let { return it }
                    }
                }
            }
            if (trackUri != null) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, trackUri)
                    val embedded = retriever.embeddedPicture
                    if (embedded != null && embedded.isNotEmpty()) {
                        decodeSampledBytes(embedded, maxDim)?.let { return it }
                    }
                } catch (_: Throwable) {
                    // Fall through to albumArtUri fallback
                } finally {
                    runCatching { retriever.release() }
                }
            }

            if (albumArtUri != null) {
                return decodeSampledFromContentUri(context, albumArtUri, maxDim)
            }
            return null
        }

        private fun decodeSampledFromContentUri(context: Context, uri: Uri, maxDim: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }.getOrNull()
        }

        private fun decodeSampledBytes(bytes: ByteArray, maxDim: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
            return BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            )
        }

        private fun computeSampleSize(width: Int, height: Int, maxDim: Int): Int {
            var sampleSize = 1
            while ((width / sampleSize) > maxDim * 2 || (height / sampleSize) > maxDim * 2) {
                sampleSize *= 2
            }
            return sampleSize
        }
    }
}
