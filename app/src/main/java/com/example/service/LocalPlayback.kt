package com.example.service

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import com.example.data.model.MusicTrack
import java.io.IOException

internal class LocalRecordingUnavailable : IOException("This local file is unavailable. Check storage access or rescan your library.")

internal fun localRecordingReference(id: String): Uri = Uri.Builder().scheme("wavtape-local")
    .authority("recording").appendPath(id).build()

internal fun catalogRecordingReference(id: String): Uri = Uri.Builder().scheme("wavtape-catalog")
    .authority("recording").appendPath(id).build()

internal fun withLocalRecording(item: MediaItem, track: MusicTrack): MediaItem {
    check(item.mediaId == track.id)
    val uri = Uri.parse(track.audioUrl)
    check(uri.scheme == "content" || uri.scheme == "file")
    val metadata = item.mediaMetadata
    return item.buildUpon().setUri(uri).setMimeType(null)
        .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(uri).build())
        .setMediaMetadata(metadata.buildUpon().setTitle(track.title).setArtist(track.artist)
            .setAlbumTitle(track.album).setArtworkUri(track.coverUrl.takeIf(String::isNotBlank)?.let(Uri::parse))
            .setExtras(Bundle(metadata.extras ?: Bundle()).apply {
                putString("media_source", "LOCAL")
                putInt("bitrate", track.bitrateKbps)
                putLong("duration", track.durationMs)
                putString("qualityBadge", track.qualityBadge)
                putBoolean("isLossless", track.isLossless)
            }).build()).build()
}

internal fun MediaItem.localRecordingTrack(): MusicTrack {
    val metadata = mediaMetadata
    val extras = metadata.extras
    return MusicTrack(mediaId, metadata.title?.toString().orEmpty(), metadata.artist?.toString().orEmpty(),
        metadata.albumTitle?.toString().orEmpty(), extras?.getLong("duration") ?: 0L,
        metadata.artworkUri?.toString().orEmpty(), localConfiguration?.uri?.toString().orEmpty(),
        isLiked = extras?.getBoolean("isLiked") == true,
        source = "LOCAL", playlistEntryId = extras?.getLong("playlist_entry_id") ?: 0L)
}
