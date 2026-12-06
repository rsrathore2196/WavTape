package com.example.ui.viewmodel

import androidx.compose.runtime.Immutable
import com.example.assistant.AI_HOME_SHELF_SIZE
import com.example.assistant.AiShelf
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeShelf
import com.example.data.model.ServerHomeItem
import com.example.data.model.HomeShelfIdentity
import com.example.data.model.NativeShelfKind
import com.example.data.model.nativeKind
import com.example.data.remote.YOUTUBE_AUDIO_TRACK
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.recommendation.HomeRecommendationPolicy
import com.example.recommendation.PersonalHomePicks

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
    val tracks: List<MusicTrack>,
    val browseId: String = ""
)

/** Preserve long-term cached counts until the complete historical baseline is ready. */
internal fun addPendingArtistPlays(cached: List<MostListenedArtist>, tracks: Collection<MusicTrack>): List<MostListenedArtist> {
    if (tracks.isEmpty()) return cached
    val artists = cached.associateByTo(linkedMapOf()) { artist ->
        artist.browseId.takeIf { com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(it) }
            ?: HomeRecommendationPolicy.mainArtistKey(artist.name)
    }
    for (track in tracks) for (name in HomeRecommendationPolicy.mainArtists(track)) {
        val resolved = com.example.data.repository.CanonicalArtistIdentity.resolveFromTracks(name, listOf(track))
        val verifiedId = resolved?.browseId.orEmpty()
        val key = verifiedId.ifBlank { HomeRecommendationPolicy.mainArtistKey(name) }
        val previous = artists[key] ?: artists[HomeRecommendationPolicy.mainArtistKey(name)]
            ?.takeIf { it.browseId.isBlank() || it.browseId == verifiedId }
        val display = resolved?.canonicalName ?: previous?.name ?: name
        val mergedId = verifiedId.ifBlank { previous?.browseId.orEmpty() }
        if (previous != null && verifiedId.isNotBlank()) {
            artists.remove(HomeRecommendationPolicy.mainArtistKey(name))
        }
        artists[key] = MostListenedArtist(
            name = display,
            playCount = (previous?.playCount ?: 0) + 1,
            tracks = (listOf(track) + previous?.tracks.orEmpty()).distinctBy { it.id }.take(3),
            browseId = mergedId
        )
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

internal fun applyAiShelfOrder(cards: List<HomeShelfPresentation>, ranked: List<MusicTrack>): List<HomeShelfPresentation> {
    if (ranked.isEmpty()) return cards
    val order = ranked.mapIndexed { index, track -> track.id to index }.toMap()
    return cards.map { card ->
        val shelf = card.shelf ?: return@map card
        // Server-defined charts, release lists and named collections carry their own ordering.
        if (!shelf.isAiPersonalized() || shelf.tracks.size < 2) return@map card
        val tracks = shelf.tracks.sortedBy { order[it.id] ?: Int.MAX_VALUE }
        if (tracks == shelf.tracks) return@map card
        val songs = shelf.items.filterIsInstance<ServerHomeItem.Song>().sortedBy { order[it.track.id] ?: Int.MAX_VALUE }.iterator()
        card.copy(shelf = shelf.copy(tracks = tracks, items = shelf.items.map { if (it is ServerHomeItem.Song) songs.next() else it }))
    }
}

private fun ServerHomeShelf.isAiPersonalized(): Boolean {
    val title = HomeShelfIdentity.title(title)
    return nativeKind() != NativeShelfKind.MUSIC_VIDEOS &&
        listOf("for you", "recommended", "based on", "listen again", "your mix", "similar to").any(title::contains)
}

internal data class HomeRecommendationsPresentation(val cards: List<HomeShelfPresentation>, val profile: ServerHomeShelf?)

/** Claim a recording once across the rows personalized by this provider, including alternate catalogue IDs. */
internal fun presentAiHome(cards: List<HomeShelfPresentation>, nativeProfile: ServerHomeShelf?,
    picks: PersonalHomePicks): HomeRecommendationsPresentation {
    val recordings = HomeRecommendationPolicy.Recordings()
    val factual = HomeRecommendationPolicy.Recordings()
    val ids = hashSetOf<String>()
    fun reserve(track: MusicTrack) {
        ids.add(track.id)
        recordings.add(track)
    }
    fun ServerHomeShelf.songs() = (tracks + items.filterIsInstance<ServerHomeItem.Song>().map { it.track }).distinctBy { it.id }
    fun ServerHomeShelf.quickPicks() = nativeKind() == NativeShelfKind.QUICK_PICKS
    for (card in cards) card.shelf?.takeUnless { it.quickPicks() || it.isAiPersonalized() }?.songs()?.forEach(factual::add)

    fun claim(candidates: List<MusicTrack>, limit: Int, minimum: Int = 1, allowFactual: Boolean = false): List<MusicTrack> {
        val seen = HomeRecommendationPolicy.Recordings()
        val candidateIds = hashSetOf<String>()
        val tracks = candidates.asSequence().filter {
            it.id !in ids && !recordings.contains(it) && (allowFactual || !factual.contains(it)) &&
                candidateIds.add(it.id) && seen.add(it)
        }.take(limit).toList()
        if (tracks.size < minimum) return emptyList()
        tracks.forEach(::reserve)
        return tracks
    }
    fun ServerHomeShelf.withSongs(songs: List<MusicTrack>): ServerHomeShelf {
        val byId = items.filterIsInstance<ServerHomeItem.Song>().associateBy { it.track.id }
        val chosen = songs.mapTo(hashSetOf()) { it.id }
        val nextItems = when {
            items.isEmpty() -> items
            items.any { it !is ServerHomeItem.Song } -> items.filter { it !is ServerHomeItem.Song || it.track.id in chosen }
            else -> songs.map { byId[it.id] ?: ServerHomeItem.Song(it) }
        }
        return copy(tracks = songs, items = nextItems)
    }

    val ordered = applyAiShelfOrder(cards, picks.aiOrder)
    val nativeQuick = ordered.firstOrNull { it.shelf?.quickPicks() == true }?.shelf
    val quickCandidates = picks.quickPicks + picks.aiOrder + nativeQuick?.songs().orEmpty() + picks.aiBackfill
    val forYouCandidates = picks.forYou + nativeProfile?.songs().orEmpty() + picks.aiBackfill
    // Fill Quick Picks without taking recordings from the preferred part of each theme when possible.
    val themeSeeds = HomeRecommendationPolicy.Recordings()
    val preferredThemes = picks.aiShelves.withIndex().sortedBy { it.value.tracks.size }.associate { (index, shelf) ->
        val candidates = HomeRecommendationPolicy.originals(shelf.tracks).filterNot(themeSeeds::contains)
            .sortedBy(factual::contains).take(AI_HOME_SHELF_SIZE)
        val preferred = candidates.takeIf { it.size == AI_HOME_SHELF_SIZE }.orEmpty()
        preferred.forEach(themeSeeds::add)
        index to preferred
    }
    val outsideThemes = quickCandidates.filterNot(themeSeeds::contains)
    val quickPreferred = claim(outsideThemes, 20)
    val quickFromNative = claim(outsideThemes, 20 - quickPreferred.size, allowFactual = true)
    val quick = quickPreferred + quickFromNative + claim(quickCandidates,
        20 - quickPreferred.size - quickFromNative.size, allowFactual = true)
    val themed = picks.aiShelves.mapIndexed { index, shelf ->
        val candidates = preferredThemes[index].orEmpty() + shelf.tracks
        shelf.copy(tracks = claim(candidates, AI_HOME_SHELF_SIZE, minimum = AI_HOME_SHELF_SIZE, allowFactual = true))
    }
    val forYouSeed = claim(forYouCandidates, 1)
    val nativeSeeds = ordered.mapNotNull { card ->
        card.shelf?.takeIf { it.isAiPersonalized() }?.let { card.key to claim(it.songs(), 1) }
    }.toMap()
    val quickCards = if (quick.isEmpty()) ordered.filterNot { it.shelf?.quickPicks() == true }
        else applyPersonalQuickPicks(ordered, quick).mapNotNull { card ->
            val shelf = card.shelf ?: return@mapNotNull card
            when {
                !shelf.quickPicks() -> card
                nativeQuick != null && nativeQuick.id != shelf.id -> null
                else -> card.copy(shelf = (nativeQuick ?: shelf).withSongs(quick))
            }
        }
    val discoveries = forYouSeed + claim(forYouCandidates, 15 - forYouSeed.size)
    val profile = if (discoveries.isEmpty()) null else applyPersonalForYou(nativeProfile, discoveries)?.withSongs(discoveries)
    val uniqueCards = quickCards.mapNotNull { card ->
        val shelf = card.shelf ?: return@mapNotNull card
        if (!shelf.isAiPersonalized()) return@mapNotNull card
        val initial = nativeSeeds[card.key].orEmpty()
        val selected = shelf.songs().let { initial + claim(it, it.size - initial.size) }
        val updated = shelf.withSongs(selected)
        card.copy(shelf = updated).takeIf { selected.isNotEmpty() || updated.items.isNotEmpty() }
    }
    return HomeRecommendationsPresentation(insertAiShelves(uniqueCards, themed), profile)
}

internal fun insertAiShelves(cards: List<HomeShelfPresentation>, shelves: List<AiShelf>): List<HomeShelfPresentation> {
    if (shelves.isEmpty()) return cards
    val used = HomeRecommendationPolicy.Recordings()
    val themed = shelves.mapIndexedNotNull { index, shelf ->
        val tracks = HomeRecommendationPolicy.originals(shelf.tracks).filterNot(used::contains)
        if (tracks.size < AI_HOME_SHELF_SIZE) return@mapIndexedNotNull null
        tracks.forEach(used::add)
        val key = "wavtape_ai_shelf_$index"
        HomeShelfPresentation(key, ServerHomeShelf(key, shelf.title, "Picked by WavTape Ai", tracks,
            items = tracks.map { ServerHomeItem.Song(it) }), status = ShelfLoadStatus.SUCCESS)
    }
    val quick = cards.indexOfFirst { card -> card.shelf?.nativeKind() == NativeShelfKind.QUICK_PICKS }
    val index = if (quick >= 0) quick + 1 else 0
    return cards.take(index) + themed + cards.drop(index)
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
