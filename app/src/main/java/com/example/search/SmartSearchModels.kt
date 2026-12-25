package com.example.search

import androidx.compose.runtime.Immutable
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogNames
import com.example.data.repository.CatalogPlaylist
import com.example.data.repository.CatalogProvider

object SearchCategories {
    const val ALL = "All"
    const val TRACKS = "Tracks"
    const val ARTISTS = "Artists"
    const val ALBUMS = "Albums"
    const val PLAYLISTS = "Playlists"
    const val VERSIONS = "Versions"
    internal const val MAX_RESULTS_PER_CATEGORY = 30
    internal const val MAX_RESULT_PAGES = 4

    val ORDERED: List<String> = listOf(ALL, TRACKS, ARTISTS, ALBUMS, PLAYLISTS, VERSIONS)

    fun isTrackBearing(category: String): Boolean =
        category == ALL || category == TRACKS || category == VERSIONS
}

internal fun CatalogArtist.isYouTubeSearchArtist(): Boolean =
    com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(this)

@Immutable
data class SearchTextSuggestion(
    val text: String,
    val isRecent: Boolean = false
)

enum class SearchMediaKind {
    TRACK,
    ARTIST,
    ALBUM,
    PLAYLIST
}

@Immutable
data class SearchLiveMediaItem(
    val key: String,
    val kind: SearchMediaKind,
    val title: String,
    val subtitle: String,
    val artworkUrl: String = "",
    val track: MusicTrack? = null,
    val destination: CatalogDestination? = null
)

@Immutable
data class SearchSuggestionsSnapshot(
    val query: String = "",
    val textSuggestions: List<SearchTextSuggestion> = emptyList(),
    val mediaSuggestions: List<SearchLiveMediaItem> = emptyList(),
    val fromFallback: Boolean = false,
    val isComplete: Boolean = false
)

@Immutable
data class SearchPersonalizationProfile(
    val favoriteTrackIds: Set<String> = emptySet(),
    val recentTrackIds: Set<String> = emptySet(),
    val favoriteArtists: Map<String, Float> = emptyMap(),
    val recentArtists: Map<String, Float> = emptyMap()
) {
    val isEmpty: Boolean
        get() = favoriteTrackIds.isEmpty() && recentTrackIds.isEmpty() &&
            favoriteArtists.isEmpty() && recentArtists.isEmpty()

    companion object {
        val EMPTY = SearchPersonalizationProfile()
    }
}

data class SearchContextKey(
    val normalizedQuery: String,
    val category: String,
    val language: String,
    val region: String,
    val accountIdentity: String,
    val configKey: String
) {
    companion object {
        fun of(
            query: String,
            category: String,
            language: String,
            region: String,
            accountIdentity: String,
            configKey: String
        ): SearchContextKey = SearchContextKey(
            normalizedQuery = CatalogNames.normalize(query),
            category = category,
            language = language.trim().lowercase().ifBlank { "en" },
            region = region.trim().uppercase().ifBlank { "US" },
            accountIdentity = accountIdentity.ifBlank { "anonymous" },
            configKey = configKey
        )
    }
}

internal fun searchTrackKey(id: String, source: String): String {
    val provider = searchTrackProvider(id, source)
    return "song:$provider:$id"
}

internal fun searchTrackProvider(id: String, source: String): String {
    if (id.startsWith("addon_") && ':' in id) return id.substringBefore(':')
    return when (val name = source.trim().uppercase(java.util.Locale.ROOT)) {
        "YOUTUBE MUSIC", "YOUTUBE_MUSIC", "YOUTUBE" -> "YOUTUBE_MUSIC"
        "JIOSAAVN", "JIO SAAVN" -> "JIOSAAVN"
        "INTERNET ARCHIVE", "INTERNET_ARCHIVE" -> "INTERNET_ARCHIVE"
        else -> name.ifBlank { RecentTrackProvider.of(id, source).name }
    }
}

internal fun MusicTrack.searchKey(): String = searchTrackKey(id, source)

internal fun CatalogDestination.searchKey(): String = when (this) {
    is CatalogDestination.Album -> "album:${album.provider}:${album.id}"
    is CatalogDestination.Artist -> {
        val canonical = com.example.data.repository.CanonicalArtistIdentity.canonicalize(artist)
        if (canonical.verified && com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(canonical.id)) {
            "artist:YOUTUBE_MUSIC:${canonical.id}"
        } else {
            "artist:YOUTUBE_MUSIC:${CatalogNames.normalize(canonical.name)}"
        }
    }
    is CatalogDestination.Playlist -> "playlist:${playlist.provider}:${playlist.id}"
    else -> key
}

enum class RecentSearchEntryType {
    QUERY,
    TRACK,
    ALBUM,
    ARTIST,
    PLAYLIST
}

internal enum class RecentTrackProvider {
    YOUTUBE_MUSIC, JIOSAAVN, STREAMING_ADDON, INTERNET_ARCHIVE, OTHER;

    companion object {
        fun of(id: String, source: String) = when {
            id.startsWith("addon_") -> STREAMING_ADDON
            id.startsWith("ia_") || source.equals("INTERNET_ARCHIVE", true) -> INTERNET_ARCHIVE
            id.startsWith("yt_") -> YOUTUBE_MUSIC
            id.startsWith("online_") && source.equals("JIOSAAVN", true) -> JIOSAAVN
            else -> OTHER
        }
    }
}

@Immutable
data class RecentSearchEntry(
    val id: String,
    val type: RecentSearchEntryType,
    val query: String,
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String = "",
    val entityId: String = "",
    val provider: CatalogProvider? = CatalogProvider.YOUTUBE_MUSIC,
    val browseParams: String? = null,
    val countryCode: String = "US",
    val languageCode: String = "en",
    val artistName: String = "",
    val albumName: String = "",
    val durationMs: Long = 0L,
    val source: String = "YouTube Music",
    val timestampMs: Long = 0L,
    val recording: MusicTrack? = null
) {
    internal val trackProvider get() = RecentTrackProvider.of(entityId, source)

    fun dedupKey(): String = when (type) {
        RecentSearchEntryType.QUERY -> "q:${CatalogNames.normalize(query).ifBlank { query.trim().lowercase() }}"
        RecentSearchEntryType.TRACK -> searchTrackKey(entityId.trim().ifBlank { CatalogNames.normalize(title) }, source)
        RecentSearchEntryType.ARTIST -> {
            val canonicalId = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(entityId.trim())
            "${type.name}:$provider:${canonicalId.ifBlank { CatalogNames.normalize(title) }}"
        }
        else -> "${type.name}:$provider:${entityId.trim().ifBlank { CatalogNames.normalize(title) }}"
    }

    /**
     * Checks whether two recent-search entries represent the same user-facing item,
     * preventing duplicates when the same track, artist, album, or playlist is returned
     * with a different browse/release ID or across YouTube Music and JioSaavn.
     * Streaming addons remain distinct from catalog providers.
     */
    internal fun isSameRecentEntity(other: RecentSearchEntry): Boolean {
        if (type != other.type) return false
        if (dedupKey() == other.dedupKey()) return true
        val normTitle = CatalogNames.normalize(title)
        val otherNormTitle = CatalogNames.normalize(other.title)
        if (normTitle.isBlank() || normTitle != otherNormTitle) return false
        return when (type) {
            RecentSearchEntryType.QUERY -> false
            RecentSearchEntryType.ARTIST -> true
            RecentSearchEntryType.ALBUM -> {
                val normArtist = CatalogNames.normalize(artistName)
                val otherNormArtist = CatalogNames.normalize(other.artistName)
                normArtist.isBlank() || otherNormArtist.isBlank() || normArtist == otherNormArtist
            }
            RecentSearchEntryType.PLAYLIST -> {
                provider == other.provider || entityId.isBlank() || other.entityId.isBlank()
            }
            RecentSearchEntryType.TRACK -> {
                val p1 = trackProvider
                val p2 = other.trackProvider
                val mainstream1 = p1 == RecentTrackProvider.YOUTUBE_MUSIC || p1 == RecentTrackProvider.JIOSAAVN
                val mainstream2 = p2 == RecentTrackProvider.YOUTUBE_MUSIC || p2 == RecentTrackProvider.JIOSAAVN
                if (!mainstream1 || !mainstream2) return false
                val normArtist = CatalogNames.normalize(artistName)
                val otherNormArtist = CatalogNames.normalize(other.artistName)
                normArtist == otherNormArtist
            }
        }
    }

    /** Keep the newest entry while preserving verified metadata/artwork from an earlier match. */
    internal fun mergeWithPrevious(previous: RecentSearchEntry): RecentSearchEntry {
        val keepArtistId = type == RecentSearchEntryType.ARTIST && entityId.isBlank() && previous.entityId.isNotBlank()
        val mergedEntityId = if (keepArtistId) previous.entityId else entityId
        return copy(
            entityId = mergedEntityId,
            provider = if (keepArtistId) previous.provider else provider,
            artworkUrl = artworkUrl.ifBlank { previous.artworkUrl },
            artistName = artistName.ifBlank { previous.artistName },
            albumName = albumName.ifBlank { previous.albumName },
            subtitle = subtitle.ifBlank { previous.subtitle },
            durationMs = if (durationMs > 0L) durationMs else previous.durationMs
        )
    }

    fun toTrackOrNull(): MusicTrack? = recording?.takeIf {
        type == RecentSearchEntryType.TRACK && entityId.isNotBlank() && it.id == entityId &&
            it.searchKey() == searchTrackKey(entityId, source)
    }

    fun toDestinationOrNull(): CatalogDestination? = when (type) {
        RecentSearchEntryType.ALBUM -> CatalogDestination.Album(
            CatalogAlbum(
                id = entityId,
                title = title,
                artists = artistName.takeIf { it.isNotBlank() }?.let { listOf(CatalogArtist("", it)) }.orEmpty(),
                image = artworkUrl,
                year = "",
                provider = provider ?: CatalogProvider.JIOSAAVN,
                browseParams = browseParams,
                countryCode = countryCode,
                languageCode = languageCode
            )
        )
        RecentSearchEntryType.ARTIST -> {
            val verified = provider == CatalogProvider.YOUTUBE_MUSIC &&
                com.example.data.repository.CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(entityId)
            CatalogDestination.Artist(
                com.example.data.repository.CanonicalArtistIdentity.canonicalize(
                    CatalogArtist(
                        id = if (verified) entityId else "",
                        name = title,
                        image = artworkUrl,
                        provider = CatalogProvider.YOUTUBE_MUSIC,
                        verified = verified
                    )
                )
            )
        }
        RecentSearchEntryType.PLAYLIST -> CatalogDestination.Playlist(
            CatalogPlaylist(
                id = entityId,
                title = title,
                image = artworkUrl,
                provider = provider ?: CatalogProvider.JIOSAAVN,
                browseParams = browseParams,
                countryCode = countryCode,
                languageCode = languageCode
            )
        )
        else -> null
    }

    internal fun acceptsRecording(track: MusicTrack): Boolean =
        track.searchKey() == searchTrackKey(entityId, source) &&
            track.title.isNotBlank() && !track.source.equals("LOCAL", true)

    companion object {
        fun rawQuery(query: String, timestampMs: Long = System.currentTimeMillis()): RecentSearchEntry {
            val clean = query.trim()
            return RecentSearchEntry(
                id = "query:${CatalogNames.normalize(clean).ifBlank { clean.lowercase() }}",
                type = RecentSearchEntryType.QUERY,
                query = clean,
                title = clean,
                subtitle = "",
                timestampMs = timestampMs
            )
        }

        fun fromTrack(track: MusicTrack, timestampMs: Long = System.currentTimeMillis()): RecentSearchEntry =
            RecentSearchEntry(
                id = track.searchKey(),
                type = RecentSearchEntryType.TRACK,
                query = track.title,
                title = track.title,
                subtitle = listOfNotNull(
                    track.artist.takeIf { it.isNotBlank() && !it.equals("Unknown", true) },
                    "Song"
                ).joinToString(" • "),
                artworkUrl = track.coverUrl,
                entityId = track.id,
                provider = when (RecentTrackProvider.of(track.id, track.source)) {
                    RecentTrackProvider.YOUTUBE_MUSIC -> CatalogProvider.YOUTUBE_MUSIC
                    RecentTrackProvider.JIOSAAVN -> CatalogProvider.JIOSAAVN
                    else -> null
                },
                artistName = track.artist,
                albumName = track.album,
                durationMs = track.durationMs,
                source = track.source,
                timestampMs = timestampMs,
                recording = track.copy(
                    audioUrl = if (com.example.data.remote.ArchiveFileKey.fromId(track.id) ==
                        com.example.data.remote.ArchiveFileKey.fromUrl(track.audioUrl) &&
                        com.example.data.remote.ArchiveFileKey.fromId(track.id) != null) track.audioUrl else "",
                    isCached = false, playlistEntryId = 0L, recommendationOnly = false
                )
            )

        fun fromDestination(destination: CatalogDestination, timestampMs: Long = System.currentTimeMillis()): RecentSearchEntry? =
            when (destination) {
                is CatalogDestination.Album -> RecentSearchEntry(
                    id = destination.searchKey(),
                    type = RecentSearchEntryType.ALBUM,
                    query = destination.album.title,
                    title = destination.album.title,
                    subtitle = listOfNotNull(
                        destination.album.artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() },
                        "Album"
                    ).joinToString(" • "),
                    artworkUrl = destination.album.image,
                    entityId = destination.album.id,
                    provider = destination.album.provider,
                    browseParams = destination.album.browseParams,
                    countryCode = destination.album.countryCode,
                    languageCode = destination.album.languageCode,
                    artistName = destination.album.artists.joinToString(", ") { it.name },
                    timestampMs = timestampMs
                )
                is CatalogDestination.Artist -> {
                    val canonical = com.example.data.repository.CanonicalArtistIdentity.canonicalize(destination.artist)
                    val verifiedId = canonical.id.takeIf {
                        canonical.provider == CatalogProvider.YOUTUBE_MUSIC && canonical.verified &&
                            com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(it)
                    }.orEmpty()
                    RecentSearchEntry(
                        id = CatalogDestination.Artist(canonical).searchKey(),
                        type = RecentSearchEntryType.ARTIST,
                        query = canonical.name,
                        title = canonical.name,
                        subtitle = "Artist",
                        artworkUrl = canonical.image,
                        entityId = verifiedId,
                        provider = CatalogProvider.YOUTUBE_MUSIC,
                        timestampMs = timestampMs
                    )
                }
                is CatalogDestination.Playlist -> RecentSearchEntry(
                    id = destination.searchKey(),
                    type = RecentSearchEntryType.PLAYLIST,
                    query = destination.playlist.title,
                    title = destination.playlist.title,
                    subtitle = "Playlist",
                    artworkUrl = destination.playlist.image,
                    entityId = destination.playlist.id,
                    provider = destination.playlist.provider,
                    browseParams = destination.playlist.browseParams,
                    countryCode = destination.playlist.countryCode,
                    languageCode = destination.playlist.languageCode,
                    timestampMs = timestampMs
                )
                else -> null
            }
    }
}
