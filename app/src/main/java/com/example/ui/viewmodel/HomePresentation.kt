package com.example.ui.viewmodel

import androidx.compose.runtime.Immutable
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeShelf
import com.example.data.model.ServerHomeItem
import com.example.data.model.HomeShelfIdentity
import com.example.data.model.NativeShelfKind
import com.example.data.model.nativeKind
import com.example.data.remote.YOUTUBE_AUDIO_TRACK
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.recommendation.HomeRecommendationPolicy

internal const val RECENTLY_PLAYED_CARD_LIMIT = 4
enum class ShelfLoadStatus { LOADING, SUCCESS, EMPTY, ERROR }

@Immutable
data class HomeShelfPresentation(val key: String, val shelf: ServerHomeShelf? = null,
    val status: ShelfLoadStatus = ShelfLoadStatus.LOADING, val message: String = "")

internal fun initialHomeSkeletons() = List(3) { HomeShelfPresentation("native_initial_slot_$it") }

/** Keep the loading slot's identity at first publication and native identities on subsequent updates. */
internal fun presentNativeShelves(previous: List<HomeShelfPresentation>, shelves: List<ServerHomeShelf>,
    status: ShelfLoadStatus, message: String = ""): List<HomeShelfPresentation> {
    if (shelves.isEmpty()) return if (status == ShelfLoadStatus.LOADING) initialHomeSkeletons() else emptyList()
    val existing = previous.mapNotNull { it.shelf?.id?.let { id -> id to it } }.toMap()
    val reserved = shelves.mapNotNull { existing[it.id]?.key }.toSet()
    val assigned = hashSetOf<String>()
    fun available(key: String) = key !in assigned && key !in reserved
    fun fallback(base: String): String {
        var key = base
        var suffix = 0
        while (!available(key)) key = "${base}_${++suffix}"
        return key
    }
    val cards = shelves.mapIndexed { index, shelf ->
        val old = existing[shelf.id]
        val key = old?.key?.takeUnless(assigned::contains)
            ?: previous.getOrNull(index)?.takeIf { it.shelf == null && available(it.key) }?.key
            ?: fallback("server_shelf_${shelf.id}")
        assigned.add(key)
        val next = HomeShelfPresentation(key, shelf, ShelfLoadStatus.SUCCESS)
        if (old == next) old else next
    }
    if (status != ShelfLoadStatus.LOADING) return cards
    val pendingKey = previous.lastOrNull { it.shelf == null && available(it.key) }?.key
        ?: fallback("native_pending_page")
    return cards + HomeShelfPresentation(pendingKey)

}

/** The legacy broad revision is not a Home input; every actual event remains compared. */
internal fun sameLocalHomeSnapshot(previous: List<com.example.data.local.ActualPlaySnapshotRow>,
    next: List<com.example.data.local.ActualPlaySnapshotRow>): Boolean {
    if (previous.size != next.size) return false
    val old = previous.firstOrNull(); val new = next.firstOrNull()
    if (old?.total != new?.total || old?.artistInputRevision != new?.artistInputRevision ||
        old?.trackMetadataRevision != new?.trackMetadataRevision || old?.artistMetadataRevision != new?.artistMetadataRevision) return false
    return previous.indices.all { previous[it].event == next[it].event }
}

internal fun appendServerShelves(previous: List<ServerHomeShelf>, incoming: List<ServerHomeShelf>): List<ServerHomeShelf> =
    HomeShelfIdentity.deduplicate(previous + incoming).let { if (it == previous) previous else it }

internal fun refreshServerShelves(previous: List<ServerHomeShelf>, incoming: List<ServerHomeShelf>): List<ServerHomeShelf> =
    HomeShelfIdentity.refresh(previous, incoming)

@Immutable
data class SectionState(
    val title: String = "",
    val subtitle: String = "",
    val tracks: List<MusicTrack> = emptyList(),
    val isLoading: Boolean = false,
    val isLoaded: Boolean = false,
    val isError: Boolean = false,
    val errorMessage: String = ""
)

@Immutable
data class MostListenedArtist(
    val name: String,
    val playCount: Int,
    val tracks: List<MusicTrack>
)

/** Preserve long-term cached counts until the complete historical baseline is ready. */
internal fun addPendingArtistPlays(cached: List<MostListenedArtist>, tracks: Collection<MusicTrack>): List<MostListenedArtist> {
    if (tracks.isEmpty()) return cached
    val artists = cached.associateByTo(linkedMapOf()) { HomeRecommendationPolicy.mainArtistKey(it.name) }
    for (track in tracks) for (name in HomeRecommendationPolicy.mainArtists(track)) {
        val key = HomeRecommendationPolicy.mainArtistKey(name)
        val previous = artists[key]
        val display = previous?.name ?: name
        artists[key] = MostListenedArtist(display, (previous?.playCount ?: 0) + 1,
            (listOf(track) + previous?.tracks.orEmpty()).distinctBy { it.id }.take(3))
    }
    return artists.values.sortedByDescending { it.playCount }.take(15)
}

internal fun applyPersonalQuickPicks(cards: List<HomeShelfPresentation>, tracks: List<MusicTrack>): List<HomeShelfPresentation> {
    if (tracks.isEmpty()) return cards
    val index = cards.indexOfFirst { it.shelf?.let { shelf -> HomeShelfIdentity.title(shelf.title) == "quick picks" } == true }
    val previous = cards.getOrNull(index)
    val native = previous?.shelf
    val ordered = HomeRecommendationPolicy.originals(tracks + native?.tracks.orEmpty()).take(20)
    val shelf = (native ?: ServerHomeShelf("personal_quick_picks", "Quick picks", "", emptyList())).copy(
        tracks = ordered, items = ordered.map { track ->
            native?.items?.firstOrNull { it is ServerHomeItem.Song && it.track.id == track.id }
                ?: ServerHomeItem.Song(track)
        })
    val result = HomeShelfPresentation(previous?.key ?: "personal_quick_picks", shelf, ShelfLoadStatus.SUCCESS)
    return if (index < 0) listOf(result) + cards.filterNot { it.shelf == null && it.key == "native_initial_slot_0" }
    else cards.mapIndexed { position, card -> if (position == index) result else card }
}

/** Apply the same filter to restored and fresh native rows while preserving explicit video shelves. */
internal fun songRecommendations(shelf: ServerHomeShelf): ServerHomeShelf? {
    if (shelf.nativeKind() == NativeShelfKind.MUSIC_VIDEOS) return shelf
    fun eligible(track: MusicTrack, type: String = "") =
        HomeRecommendationPolicy.verified(track) && when (type) {
            YOUTUBE_AUDIO_TRACK -> true
            "" -> hasYouTubeAlbumCredits(track)
            else -> false
        }
    if (shelf.items.isEmpty()) {
        val tracks = shelf.tracks.filter { eligible(it) }
        return if (tracks.isEmpty()) null else if (tracks == shelf.tracks) shelf else shelf.copy(tracks = tracks)
    }
    val items = shelf.items.filter { it !is ServerHomeItem.Song || eligible(it.track, it.videoType) }
    return when {
        items.isEmpty() -> null
        items.size == shelf.items.size -> shelf
        else -> shelf.copy(items = items, tracks = items.filterIsInstance<ServerHomeItem.Song>().map { it.track })
    }
}

internal fun applyPersonalForYou(native: ServerHomeShelf?, tracks: List<MusicTrack>): ServerHomeShelf? {
    if (tracks.isEmpty()) return native
    return (native ?: ServerHomeShelf("profile_shelf_music_for_you", "Music for You",
        "Based on your listening and music preferences", emptyList())).copy(
        tracks = HomeRecommendationPolicy.originals(tracks + native?.tracks.orEmpty()).take(15))
}
