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

internal enum class YouTubeTrackVerdict {
    VERIFIED_CATALOGUE_SONG,
    AMBIGUOUS,
    REJECTED_VIDEO
}

private val explicitVideoTypes = setOf(
    "MUSIC_VIDEO_TYPE_OMV",
    "MUSIC_VIDEO_TYPE_UGC",
    "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC",
    "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"
)

internal fun classifyYouTubeTrack(row: JSONObject, track: MusicTrack): YouTubeTrackVerdict {
    val type = youtubeMusicVideoType(row)
    if (type == YOUTUBE_AUDIO_TRACK) return YouTubeTrackVerdict.VERIFIED_CATALOGUE_SONG
    if (type in explicitVideoTypes) return YouTubeTrackVerdict.REJECTED_VIDEO
    if (type.isNotBlank() && type != YOUTUBE_AUDIO_TRACK) return YouTubeTrackVerdict.REJECTED_VIDEO
    // Type missing: check strong catalogue-song signals (verified album credits or verified YTM artist credits + square lh3 artwork).
    if (hasYouTubeAlbumCredits(track)) return YouTubeTrackVerdict.VERIFIED_CATALOGUE_SONG
    val hasSquareCover = track.coverUrl.contains("lh3.googleusercontent.com", ignoreCase = true)
    val hasVerifiedArtistCredit = track.artistCredits.any { it.verified }
    if (hasSquareCover && hasVerifiedArtistCredit && track.durationMs > 0L) {
        return YouTubeTrackVerdict.AMBIGUOUS
    }
    // Plain i.ytimg.com 16:9 thumbnail with no ATV type and no album credits is typically a video upload;
    // mark ambiguous only if it has verified artist credits, otherwise reject.
    return if (hasVerifiedArtistCredit) YouTubeTrackVerdict.AMBIGUOUS else YouTubeTrackVerdict.REJECTED_VIDEO
}

/** A title, channel and duration are also present on ordinary YouTube videos. */
internal fun isYouTubeCatalogueSong(row: JSONObject, track: MusicTrack): Boolean =
    classifyYouTubeTrack(row, track) == YouTubeTrackVerdict.VERIFIED_CATALOGUE_SONG
