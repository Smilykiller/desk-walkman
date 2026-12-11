package com.walkman.offline.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryScannerTest {

    @Test
    fun shouldIncludeAudioAcrossAllUserStorageFolders() {
        val folders = listOf(
            "/storage/emulated/0/Music/song.mp3",
            "/storage/emulated/0/Download/mix.flac",
            "/storage/emulated/0/Documents/Audio/lecture.m4a",
            "/storage/emulated/0/Ringtones/theme.mp3",
            "/storage/emulated/0/Alarms/morning.ogg",
            "/storage/emulated/0/Notifications/chime.wav",
            "/storage/emulated/0/Movies/soundtrack.opus",
            "/storage/emulated/0/Recordings/voice.aac",
            "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio/note.opus",
            "/storage/1234-5678/Tracks/lossless.dsf"
        )
        for (path in folders) {
            val ext = path.substringAfterLast('.')
            assertTrue("Expected $path to be included", LibraryScanner.shouldIncludeTrackPath(path, ext, "", false, 0L))
        }
    }

    @Test
    fun shouldExcludeSystemJunkAndAppleDoubleFiles() {
        val excluded = listOf(
            "/storage/emulated/0/Music/._Song.mp3",
            "/storage/emulated/0/Music/.trashed-1700000-Song.mp3",
            "/storage/emulated/0/Music/.pending-1700000-Song.mp3",
            "/storage/emulated/0/Android/data/com.example/files/bgm.mp3",
            "/storage/emulated/0/Android/obb/com.example/audio.ogg",
            "/storage/emulated/0/Pictures/.thumbnails/clip.mp3",
            "/system/media/audio/ui/Effect_Tick.ogg"
        )
        for (path in excluded) {
            val ext = path.substringAfterLast('.')
            assertFalse("Expected $path to be excluded", LibraryScanner.shouldIncludeTrackPath(path, ext, "", false, 0L))
        }
    }

    @Test
    fun normalizeDedupKeyUnifiesSdcardAndEmulatedCaseVariants() {
        val k1 = LibraryScanner.normalizeDedupKey("/storage/emulated/0/Music/Song.MP3", "content://media/external/audio/media/1")
        val k2 = LibraryScanner.normalizeDedupKey("/sdcard/Music/song.mp3", "file:///sdcard/Music/song.mp3")
        val k3 = LibraryScanner.normalizeDedupKey("/mnt/user/0/emulated/0/music/SONG.mp3", "content://media/external/audio/media/2")
        assertEquals(k1, k2)
        assertEquals(k1, k3)
    }

    @Test
    fun isSystemJunkDirAllowsUserMediaFoldersButSkipsSandboxes() {
        assertFalse(LibraryScanner.isSystemJunkDir("download", "/storage/emulated/0/Download"))
        assertFalse(LibraryScanner.isSystemJunkDir("media", "/storage/emulated/0/Android/media"))
        assertFalse(LibraryScanner.isSystemJunkDir("ringtones", "/storage/emulated/0/Ringtones"))
        assertFalse(LibraryScanner.isSystemJunkDir("android", "/storage/emulated/0/Android"))

        assertTrue(LibraryScanner.isSystemJunkDir("data", "/storage/emulated/0/Android/data"))
        assertTrue(LibraryScanner.isSystemJunkDir("obb", "/storage/emulated/0/Android/obb"))
        assertTrue(LibraryScanner.isSystemJunkDir(".thumbnails", "/storage/emulated/0/DCIM/.thumbnails"))
        assertTrue(LibraryScanner.isSystemJunkDir(".trash-1000", "/storage/emulated/0/.Trash-1000"))
    }
}
