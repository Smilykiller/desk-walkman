package com.walkman.offline.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

data class LyricLine(
    val timeMs: Long, // -1L for unsynced plain lyrics
    val text: String
)

data class TrackLyrics(
    val lines: List<LyricLine>,
    val isSynced: Boolean,
    val sourceLabel: String // ".LRC File", "Embedded Tag", etc.
)

object LyricsRepository {

    private val LRC_TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private const val LYRICS_CACHE_MAX = 32

    private data class CachedEntry(val lyrics: TrackLyrics?)

    private val lyricsCacheLock = Any()
    private val lyricsCache = object : LinkedHashMap<String, CachedEntry>(LYRICS_CACHE_MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean {
            return size > LYRICS_CACHE_MAX
        }
    }

    suspend fun loadLyricsForTrack(
        context: Context,
        track: AudioTrack?
    ): TrackLyrics? = withContext(Dispatchers.IO) {
        if (track == null) return@withContext null
        val sidecar = File(track.filePath).let { File(it.parentFile, "${it.nameWithoutExtension}.lrc") }
        val cacheKey = "${track.uriString}|${track.lastModifiedSec}|${track.sizeBytes}|${sidecar.lastModified()}|${sidecar.length()}"
        synchronized(lyricsCacheLock) {
            lyricsCache[cacheKey]?.let { return@withContext it.lyrics }
        }

        val resolved = try { resolveLyricsUncached(context, track) } catch (_: Exception) { null }
        synchronized(lyricsCacheLock) {
            lyricsCache[cacheKey] = CachedEntry(resolved)
        }
        resolved
    }

    private fun resolveLyricsUncached(context: Context, track: AudioTrack): TrackLyrics? {
        // 1. Check sibling .lrc file alongside audio path cleanly
        if (track.filePath.isNotBlank() && !track.filePath.startsWith("content://")) {
            val audioFile = File(track.filePath)
            val parent = audioFile.parentFile
            val stem = audioFile.nameWithoutExtension
            if (parent != null && parent.exists()) {
                val exact = File(parent, "$stem.lrc")
                val candidate = if (exact.exists() && exact.canRead()) {
                    exact
                } else {
                    parent.listFiles()?.firstOrNull { f ->
                        f.isFile && f.extension.equals("lrc", ignoreCase = true) &&
                            f.nameWithoutExtension.equals(stem, ignoreCase = true)
                    }
                }
                if (candidate != null && candidate.length() in 1L..512_000L) {
                    val raw = runCatching { candidate.readText(Charsets.UTF_8) }.getOrNull()
                    val parsed = raw?.let { parseLyricsText(it, ".LRC File") }
                    if (parsed != null) return parsed
                }
            }
        }

        // 2. Check embedded ID3v2 USLT / FLAC Vorbis LYRICS without external libs
        val embeddedText = extractEmbeddedLyrics(context, track.uri, track.filePath)
        if (!embeddedText.isNullOrBlank()) {
            return parseLyricsText(embeddedText, "Embedded Lyrics")
        }

        return null
    }

    /** Pure JVM-testable parser supporting [mm:ss.xx] / [mm:ss.xxx] synced LRC and plain lyrics. */
    fun parseLyricsText(rawText: String, sourceLabel: String = ".LRC File"): TrackLyrics? {
        if (rawText.isBlank()) return null
        val syncedLines = mutableListOf<LyricLine>()
        val plainLines = mutableListOf<LyricLine>()

        rawText.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEach

            val matches = LRC_TIMESTAMP_REGEX.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                val lyricBody = LRC_TIMESTAMP_REGEX.replace(trimmed, "").trim()
                if (lyricBody.isNotEmpty()) {
                    matches.forEach { m ->
                        val min = m.groupValues[1].toLongOrNull() ?: 0L
                        val sec = m.groupValues[2].toLongOrNull() ?: 0L
                        val fracStr = m.groupValues[3]
                        val msPart = when (fracStr.length) {
                            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                            3 -> fracStr.toLongOrNull() ?: 0L
                            else -> 0L
                        }
                        val totalMs = min * 60_000L + sec * 1000L + msPart
                        syncedLines.add(LyricLine(timeMs = totalMs, text = lyricBody))
                    }
                }
            } else if (!trimmed.startsWith("[")) {
                plainLines.add(LyricLine(timeMs = -1L, text = trimmed))
            }
        }

        return when {
            syncedLines.isNotEmpty() -> TrackLyrics(
                lines = syncedLines.sortedBy { it.timeMs },
                isSynced = true,
                sourceLabel = sourceLabel
            )
            plainLines.isNotEmpty() -> TrackLyrics(
                lines = plainLines,
                isSynced = false,
                sourceLabel = sourceLabel
            )
            else -> null
        }
    }

    /** O(log L) binary search returning the rightmost lyric line active at [positionMs]. */
    fun findActiveLineIndex(lyrics: TrackLyrics, positionMs: Long): Int {
        if (!lyrics.isSynced || lyrics.lines.isEmpty()) return -1
        val lines = lyrics.lines
        var low = 0
        var high = lines.lastIndex
        var ans = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return ans
    }

    private fun extractEmbeddedLyrics(context: Context, uri: Uri, filePath: String): String? {
        val header = readHeadBytes(context, uri, filePath, maxBytes = 262_144) ?: return null
        if (header.size < 10) return null

        // ID3v2 (MP3 / WAV / etc.)
        if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
            parseId3Uslt(header)?.let { return it }
        }

        // FLAC VORBIS_COMMENT metadata block
        if (header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() && header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()) {
            parseFlacVorbisLyrics(header)?.let { return it }
        }

        return null
    }

    private fun readHeadBytes(context: Context, uri: Uri, filePath: String, maxBytes: Int): ByteArray? {
        val stream = runCatching {
            if (filePath.isNotBlank() && !filePath.startsWith("content://")) {
                val f = File(filePath)
                if (f.exists() && f.canRead()) f.inputStream() else null
            } else {
                null
            } ?: context.contentResolver.openInputStream(uri)
        }.getOrNull() ?: return null

        return runCatching {
            stream.use { input ->
                val sniff = ByteArray(10)
                var sniffRead = 0
                while (sniffRead < 10) {
                    val r = input.read(sniff, sniffRead, 10 - sniffRead)
                    if (r <= 0) break
                    sniffRead += r
                }
                if (sniffRead < 10) return@use null

                val isId3 = sniff[0] == 'I'.code.toByte() && sniff[1] == 'D'.code.toByte() && sniff[2] == '3'.code.toByte()
                val isFlac = sniff[0] == 'f'.code.toByte() && sniff[1] == 'L'.code.toByte() && sniff[2] == 'a'.code.toByte() && sniff[3] == 'C'.code.toByte()
                if (!isId3 && !isFlac) return@use null

                val targetTotal = if (isId3) {
                    val tagSize = ((sniff[6].toInt() and 0x7F) shl 21) or
                        ((sniff[7].toInt() and 0x7F) shl 14) or
                        ((sniff[8].toInt() and 0x7F) shl 7) or
                        (sniff[9].toInt() and 0x7F)
                    (10L + tagSize.toLong()).coerceIn(10L, maxBytes.toLong()).toInt()
                } else {
                    maxBytes
                }

                val out = ByteArray(targetTotal)
                System.arraycopy(sniff, 0, out, 0, 10)
                var offset = 10
                while (offset < targetTotal) {
                    val read = input.read(out, offset, targetTotal - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == targetTotal) out else out.copyOf(offset)
            }
        }.getOrNull()
    }

    private fun parseId3Uslt(bytes: ByteArray): String? {
        val major = bytes[3].toInt() and 0xFF
        if (major !in 3..4) return null
        val tagSize = ((bytes[6].toInt() and 0x7F) shl 21) or
            ((bytes[7].toInt() and 0x7F) shl 14) or
            ((bytes[8].toInt() and 0x7F) shl 7) or
            (bytes[9].toInt() and 0x7F)
        val limit = minOf(bytes.size, 10 + tagSize)
        var pos = 10
        while (pos + 10 <= limit) {
            val id = String(bytes, pos, 4, Charsets.ISO_8859_1)
            if (id.all { it == '\u0000' }) break
            val frameSize = if (major == 4) {
                ((bytes[pos + 4].toInt() and 0x7F) shl 21) or
                    ((bytes[pos + 5].toInt() and 0x7F) shl 14) or
                    ((bytes[pos + 6].toInt() and 0x7F) shl 7) or
                    (bytes[pos + 7].toInt() and 0x7F)
            } else {
                ((bytes[pos + 4].toInt() and 0xFF) shl 24) or
                    ((bytes[pos + 5].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 6].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 7].toInt() and 0xFF)
            }
            if (frameSize <= 0 || frameSize > limit - pos - 10) break
            if (id == "USLT" && frameSize > 5) {
                val payloadStart = pos + 10
                val encodingByte = bytes[payloadStart].toInt() and 0xFF
                val charset = id3Charset(encodingByte)
                val textStart = skipTerminatedDescriptor(bytes, payloadStart + 4, payloadStart + frameSize, encodingByte)
                if (textStart < payloadStart + frameSize) {
                    val decoded = String(bytes, textStart, payloadStart + frameSize - textStart, charset)
                        .trim('\u0000', '\r', '\n', ' ')
                    if (decoded.isNotBlank()) return decoded
                }
            }
            pos += 10 + frameSize
        }
        return null
    }

    private fun id3Charset(encoding: Int): Charset = when (encoding) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    private fun skipTerminatedDescriptor(bytes: ByteArray, start: Int, end: Int, encoding: Int): Int {
        var i = start
        val twoByte = encoding == 1 || encoding == 2
        while (i < end) {
            if (twoByte) {
                if (i + 1 < end && bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) return i + 2
                i += 2
            } else {
                if (bytes[i] == 0.toByte()) return i + 1
                i++
            }
        }
        return end
    }

    private fun parseFlacVorbisLyrics(bytes: ByteArray): String? {
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val headerByte = bytes[pos].toInt() and 0xFF
            val isLast = (headerByte and 0x80) != 0
            val blockType = headerByte and 0x7F
            val len = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (len < 0 || pos + len > bytes.size) break
            if (blockType == 4) {
                var p = pos
                if (p + 4 > pos + len) break
                val vendorLen = leInt(bytes, p)
                if (vendorLen < 0 || vendorLen > pos + len - p - 4) return null
                p += 4 + vendorLen
                if (p + 4 > pos + len) break
                val commentCount = leInt(bytes, p)
                if (commentCount < 0 || commentCount > 4096) return null
                p += 4
                for (i in 0 until commentCount.coerceAtMost(256)) {
                    if (p + 4 > pos + len) break
                    val itemLen = leInt(bytes, p)
                    p += 4
                    if (itemLen <= 0 || itemLen > pos + len - p) break
                    val entry = String(bytes, p, itemLen, Charsets.UTF_8)
                    val eqIdx = entry.indexOf('=')
                    if (eqIdx > 0) {
                        val key = entry.substring(0, eqIdx).uppercase()
                        if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "SYNCEDLYRICS") {
                            val value = entry.substring(eqIdx + 1).trim()
                            if (value.isNotBlank()) return value
                        }
                    }
                    p += itemLen
                }
            }
            pos += len
            if (isLast) break
        }
        return null
    }

    private fun leInt(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
}
