package com.walkman.offline.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.walkman.offline.data.AudioTrack
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object PlaybackItems {
    const val SOURCE = "walkman.source"
    private const val ART = "walkman.originalArt"
    fun source(item: MediaItem): String = item.mediaMetadata.extras?.getString(SOURCE)
        ?: item.localConfiguration?.uri?.toString() ?: item.mediaId

    fun create(track: AudioTrack, entryId: String = "wm:" + UUID.randomUUID()): MediaItem = MediaItem.Builder()
        .setMediaId(entryId).setUri(track.uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album)
            .setIsBrowsable(false).setIsPlayable(true)
            .setArtworkUri(WalkmanArtworkProvider.buildArtworkUri(track.uri,track.albumArtUri))
            .setExtras(Bundle().apply { putString(SOURCE,track.uriString); putString(ART,track.albumArtUriString) }).build()).build()

    fun encode(items: List<MediaItem>): String = JSONArray(items.map { item ->
        JSONObject().put("entry",item.mediaId).put("uri",source(item)).put("title",item.mediaMetadata.title)
            .put("artist",item.mediaMetadata.artist).put("album",item.mediaMetadata.albumTitle)
            .put("art",item.mediaMetadata.extras?.getString(ART))
    }).toString()

    fun decode(json: String): List<MediaItem> {
        require(json.length <= 16*1024*1024)
        val arr=JSONArray(json)
        require(arr.length()<=50_000)
        val seen=HashSet<String>()
        return (0 until arr.length()).mapNotNull { i ->
            val o=arr.getJSONObject(i); val uri=Uri.parse(o.getString("uri"))
            if(uri.scheme !in setOf("file","content")) return@mapNotNull null
            val id=o.optString("entry").takeIf { it.isNotBlank() && seen.add(it) } ?: "wm:"+UUID.randomUUID()
            val art=o.optString("art").takeIf { it.isNotBlank() }
            MediaItem.Builder().setMediaId(id).setUri(uri).setMediaMetadata(MediaMetadata.Builder()
                .setTitle(o.optString("title")).setArtist(o.optString("artist")).setAlbumTitle(o.optString("album"))
                .setIsBrowsable(false).setIsPlayable(true)
                .setArtworkUri(WalkmanArtworkProvider.buildArtworkUri(uri,art?.let(Uri::parse)))
                .setExtras(Bundle().apply { putString(SOURCE,uri.toString());putString(ART,art) }).build()).build()
        }
    }
}
