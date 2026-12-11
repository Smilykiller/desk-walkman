package com.walkman.offline.download

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** File operations are independent of Android so failure paths can be regression tested. */
object DownloadFiles {
    const val MAX_BYTES = 1024L * 1024 * 1024

    fun copyChecked(input: InputStream, output: OutputStream, expected: Long = -1L,
                    checkCancelled: () -> Unit = {}, progress: (Long) -> Unit = {}): Long {
        require(expected <= MAX_BYTES) { "Track exceeds the 1 GB download limit" }
        val buffer = ByteArray(32 * 1024)
        var count = 0L
        while (true) {
            checkCancelled()
            val read = input.read(buffer)
            if (read == -1) break
            if (read == 0) continue
            count += read
            if (count > MAX_BYTES) throw IOException("Track exceeds the 1 GB download limit")
            output.write(buffer, 0, read)
            progress(count)
        }
        checkCancelled()
        if (expected >= 0L && count != expected) throw IOException("Incomplete download ($count of $expected bytes)")
        output.flush()
        return count
    }

    fun commitFile(stage: File, directory: File, suggested: String, checkCancelled: () -> Unit = {}): File {
        require(directory.isDirectory || directory.mkdirs()) { "Destination is unavailable" }
        require(directory.usableSpace > stage.length()) { "Not enough destination storage" }
        val stem = suggested.substringBeforeLast('.').take(100)
        val ext = suggested.substringAfterLast('.', "mp3")
        var n = 0
        var target: File
        do { target = File(directory, if (n++ == 0) "$stem.$ext" else "$stem ($n).$ext") } while (!target.createNewFile())
        val pending = File.createTempFile(".walkman-", ".pending", directory)
        try {
            stage.inputStream().use { input -> pending.outputStream().use { output -> copyChecked(input,output,stage.length(),checkCancelled) } }
            checkCancelled()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                try { Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING) }
                catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(pending.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING) }
            } else {
                if (target.exists()) target.delete()
                if (!pending.renameTo(target)) {
                    pending.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                    pending.delete()
                }
            }
            return target
        } catch (e: Exception) { target.delete(); throw e }
        finally { pending.delete() }
    }

    fun audioMime(file: File): String? {
        val b = file.inputStream().use { input -> ByteArray(512).let { h -> val n=input.read(h); if(n>0) h.copyOf(n) else byteArrayOf() } }
        if (b.size < 4) return null
        val text = b.toString(Charsets.ISO_8859_1)
        val prefix = text.trimStart().lowercase()
        if (prefix.startsWith("<") || prefix.startsWith("{") || prefix.startsWith("[")) return null
        return when {
            text.startsWith("fLaC") -> "audio/flac"
            text.startsWith("ID3") -> "audio/mpeg"
            text.startsWith("OggS") -> if(text.contains("OpusHead")) "audio/opus" else "audio/ogg"
            b.size>=12 && text.startsWith("RIFF") && text.substring(8).startsWith("WAVE") -> "audio/wav"
            b.size>=12 && text.startsWith("FORM") && (text.substring(8).startsWith("AIFF") || text.substring(8).startsWith("AIFC")) -> "audio/aiff"
            text.startsWith("DSD ") -> "audio/dsd"
            text.startsWith("wvpk") -> "audio/x-wavpack"
            text.startsWith("MAC ") -> "audio/x-ape"
            b.size >= 12 && text.substring(4).startsWith("ftyp") -> "audio/mp4"
            (b[0].toInt() and 255)==255 && (b[1].toInt() and 246)==240 -> "audio/aac"
            (b[0].toInt() and 255)==255 && (b[1].toInt() and 224)==224 -> "audio/mpeg"
            else -> null
        }
    }
}
