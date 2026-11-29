package com.example.data.remote

import com.example.data.model.MusicTrack
import org.json.JSONObject

internal const val YOUTUBE_AUDIO_TRACK = "MUSIC_VIDEO_TYPE_ATV"

internal fun youtubeMusicVideoType(row: JSONObject): String {
    fun type(endpoint: JSONObject?): String? = endpoint?.optJSONObject("watchEndpoint")
        ?.optJSONObject("watchEndpointMusicSupportedConfigs")?.optJSONObject("watchEndpointMusicConfig")
        ?.optString("musicVideoType")?.takeIf(String::isNotBlank)
    return row.optString("musicVideoType").takeIf(String::isNotBlank)
        ?: row.optJSONObject("playlistItemData")?.optString("musicVideoType")?.takeIf(String::isNotBlank)
        ?: type(row.optJSONObject("navigationEndpoint"))
        ?: type(row.optJSONObject("onTap"))
        ?: type(row.optJSONObject("overlay")?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")?.optJSONObject("musicPlayButtonRenderer")?.optJSONObject("playNavigationEndpoint"))
        ?: type(row.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint"))
        ?: type(row.optJSONArray("flexColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint"))
        ?: ""
}

internal fun hasYouTubeAlbumCredits(track: MusicTrack): Boolean =
    track.primaryArtists.isNotEmpty() && track.album.isNotBlank() &&
        track.album.lowercase(java.util.Locale.ROOT) !in setOf("unknown", "single", "youtube music", "youtube playlist", "online stream")

/** A title, channel and duration are also present on ordinary YouTube videos. */
internal fun isYouTubeCatalogueSong(row: JSONObject, track: MusicTrack): Boolean =
    when (youtubeMusicVideoType(row)) {
        YOUTUBE_AUDIO_TRACK -> true
        "" -> hasYouTubeAlbumCredits(track)
        else -> false
    }
