package com.walkman.offline.data

import android.net.Uri

enum class TempoTier(val label: String) {
    CALM("Calm"),
    GROOVE("Groove"),
    ENERGETIC("Peak")
}

data class AudioTrack(
    val id: Long,
    val uriString: String,
    val filePath: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtUriString: String?,
    val folderPath: String,
    val folderName: String,
    val storageVolume: String,
    val durationMs: Long,
    val formatLabel: String,
    val sizeBytes: Long,
    val lastModifiedSec: Long,
    val energyScore: Float? = null,
    val estimatedBpm: Int? = null,
    val tempoTier: TempoTier? = null,
    val addedAtSec: Long = lastModifiedSec
) {
    val uri: Uri get() = Uri.parse(uriString)
    val albumArtUri: Uri? get() = albumArtUriString?.let { Uri.parse(it) }
}

data class StorageVolumeInfo(
    val label: String,
    val path: String,
    val isRemovable: Boolean,
    val freeBytes: Long,
    val totalBytes: Long
)

data class UserPlaylist(
    val id: String,
    val name: String,
    val trackUris: List<String>
)
