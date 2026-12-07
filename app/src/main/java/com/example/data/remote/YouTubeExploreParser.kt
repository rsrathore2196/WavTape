package com.example.data.remote

import com.example.data.cache.RecommendationTrackCodec
import com.example.data.model.MusicTrack
import com.example.data.model.TrackArtistCredit
import com.example.data.repository.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Metadata-only browse decoding. Opaque category parameters are never reconstructed from labels. */
internal object YouTubeExploreParser {
    private fun string(value: JSONObject, key: String): String =
        value.optString(key).takeUnless { it == "null" }.orEmpty()
    private fun text(value: JSONObject?): String {
        if (value == null) return ""
        val runs = value.optJSONArray("runs")
        return if (runs != null) (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
            .trim() else string(value, "simpleText").ifBlank { string(value, "content") }.trim()
    }
    private fun nullable(value: JSONObject, key: String): String? = string(value, key).takeIf(String::isNotBlank)
    private fun endpoint(value: JSONObject?): JSONObject? = value?.optJSONObject("browseEndpoint")
        ?: value?.optJSONObject("innertubeCommand")?.optJSONObject("browseEndpoint")
    private fun title(value: JSONObject): JSONObject? = value.optJSONObject("title") ?: value.optJSONArray("flexColumns")
        ?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
    private fun runs(value: JSONObject?): List<JSONObject> = value?.optJSONArray("runs")?.let { array ->
        (0 until array.length()).mapNotNull(array::optJSONObject)
    }.orEmpty()

    private fun walk(node: Any?, checkpoint: () -> Unit, visit: (JSONObject) -> Boolean) {
        var count = 0
        fun descend(value: Any?, depth: Int) {
            if (depth > 32 || ++count > 60_000) throw IOException("Music browse response is too large")
            if (count % 128 == 0) checkpoint()
            when (value) {
                is JSONObject -> if (visit(value)) value.keys().forEach { descend(value.opt(it), depth + 1) }
                is JSONArray -> for (index in 0 until value.length()) descend(value.opt(index), depth + 1)
            }
        }
        descend(node, 0)
    }
    private fun validate(root: JSONObject) {
        if (root.has("error") || listOf("contents", "continuationContents", "onResponseReceivedActions",
                "onResponseReceivedCommands", "onResponseReceivedEndpoints").none(root::has))
            throw IOException("Music browse catalogue is unavailable")
    }

    fun isExcludedGenre(title: String): Boolean {
        val lower = title.trim().lowercase()
        val label = lower.replace("&amp;", "&")
        return lower.contains("carnatic") ||
            (label.contains("r&b") && label.contains("soul")) ||
            (lower.contains("country") && lower.contains("americana")) ||
            lower.contains("hindustani") ||
            (lower.contains("indie") && (lower.contains("alternat") || lower.contains("alternate") || lower.contains("alternative"))) ||
            (lower.contains("reggae") && (lower.contains("caribb") || lower.contains("carribb")))
    }

    fun normalizeGenreTitle(title: String): String {
        val trimmed = title.trim()
        return if (trimmed.equals("Dance & Electronic", ignoreCase = true) ||
            trimmed.equals("Dance and Electronic", ignoreCase = true) ||
            trimmed.equals("Dance & electronic", ignoreCase = true)
        ) {
            "Dance"
        } else {
            trimmed
        }
    }

    fun categories(root: JSONObject, checkpoint: () -> Unit = {}): List<ExploreCategory> {
        validate(root)
        val groups = mutableListOf<Pair<String, List<ExploreCategory>>>()
        walk(root.opt("contents"), checkpoint) { node ->
            val grid = node.optJSONObject("gridRenderer") ?: return@walk true
            val heading = text(grid.optJSONObject("header")?.optJSONObject("gridHeaderRenderer")?.optJSONObject("title"))
            val items = grid.optJSONArray("items") ?: return@walk false
            val parsed = (0 until items.length()).mapNotNull { index ->
                val button = items.optJSONObject(index)?.optJSONObject("musicNavigationButtonRenderer") ?: return@mapNotNull null
                val target = endpoint(button.optJSONObject("clickCommand")) ?: endpoint(button.optJSONObject("navigationEndpoint"))
                    ?: return@mapNotNull null
                val id = string(target, "browseId")
                val rawLabel = text(button.optJSONObject("buttonText"))
                if (id.isBlank() || rawLabel.isBlank() || isExcludedGenre(rawLabel)) return@mapNotNull null
                val label = normalizeGenreTitle(rawLabel)
                val kind = when {
                    heading.contains("mood", true) -> ExploreCategoryKind.MOOD
                    heading.contains("genre", true) -> ExploreCategoryKind.GENRE
                    else -> ExploreCategoryKind.OTHER
                }
                ExploreCategory(label, id, nullable(target, "params"), kind, heading)
            }
            if (parsed.isNotEmpty()) groups.add(heading to parsed)
            false
        }
        // Personalised shortcuts duplicate full categories, including on localised pages.
        val categories = groups.filterIndexed { index, group ->
            val laterKeys = groups.drop(index + 1).flatMap { it.second }.mapTo(HashSet()) { it.key }
            !group.first.equals("For you", true) && !group.second.all { it.key in laterKeys }
        }.flatMap { it.second }.distinctBy { it.key }
        if (categories.isEmpty()) throw IOException("No music categories are available")
        return categories
    }

    internal fun thumbnail(value: JSONObject, landscapeOnly: Boolean = false, squareOnly: Boolean = false): String {
        val thumbnails = mutableListOf<JSONObject>()
        walk(value.optJSONObject("thumbnailRenderer") ?: value.optJSONObject("thumbnail") ?: value.optJSONObject("image"), {}) { node ->
            (node.optJSONArray("thumbnails") ?: node.optJSONArray("sources"))?.let { array ->
                for (i in 0 until array.length()) array.optJSONObject(i)?.let(thumbnails::add)
            }
            true
        }
        return thumbnails.filter { (!landscapeOnly || it.optInt("width") > it.optInt("height") * 1.4 && it.optInt("height") > 0) &&
            (!squareOnly || it.optInt("width") > 0 && it.optInt("width") == it.optInt("height")) }
            .maxByOrNull { it.optInt("width") }?.let { string(it, "url") }
            ?.takeIf { it.startsWith("https://") }.orEmpty()
    }
    private fun browseEndpoint(value: JSONObject): JSONObject? = endpoint(value.optJSONObject("navigationEndpoint"))
        ?: runs(title(value)).firstNotNullOfOrNull { endpoint(it.optJSONObject("navigationEndpoint")) }
    private fun pageType(target: JSONObject): String = target.optJSONObject("browseEndpointContextSupportedConfigs")
        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
    private val durationPattern = Regex("""^\d{1,2}:\d{2}(?::\d{2})?$""")
    private val yearPattern = Regex("""^(?:19|20)\d{2}$""")
    private val countPattern = Regex(
        """(?i)^(?:no\s+(?:views|plays|songs|tracks)|[\d.,]+\s*[KMBT]?\+?(?:\s*(?:plays?|views?|streams?|likes?|songs?|tracks?|episodes?|videos?|listeners?|subscribers?|monthly\s+(?:listeners|audience)|lakh\s+(?:views?|plays?)|crore\s+(?:views?|plays?)))?)$"""
    )
    private val relativeTimePattern = Regex("""(?i)^\d+\s+(?:second|minute|hour|day|week|month|year)s?\s+ago$""")
    private val nonArtistLabels = setOf(
        "song", "songs", "video", "videos", "music video", "album", "single", "ep",
        "playlist", "podcast", "episode", "live", "mix", "station", "radio", "audio",
        "audiobook", "track", "tracks", "explicit", "e", "official", "chart", "charts",
        "artist", "various artists", "unknown", "unknown artist", "youtube", "youtube music"
    )
    private val artistSeparatorPattern = Regex("""^(?:[,&/|+•·\-–—]|\band\b|\bfeat\.?\b|\bft\.?\b|\bx\b)+$""", RegexOption.IGNORE_CASE)
    private val albumTypeLabels = setOf("album", "single", "ep", "audiobook")

    internal fun isUnknownArtist(name: String): Boolean {
        val normalized = name.trim().lowercase()
        return normalized.isBlank() || normalized in setOf("unknown", "unknown artist", "various artists", "youtube music", "youtube artist")
    }

    private fun isNonArtistMetadata(raw: String): Boolean {
        val value = raw.trim()
        if (value.isBlank()) return true
        if (artistSeparatorPattern.matches(value)) return true
        val lower = value.lowercase()
        if (lower in nonArtistLabels) return true
        if (durationPattern.matches(value) || yearPattern.matches(value)) return true
        if (countPattern.matches(value) || relativeTimePattern.matches(value)) return true
        return false
    }

    private fun isNonArtistEndpoint(nav: JSONObject?): Boolean {
        if (nav == null) return false
        if (nav.has("watchEndpoint")) return true
        val target = endpoint(nav) ?: return false
        val id = string(target, "browseId")
        val type = pageType(target)
        if (type == "MUSIC_PAGE_TYPE_ARTIST" && CanonicalArtistIdentity.isValidBrowseIdFormat(id)) return false
        return id.isNotBlank() || type.isNotBlank()
    }

    private fun extractArtistsFromTextObject(textObj: JSONObject?): List<String> {
        if (textObj == null) return emptyList()
        val runList = runs(textObj)
        if (runList.isEmpty()) {
            val plain = text(textObj)
            if (plain.isBlank()) return emptyList()
            for (segment in plain.split('•', '·')) {
                val cleaned = segment.trim()
                if (!isNonArtistMetadata(cleaned)) return listOf(cleaned)
            }
            return emptyList()
        }
        // Split runs into bullet-delimited segments (e.g. "Song • Artist A & Artist B • 3:45").
        val segments = mutableListOf<MutableList<Pair<String, JSONObject?>>>()
        var current = mutableListOf<Pair<String, JSONObject?>>()
        for (run in runList) {
            val rawText = string(run, "text")
            val nav = run.optJSONObject("navigationEndpoint")
            if (rawText.contains('•') || rawText.contains('·')) {
                val parts = rawText.split('•', '·')
                parts.forEachIndexed { idx, part ->
                    if (part.isNotBlank()) current.add(part to nav)
                    if (idx < parts.lastIndex) {
                        if (current.isNotEmpty()) segments.add(current)
                        current = mutableListOf()
                    }
                }
            } else {
                current.add(rawText to nav)
            }
        }
        if (current.isNotEmpty()) segments.add(current)

        for (segment in segments) {
            val fullSegmentText = segment.joinToString("") { it.first }.trim()
            if (isNonArtistMetadata(fullSegmentText)) continue
            val names = mutableListOf<String>()
            val buffer = StringBuilder()
            var sawExcludedEndpointOnly = true
            fun flushBuffer() {
                val candidate = buffer.toString().trim().trim(',', '&', '-', '–', '—', '•', '·')
                buffer.setLength(0)
                if (isNonArtistMetadata(candidate)) return
                val parts = CanonicalArtistIdentity.splitMalformedCombinedArtistNames(candidate)
                for (p in parts) {
                    if (!isNonArtistMetadata(p)) names.add(p)
                }
            }
            for ((part, nav) in segment) {
                if (isNonArtistEndpoint(nav)) {
                    flushBuffer()
                    continue
                }
                sawExcludedEndpointOnly = false
                val target = nav?.let(::endpoint)
                val verifiedId = target?.let(::verifiedArtistBrowseId).orEmpty()
                if (verifiedId.isNotBlank()) {
                    flushBuffer()
                    val runText = part.trim()
                    if (!isNonArtistMetadata(runText)) {
                        if (CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit(runText, verifiedId)) {
                            CanonicalArtistIdentity.splitMalformedCombinedArtistNames(runText, verifiedId)
                                .filterNot(::isNonArtistMetadata)
                                .forEach(names::add)
                        } else {
                            names.add(runText)
                        }
                    }
                    continue
                }
                val trimmed = part.trim()
                if (trimmed.isEmpty()) {
                    if (buffer.isNotEmpty() && !buffer.endsWith(" ")) buffer.append(' ')
                } else if (artistSeparatorPattern.matches(trimmed)) {
                    flushBuffer()
                } else {
                    if (buffer.isNotEmpty() && !buffer.endsWith(" ") && !part.startsWith(" ")) buffer.append(' ')
                    buffer.append(trimmed)
                }
            }
            flushBuffer()
            if (!sawExcludedEndpointOnly && names.isNotEmpty()) {
                return names.distinctBy(CatalogNames::normalize)
            }
        }
        return emptyList()
    }

    internal fun fallbackArtistNames(value: JSONObject): List<String> {
        val flexCol1 = value.optJSONArray("flexColumns")?.optJSONObject(1)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
        extractArtistsFromTextObject(flexCol1).takeIf { it.isNotEmpty() }?.let { return it }
        extractArtistsFromTextObject(value.optJSONObject("subtitle")).takeIf { it.isNotEmpty() }?.let { return it }
        extractArtistsFromTextObject(value.optJSONObject("longBylineText") ?: value.optJSONObject("shortBylineText"))
            .takeIf { it.isNotEmpty() }?.let { return it }
        return emptyList()
    }

    /** Display artist list combining linked artists with unlinked singer runs while excluding metadata/views. */
    internal fun displayArtists(value: JSONObject, linked: List<String> = performingArtists(value)): List<String> {
        val fallback = fallbackArtistNames(value)
        if (linked.isEmpty()) return fallback
        if (fallback.size > linked.size && linked.all { credit -> fallback.any { CatalogNames.same(it, credit) } }) {
            return fallback
        }
        return linked
    }

    // Retain corroborated unlinked performers for listening history without changing linked artist identity.
    internal fun singerCredits(display: List<String>, linked: List<String>): String =
        if (linked.isNotEmpty() && display.size > linked.size) display.joinToString(", ") else ""

    private fun verifiedArtistBrowseId(target: JSONObject): String {
        val id = string(target, "browseId").trim()
        return if (pageType(target) == "MUSIC_PAGE_TYPE_ARTIST" && CanonicalArtistIdentity.isValidBrowseIdFormat(id)) id else ""
    }

    internal fun verifiedArtistCredits(value: JSONObject): List<CatalogArtist> {
        val rows = runs(value.optJSONObject("subtitle")) + value.optJSONArray("flexColumns")?.let { columns ->
            (1 until columns.length()).flatMap { index -> runs(columns.optJSONObject(index)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")) }
        }.orEmpty() + runs(value.optJSONObject("longBylineText") ?: value.optJSONObject("shortBylineText"))
            .takeWhile { !string(it, "text").contains('•') && !string(it, "text").contains('·') }
        return rows.mapNotNull { row ->
            val target = endpoint(row.optJSONObject("navigationEndpoint")) ?: return@mapNotNull null
            val id = verifiedArtistBrowseId(target)
            val name = string(row, "text").trim()
            if (id.isNotBlank() && !isUnknownArtist(name) &&
                !CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit(name, id) &&
                !CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName(name, providerVerified = true)
            ) {
                CanonicalArtistIdentity.registerVerifiedArtist(
                    CatalogArtist(id, name, provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                )
            } else null
        }.distinctBy { it.id }
    }

    private fun artists(value: JSONObject, searchArtistsOnly: Boolean = false): List<CatalogArtist> =
        verifiedArtistCredits(value)

    /** Linked music-artist entities only; album links, user channels, and view-count text never become performers. */
    internal fun performingArtists(value: JSONObject): List<String> = verifiedArtistCredits(value).map { it.name }
        .distinctBy(CatalogNames::normalize)

    /**
     * Extracts all credited artists on a track row, preserving both verified YouTube Music artist
     * browse IDs and corroborated collaborating performers, and inheriting parent artist context
     * when nested song rows omit inline artist runs.
     */
    internal fun trackArtistCredits(
        value: JSONObject,
        parentArtist: CatalogArtist? = null
    ): List<TrackArtistCredit> {
        val verified = verifiedArtistCredits(value)
        val linkedNames = verified.map { it.name }
        val display = displayArtists(value, linkedNames).filterNot(::isUnknownArtist)
        val byNormName = verified.associateBy { CatalogNames.normalize(it.name) }
        val credits = mutableListOf<TrackArtistCredit>()
        val seenKeys = linkedSetOf<String>()

        fun append(credit: TrackArtistCredit) {
            if (isUnknownArtist(credit.name)) return
            val key = credit.browseId.ifBlank { "name:${CatalogNames.normalize(credit.name)}" }
            if (seenKeys.add(key)) credits.add(credit)
        }

        if (display.isNotEmpty()) {
            for (name in display) {
                val matched = byNormName[CatalogNames.normalize(name)]
                if (matched != null) {
                    append(TrackArtistCredit(matched.name, matched.id, verified = true))
                } else if (parentArtist != null && CanonicalArtistIdentity.isVerifiedBrowseId(parentArtist) &&
                    (CatalogNames.same(name, parentArtist.name) || CanonicalArtistIdentity.matchesCreditAlias(name, parentArtist.name))) {
                    append(TrackArtistCredit(parentArtist.name, parentArtist.id, verified = true))
                } else {
                    append(TrackArtistCredit(name, "", verified = false))
                }
            }
            for (v in verified) {
                append(TrackArtistCredit(v.name, v.id, verified = true))
            }
        } else {
            for (v in verified) {
                append(TrackArtistCredit(v.name, v.id, verified = true))
            }
        }

        if (credits.isEmpty() && parentArtist != null && !isUnknownArtist(parentArtist.name)) {
            val verifiedParent = CanonicalArtistIdentity.isVerifiedBrowseId(parentArtist)
            append(
                TrackArtistCredit(
                    name = parentArtist.name,
                    browseId = if (verifiedParent) parentArtist.id else "",
                    verified = verifiedParent
                )
            )
        }
        return CanonicalArtistIdentity.repairCredits(credits)
    }

    private fun headerLinkedArtists(textObj: JSONObject?): List<CatalogArtist> = runs(textObj).mapNotNull { row ->
        val target = endpoint(row.optJSONObject("navigationEndpoint")) ?: return@mapNotNull null
        val id = verifiedArtistBrowseId(target)
        val name = string(row, "text").trim()
        if (!isUnknownArtist(name) && id.isNotBlank()) {
            CanonicalArtistIdentity.registerVerifiedArtist(
                CatalogArtist(id, name, provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
            )
        } else null
    }.distinctBy { it.id }

    private fun albumHeaderArtists(root: JSONObject, isAlbumCollection: Boolean): List<CatalogArtist> {
        var header: JSONObject? = null
        for (section in listOf(root.opt("header"), root.opt("contents"))) {
            if (header != null) break
            walk(section, {}) { node ->
                if (node.has("musicShelfRenderer") || node.has("musicPlaylistShelfRenderer") || node.has("musicCarouselShelfRenderer")) {
                    return@walk false
                }
                val editable = node.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")
                val found = node.optJSONObject("musicResponsiveHeaderRenderer")
                    ?: node.optJSONObject("musicDetailHeaderRenderer")
                    ?: editable?.optJSONObject("musicResponsiveHeaderRenderer")
                    ?: editable?.optJSONObject("musicDetailHeaderRenderer")
                if (found != null && header == null) header = found
                found == null
            }
        }
        val albumHeader = header ?: return emptyList()
        val subtitleObj = albumHeader.optJSONObject("subtitle")
        val subtitleSegments = text(subtitleObj).split('•', '·').map { it.trim().lowercase() }
        val looksLikeAlbum = isAlbumCollection || subtitleSegments.any { it in albumTypeLabels }
        if (!looksLikeAlbum) return emptyList()

        val strapline = albumHeader.optJSONObject("straplineTextOne")
        val straplineLinked = headerLinkedArtists(strapline)
        val straplineFallback = extractArtistsFromTextObject(strapline).filterNot(::isUnknownArtist)
        if (straplineLinked.isNotEmpty()) {
            if (straplineFallback.size > straplineLinked.size &&
                straplineLinked.all { credit -> straplineFallback.any { CatalogNames.same(it, credit.name) } }) {
                return straplineFallback.map { name ->
                    straplineLinked.firstOrNull { CatalogNames.same(it.name, name) } ?: CatalogArtist("", name)
                }
            }
            return straplineLinked
        }
        if (straplineFallback.isNotEmpty()) return straplineFallback.map { CatalogArtist("", it) }

        val subtitleLinked = headerLinkedArtists(subtitleObj)
        if (subtitleLinked.isNotEmpty()) return subtitleLinked
        return extractArtistsFromTextObject(subtitleObj).filterNot(::isUnknownArtist).map { CatalogArtist("", it) }
    }

    internal fun collection(value: JSONObject, country: String, language: String): CatalogDestination? {
        val target = browseEndpoint(value) ?: return null
        val id = string(target, "browseId")
        val name = text(title(value))
        if (id.isBlank() || name.isBlank()) return null
        val type = pageType(target)
        val params = nullable(target, "params")
        return when {
            type == "MUSIC_PAGE_TYPE_ALBUM" || id.startsWith("MPRE") || id.startsWith("OLAK5uy_") -> {
                val linked = artists(value)
                val albumArtists = linked.ifEmpty {
                    fallbackArtistNames(value).filterNot(::isUnknownArtist).map { CatalogArtist("", it) }
                }
                CatalogDestination.Album(CatalogAlbum(id, name, albumArtists, thumbnail(value), "",
                    CatalogProvider.YOUTUBE_MUSIC, params, country, language))
            }
            type == "MUSIC_PAGE_TYPE_PLAYLIST" || id.startsWith("VL") ->
                CatalogDestination.Playlist(CatalogPlaylist(id, name, thumbnail(value),
                    CatalogProvider.YOUTUBE_MUSIC, params, country, language))
            else -> null
        }
    }

    private fun twoRowTrack(value: JSONObject, parentArtist: CatalogArtist? = null): MusicTrack? {
        val playButton = value.optJSONObject("overlay")?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")?.optJSONObject("musicPlayButtonRenderer")
        val commands = listOf(value.optJSONObject("navigationEndpoint"), playButton?.optJSONObject("playNavigationEndpoint")) +
            runs(title(value)).map { it.optJSONObject("navigationEndpoint") }
        val id = commands.firstNotNullOfOrNull { command ->
            val watch = command?.optJSONObject("watchEndpoint")
                ?: command?.optJSONObject("innertubeCommand")?.optJSONObject("watchEndpoint")
            watch?.let { nullable(it, "videoId") }?.takeIf(YouTubeAudioStreamService::isVideoId)
        } ?: return null
        val name = text(title(value))
        if (!YouTubeAudioStreamService.isVideoId(id) || name.isBlank()) return null
        val trackCredits = trackArtistCredits(value, parentArtist)
        val verifiedNames = trackCredits.filter { it.verified }.map { it.name }.distinctBy(CatalogNames::normalize)
        val display = trackCredits.map { it.name }.distinctBy(CatalogNames::normalize)
        if (trackCredits.isNotEmpty()) {
            CanonicalArtistIdentity.registerTrackCredits("yt_$id", trackCredits)
        }
        return MusicTrack("yt_$id", name, display.joinToString(", ").ifBlank { "Unknown" }, "Unknown",
            0, thumbnail(value), "", bitrateKbps = 0, qualityBadge = "", source = "YouTube Music",
            primaryArtists = verifiedNames.ifEmpty { display },
            originalProviderTitle = name, singers = singerCredits(display, verifiedNames),
            artistCredits = trackCredits)
    }
    private fun containerToken(value: JSONObject): String? {
        val continuations = value.optJSONArray("continuations")
        for (index in 0 until (continuations?.length() ?: 0)) {
            val row = continuations?.optJSONObject(index)
            val data = row?.optJSONObject("nextContinuationData") ?: row?.optJSONObject("reloadContinuationData")
            data?.let { nullable(it, "continuation") }?.let { return it }
        }
        val contents = value.optJSONArray("contents") ?: value.optJSONArray("items") ?: value.optJSONArray("continuationItems")
        for (index in 0 until (contents?.length() ?: 0)) {
            val row = contents?.optJSONObject(index)?.optJSONObject("continuationItemRenderer") ?: continue
            val target = row.optJSONObject("continuationEndpoint")
            (target?.optJSONObject("continuationCommand") ?: target?.optJSONObject("innertubeCommand")
                ?.optJSONObject("continuationCommand"))?.let { nullable(it, "token") }?.let { return it }
        }
        return null
    }

    private fun exploreShelfLink(shelf: JSONObject): ExploreShelfLink? {
        val header = shelf.optJSONObject("header")
        val renderer = header?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
            ?: header?.optJSONObject("gridHeaderRenderer")
        val button = (renderer?.optJSONObject("moreContentButton") ?: shelf.optJSONObject("moreContentButton"))
            ?.optJSONObject("buttonRenderer")
        val target = endpoint(shelf.optJSONObject("bottomEndpoint"))
            ?: endpoint(button?.optJSONObject("navigationEndpoint"))
            ?: endpoint(button?.optJSONObject("command")) ?: return null
        val id = nullable(target, "browseId")?.takeIf { it.startsWith("FEmusic_") } ?: return null
        return ExploreShelfLink(id, nullable(target, "params"))
    }

    private fun trackAlbum(value: JSONObject, country: String, language: String): CatalogAlbum? {
        val columns = value.optJSONArray("flexColumns")
        val labels = runs(value.optJSONObject("subtitle")) + (1 until (columns?.length() ?: 0)).flatMap {
            runs(columns?.optJSONObject(it)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
        }
        for (label in labels) {
            val target = endpoint(label.optJSONObject("navigationEndpoint")) ?: continue
            val id = string(target, "browseId")
            val name = string(label, "text")
            if (name.isNotBlank() && (id.startsWith("MPRE") || id.startsWith("OLAK5uy_") ||
                    id.isNotBlank() && pageType(target) == "MUSIC_PAGE_TYPE_ALBUM")) {
                return CatalogAlbum(id, name, emptyList(),
                    thumbnail(value, squareOnly = true), "", CatalogProvider.YOUTUBE_MUSIC,
                    nullable(target, "params"), country, language)
            }
        }
        return null
    }

    fun page(root: JSONObject, country: String, language: String, collectionOnly: Boolean = false,
        isAlbumCollection: Boolean = false, exploreShelves: Boolean = false, checkpoint: () -> Unit = {}): CatalogPage {
        validate(root)
        val headerArtists = if (collectionOnly) albumHeaderArtists(root, isAlbumCollection) else emptyList()
        val headerArtistText = headerArtists.joinToString(", ") { it.name }
        val headerCredits = headerArtists.map {
            val verified = CanonicalArtistIdentity.isVerifiedBrowseId(it)
            TrackArtistCredit(it.name, if (verified) it.id else "", verified)
        }
        val headerPrimaryArtists = headerArtists.filter { CanonicalArtistIdentity.isVerifiedBrowseId(it) }.map { it.name }
            .distinctBy(CatalogNames::normalize)
        val parentHeaderArtist = headerArtists.firstOrNull { CanonicalArtistIdentity.isVerifiedBrowseId(it) }
        val tracks = linkedMapOf<String, MusicTrack>()
        val albums = linkedMapOf<String, CatalogAlbum>()
        val linkedAlbums = linkedMapOf<String, CatalogAlbum>()
        val playlists = linkedMapOf<String, CatalogPlaylist>()
        val shelfLinks = linkedSetOf<ExploreShelfLink>()
        var continuation: String? = null
        var shelfContinuation: String? = null
        val shelves = listOf("musicCarouselShelfRenderer", "musicCarouselShelfContinuation",
            "musicShelfRenderer", "musicShelfContinuation", "gridRenderer", "gridContinuation")
        val roots = listOf("contents", "continuationContents", "onResponseReceivedActions",
            "onResponseReceivedCommands", "onResponseReceivedEndpoints")
        roots.forEach { key -> walk(root.opt(key), checkpoint) { node ->
            if (collectionOnly && node.has("musicCarouselShelfRenderer")) return@walk false
            val containers = if (collectionOnly) listOf("musicPlaylistShelfRenderer", "musicPlaylistShelfContinuation",
                "musicShelfRenderer", "musicShelfContinuation", "appendContinuationItemsAction")
                else listOf("sectionListRenderer", "sectionListContinuation", "appendContinuationItemsAction")
            if (continuation == null) for (name in containers) node.optJSONObject(name)?.let {
                continuation = containerToken(it)
            }
            if (exploreShelves && !collectionOnly) for (name in shelves) node.optJSONObject(name)?.let { shelf ->
                if (shelfContinuation == null) shelfContinuation = containerToken(shelf)
                exploreShelfLink(shelf)?.let(shelfLinks::add)
            }
            val item = node.optJSONObject("musicTwoRowItemRenderer") ?: node.optJSONObject("musicResponsiveListItemRenderer")
            val destination = if (item != null && !collectionOnly) collection(item, country, language) else null
            if (destination != null) {
                when (destination) {
                    is CatalogDestination.Album -> destination.album.let { albums.putIfAbsent("${it.id}|${it.browseParams.orEmpty()}", it) }
                    is CatalogDestination.Playlist -> destination.playlist.let { playlists.putIfAbsent("${it.id}|${it.browseParams.orEmpty()}", it) }
                    else -> Unit
                }
            }
            val parsedSong = if (exploreShelves && destination != null) null else
                YouTubeMusicApiService.parseAnyRenderer(node, parentHeaderArtist)
                    ?: node.optJSONObject("musicTwoRowItemRenderer")?.let { twoRowTrack(it, parentHeaderArtist) }
            if (parsedSong != null) {
                val resolvedSong = if (headerArtistText.isNotBlank() && isUnknownArtist(parsedSong.artist)) {
                    val mergedCredits = CanonicalArtistIdentity.mergeTrackArtistCredits(parsedSong.artistCredits, headerCredits)
                    if (mergedCredits.isNotEmpty()) CanonicalArtistIdentity.registerTrackCredits(parsedSong.id, mergedCredits)
                    parsedSong.copy(
                        artist = headerArtistText,
                        primaryArtists = parsedSong.primaryArtists.ifEmpty { headerPrimaryArtists },
                        artistCredits = mergedCredits
                    )
                } else parsedSong
                val normalized = resolvedSong.copy(audioUrl = "", bitrateKbps = 0, qualityBadge = "")
                val existing = tracks[normalized.id]
                tracks[normalized.id] = if (existing == null) normalized else TrackMetadataMerger.merge(existing, normalized)
                if (exploreShelves && item != null) trackAlbum(item, country, language)?.let {
                    linkedAlbums.putIfAbsent(it.id, it)
                }
            }
            // A renderer's inner metadata can contain the same endpoint again.
            !(node.has("musicResponsiveListItemRenderer") || node.has("musicTwoRowItemRenderer") ||
                node.has("playlistVideoRenderer") || node.has("playlistPanelVideoRenderer"))
        } }
        return CatalogPage(tracks.values.toList(), albums.values.ifEmpty { linkedAlbums.values }.toList(),
            playlists = playlists.values.toList(), exploreShelfLinks = shelfLinks.toList(),
            browseContinuation = (continuation ?: shelfContinuation)?.let { CatalogBrowseContinuation("", null, it, country, language) })
    }

    private fun subtitleSaysArtist(item: JSONObject): Boolean {
        val subtitle = text(item.optJSONObject("subtitle"))
        val flex1 = text(item.optJSONArray("flexColumns")?.optJSONObject(1)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
        val combined = listOf(subtitle, flex1).filter { it.isNotBlank() }.joinToString(" • ")
        return combined.split('•', '·').any { it.trim().equals("Artist", ignoreCase = true) }
    }

    /**
     * Strict YouTube Music artist verification: a bare "UC" prefix or "Artist" subtitle alone
     * is NEVER sufficient proof. Requires explicit `MUSIC_PAGE_TYPE_ARTIST`, or an already-verified
     * canonical registry entry when the endpoint omits pageType.
     */
    private fun isSearchArtist(
        target: JSONObject,
        id: String,
        name: String,
        allowSubtitleArtist: Boolean = false,
        item: JSONObject? = null
    ): Boolean {
        if (isUnknownArtist(name) || !CanonicalArtistIdentity.isValidBrowseIdFormat(id)) return false
        val type = pageType(target)
        val providerVerified = type == "MUSIC_PAGE_TYPE_ARTIST" ||
            (type.isEmpty() && CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(id))
        if (!providerVerified) return false
        if (CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName(name, providerVerified = true) ||
            CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit(name, id)
        ) return false
        return true
    }

    private val artistShelfTitles = setOf("artists", "artist", "artistas", "artistes", "künstler", "artisti")

    private fun isArtistShelfTitle(title: String): Boolean =
        title.trim().lowercase(java.util.Locale.ROOT) in artistShelfTitles

    private fun isUnverifiedArtistCandidate(
        target: JSONObject,
        id: String,
        name: String,
        inArtistsShelf: Boolean,
        isTopCandidate: Boolean,
        requestedCategory: String?,
        item: JSONObject?
    ): Boolean {
        if (isUnknownArtist(name) || !CanonicalArtistIdentity.isValidBrowseIdFormat(id)) return false
        if (CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName(name) ||
            CanonicalArtistIdentity.isMalformedCombinedArtistName(name)
        ) return false
        val type = pageType(target)
        // Explicit non-artist pageTypes (e.g. USER_CHANNEL, ALBUM, PLAYLIST) are never artist candidates.
        if (type.isNotEmpty()) return false
        return inArtistsShelf ||
            requestedCategory == "Artists" ||
            (isTopCandidate && item != null && subtitleSaysArtist(item))
    }

    internal data class UnfilteredSearchResult(
        val topResultTrack: MusicTrack? = null,
        val topResultDestination: CatalogDestination? = null,
        val nativeTopResults: List<NativeSearchResult> = emptyList(),
        val tracks: List<MusicTrack> = emptyList(),
        val albums: List<CatalogAlbum> = emptyList(),
        val artists: List<CatalogArtist> = emptyList(),
        val playlists: List<CatalogPlaylist> = emptyList(),
        val catalogueSongIds: Set<String> = emptySet(),
        val ambiguousTrackIds: Set<String> = emptySet(),
        val videoIds: Set<String> = emptySet(),
        val continuations: Map<String, String> = emptyMap(),
        val unverifiedArtistCandidates: List<CatalogArtist> = emptyList(),
        val unverifiedTopArtistCandidate: CatalogArtist? = null,
        val artistOrder: List<String> = emptyList()
    ) {
        fun continuationFor(category: String): String? =
            continuations[category]

        fun toCatalogPage(): CatalogPage = CatalogPage(
            tracks = tracks,
            albums = albums,
            artists = artists,
            playlists = playlists,
            nativeTopResults = nativeTopResults
        )
    }

    /**
     * Parses YouTube Music's native unfiltered search response ("searchAll") in a single pass,
     * extracting native top results, verified catalogue tracks (excluding OMV/UGC/ordinary videos),
     * verified YouTube Music artists, albums, playlists, and inheriting parent artist context
     * on nested song rows.
     */
    internal fun parseUnfilteredSearch(
        root: JSONObject,
        country: String = "US",
        language: String = "en",
        requestedCategory: String? = null,
        checkpoint: () -> Unit = {}
    ): UnfilteredSearchResult {
        validate(root)
        var topTrack: MusicTrack? = null
        var topDestination: CatalogDestination? = null
        val nativeTopResults = mutableListOf<NativeSearchResult>()
        val nativeTopKeys = linkedSetOf<String>()
        val tracks = linkedMapOf<String, MusicTrack>()
        val catalogueSongIds = linkedSetOf<String>()
        val ambiguousTrackIds = linkedSetOf<String>()
        val videoIds = linkedSetOf<String>()
        val continuations = linkedMapOf<String, String>()
        val albums = linkedMapOf<String, CatalogAlbum>()
        val linkedAlbums = linkedMapOf<String, CatalogAlbum>()
        val primaryArtists = linkedMapOf<String, CatalogArtist>()
        val linkedArtists = linkedMapOf<String, CatalogArtist>()
        val unverifiedArtists = linkedMapOf<String, CatalogArtist>()
        var unverifiedTopArtist: CatalogArtist? = null
        val artistOrder = linkedSetOf<String>()
        val playlists = linkedMapOf<String, CatalogPlaylist>()

        fun recordNativeTop(entry: NativeSearchResult) {
            val key = entry.track?.let { "track:${it.id}" } ?: entry.destination?.let { "dest:${it.key}" } ?: return
            if (nativeTopKeys.add(key)) nativeTopResults.add(entry)
        }

        fun updateNativeTopTrack(updated: MusicTrack) {
            for (index in nativeTopResults.indices) {
                if (nativeTopResults[index].track?.id == updated.id) {
                    nativeTopResults[index] = NativeSearchResult(track = updated)
                }
            }
        }

        fun recordTrack(parsed: MusicTrack, row: JSONObject, isTopCandidate: Boolean = false, fromCardSong: Boolean = false): MusicTrack? {
            val verdict = classifyYouTubeTrack(row, parsed)
            if (verdict == YouTubeTrackVerdict.REJECTED_VIDEO) {
                videoIds.add(parsed.id)
                return null
            }
            val cleaned = parsed.copy(audioUrl = "", bitrateKbps = 0, qualityBadge = "")
            val merged = tracks[cleaned.id]?.let { TrackMetadataMerger.merge(it, cleaned) } ?: cleaned
            tracks[merged.id] = merged
            if (merged.artistCredits.isNotEmpty()) {
                CanonicalArtistIdentity.registerTrackCredits(merged.id, merged.artistCredits)
            }
            when (verdict) {
                YouTubeTrackVerdict.VERIFIED_CATALOGUE_SONG -> {
                    catalogueSongIds.add(merged.id)
                    ambiguousTrackIds.remove(merged.id)
                }
                YouTubeTrackVerdict.AMBIGUOUS -> {
                    if (merged.id !in catalogueSongIds) ambiguousTrackIds.add(merged.id)
                }
                YouTubeTrackVerdict.REJECTED_VIDEO -> Unit
            }
            val credits = verifiedArtistCredits(row)
            trackAlbum(row, country, language)?.let {
                linkedAlbums.putIfAbsent(it.id, it.copy(artists = credits))
            }
            credits.forEach { linkedArtists.putIfAbsent(it.id, it) }
            updateNativeTopTrack(merged)
            if (isTopCandidate) {
                recordNativeTop(NativeSearchResult(track = merged))
            }
            return merged
        }

        fun parseCardTopTrack(card: JSONObject): MusicTrack? {
            val onTap = card.optJSONObject("onTap")
            val titleRuns = runs(card.optJSONObject("title"))
            val buttonCommands = buildList {
                val buttons = card.optJSONArray("buttons")
                for (i in 0 until (buttons?.length() ?: 0)) {
                    val btn = buttons?.optJSONObject(i)?.optJSONObject("buttonRenderer") ?: continue
                    btn.optJSONObject("command")?.let(::add)
                    btn.optJSONObject("navigationEndpoint")?.let(::add)
                }
            }
            val commands = listOfNotNull(onTap) + titleRuns.mapNotNull { it.optJSONObject("navigationEndpoint") } + buttonCommands
            val videoId = commands.firstNotNullOfOrNull { cmd ->
                val watch = cmd.optJSONObject("watchEndpoint")
                    ?: cmd.optJSONObject("innertubeCommand")?.optJSONObject("watchEndpoint")
                watch?.let { nullable(it, "videoId") }?.takeIf(YouTubeAudioStreamService::isVideoId)
            } ?: return null
            val name = text(card.optJSONObject("title"))
            if (name.isBlank()) return null
            val trackCredits = trackArtistCredits(card)
            val verifiedNames = trackCredits.filter { it.verified }.map { it.name }.distinctBy(CatalogNames::normalize)
            val display = trackCredits.map { it.name }.distinctBy(CatalogNames::normalize)
            val subtitleText = text(card.optJSONObject("subtitle"))
            val durationMs = Regex("""\b(\d{1,2}):(\d{2})(?::(\d{2}))?\b""").find(subtitleText)?.let { m ->
                val parts = m.groupValues.drop(1).filter { it.isNotBlank() }.mapNotNull { it.toLongOrNull() }
                when (parts.size) {
                    2 -> (parts[0] * 60 + parts[1]) * 1000L
                    3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
                    else -> 0L
                }
            } ?: 0L
            val albumName = trackAlbum(card, country, language)?.title.orEmpty().ifBlank { "Single" }
            val track = MusicTrack(
                id = "yt_$videoId",
                title = name,
                artist = display.joinToString(", ").ifBlank { "Unknown" },
                album = albumName,
                durationMs = durationMs,
                coverUrl = thumbnail(card),
                audioUrl = "",
                bitrateKbps = 0,
                qualityBadge = "",
                source = "YouTube Music",
                primaryArtists = verifiedNames.ifEmpty { display },
                originalProviderTitle = name,
                singers = singerCredits(display, verifiedNames),
                artistCredits = trackCredits
            )
            val isExplicitSongLabel = subtitleText.split('•', '·').any { it.trim().equals("Song", ignoreCase = true) }
            return recordTrack(track, card, isTopCandidate = true, fromCardSong = isExplicitSongLabel)
        }

        fun parseListOrTwoRow(
            listItem: JSONObject?,
            twoRow: JSONObject?,
            parentArtist: CatalogArtist?,
            isTopCandidate: Boolean,
            inArtistsShelf: Boolean = false
        ) {
            val item = listItem ?: twoRow ?: return
            val destination = collection(item, country, language)
            val target = browseEndpoint(item)
            val id = target?.let { string(it, "browseId") }.orEmpty()
            val name = text(title(item))
            val allowArtistSubtitle = requestedCategory == "Artists" || isTopCandidate || inArtistsShelf

            when {
                destination is CatalogDestination.Album -> {
                    albums.putIfAbsent(destination.album.id, destination.album)
                    if (isTopCandidate) recordNativeTop(NativeSearchResult(destination = destination))
                }
                destination is CatalogDestination.Playlist -> {
                    if (!destination.playlist.isAppLikedSongs()) {
                        playlists.putIfAbsent(destination.playlist.id, destination.playlist)
                        if (isTopCandidate) recordNativeTop(NativeSearchResult(destination = destination))
                    }
                }
                target != null && isSearchArtist(target, id, name, allowSubtitleArtist = allowArtistSubtitle, item = item) -> {
                    val artist = CanonicalArtistIdentity.registerVerifiedArtist(
                        CatalogArtist(id, name, image = thumbnail(item), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                    )
                    primaryArtists.putIfAbsent(artist.id, artist)
                    artistOrder.add(artist.id)
                    if (isTopCandidate) recordNativeTop(NativeSearchResult(destination = CatalogDestination.Artist(artist)))
                }
                target != null && isUnverifiedArtistCandidate(target, id, name, inArtistsShelf, isTopCandidate, requestedCategory, item) -> {
                    // Preserve legitimate artist candidates whose endpoint omits MUSIC_PAGE_TYPE_ARTIST
                    // as unverified (verified = false) so CatalogRepository verifies them boundedly
                    // before admitting them as verified artists.
                    val candidate = CatalogArtist(
                        id = CanonicalArtistIdentity.canonicalBrowseId(id),
                        name = CatalogNames.clean(name).trim(),
                        image = thumbnail(item),
                        provider = CatalogProvider.YOUTUBE_MUSIC,
                        verified = false
                    )
                    unverifiedArtists.putIfAbsent(candidate.id, candidate)
                    artistOrder.add(candidate.id)
                    if (inArtistsShelf) {
                        primaryArtists.putIfAbsent(candidate.id, candidate)
                    }
                    if (isTopCandidate && unverifiedTopArtist == null) {
                        unverifiedTopArtist = candidate
                    }
                }
                else -> {
                    val parsedTrack = if (listItem != null) {
                        YouTubeMusicApiService.parseListItemRenderer(listItem, parentArtist = parentArtist)
                    } else {
                        twoRow?.let { twoRowTrack(it, parentArtist = parentArtist) }
                    }
                    if (parsedTrack != null) {
                        recordTrack(parsedTrack, item, isTopCandidate = isTopCandidate)
                    }
                }
            }
        }

        fun category(item: JSONObject): String? {
            val target = browseEndpoint(item)
            val id = target?.let { string(it, "browseId") }.orEmpty()
            val type = target?.let(::pageType)
            return when {
                type == "MUSIC_PAGE_TYPE_ALBUM" || id.startsWith("MPRE") || id.startsWith("OLAK5uy_") -> "Albums"
                type == "MUSIC_PAGE_TYPE_PLAYLIST" || id.startsWith("VL") || id.startsWith("PL") -> "Playlists"
                target != null && (
                    isSearchArtist(target, id, text(title(item)), allowSubtitleArtist = requestedCategory == "Artists", item = item) ||
                        (type.isNullOrEmpty() && id.startsWith("UC") && (requestedCategory == "Artists" || subtitleSaysArtist(item)))
                    ) -> "Artists"
                youtubeMusicVideoType(item) == YOUTUBE_AUDIO_TRACK -> "Tracks"
                youtubeMusicVideoType(item).isNotBlank() -> null // Never expose Videos continuation in music search
                item.has("playlistItemData") && trackAlbum(item, country, language) != null -> "Tracks"
                else -> null
            }
        }
        fun commandToken(command: JSONObject?, depth: Int = 0): String? {
            if (command == null || depth > 6) return null
            command.optJSONObject("continuationCommand")?.let { nullable(it, "token") }?.let { return it }
            for (key in listOf("innertubeCommand", "continuationEndpoint", "command", "onTap",
                "button", "buttonViewModel", "buttonRenderer")) {
                commandToken(command.optJSONObject(key), depth + 1)?.let { return it }
            }
            val commands = command.optJSONObject("commandExecutorCommand")?.optJSONArray("commands")
            return (0 until (commands?.length() ?: 0)).firstNotNullOfOrNull {
                commandToken(commands?.optJSONObject(it), depth + 1)
            }
        }

        fun rememberContinuation(container: JSONObject) {
            val rows = container.optJSONArray("contents") ?: container.optJSONArray("continuationItems")
                ?: container.optJSONArray("items")
            val token = YouTubeMusicApiService.extractContinuationToken(container)
                ?: (0 until (rows?.length() ?: 0)).firstNotNullOfOrNull { index ->
                    val row = rows?.optJSONObject(index)
                    commandToken(row?.optJSONObject("continuationItemRenderer")
                        ?: row?.optJSONObject("continuationItemViewModel"))
                } ?: return
            val label = text(container.optJSONObject("title")).lowercase(java.util.Locale.ROOT)
            if (label == "videos") return
            val kinds = (0 until (rows?.length() ?: 0)).mapNotNull { index ->
                val row = rows?.optJSONObject(index)
                val item = row?.optJSONObject("musicResponsiveListItemRenderer")
                    ?: row?.optJSONObject("musicTwoRowItemRenderer")
                item?.let(::category)
            }.distinct()
            val kind = kinds.singleOrNull() ?: if (kinds.isEmpty()) {
                when (label) {
                    "songs" -> "Tracks"
                    "artists" -> "Artists"
                    "albums" -> "Albums"
                    "playlists", "community playlists", "featured playlists" -> "Playlists"
                    else -> requestedCategory?.takeUnless { it.equals("Videos", ignoreCase = true) }
                }
            } else null
            if (kind != null && !kind.equals("Videos", ignoreCase = true)) continuations.putIfAbsent(kind, token)
        }

        val sections = listOf("contents", "continuationContents", "onResponseReceivedActions",
            "onResponseReceivedCommands", "onResponseReceivedEndpoints")
        val containers = listOf("musicShelfRenderer", "musicShelfContinuation", "sectionListContinuation",
            "musicPlaylistShelfContinuation", "gridContinuation", "appendContinuationItemsAction",
            "appendContinuationItemsCommand", "reloadContinuationItemsAction", "reloadContinuationItemsCommand")
        for (section in sections) walk(root.opt(section), checkpoint) { node ->
            containers.forEach { key -> node.optJSONObject(key)?.let(::rememberContinuation) }

            val card = node.optJSONObject("musicCardShelfRenderer")
            if (card != null) {
                val cardTarget = browseEndpoint(card) ?: endpoint(card.optJSONObject("onTap"))
                val cardId = cardTarget?.let { string(it, "browseId") }.orEmpty()
                val cardTitle = text(card.optJSONObject("title"))
                val cardCollection = collection(card, country, language)
                var cardParentArtist: CatalogArtist? = null
                when {
                    cardCollection is CatalogDestination.Album -> {
                        albums.putIfAbsent(cardCollection.album.id, cardCollection.album)
                        cardParentArtist = cardCollection.album.artists.firstOrNull { CanonicalArtistIdentity.isVerifiedBrowseId(it) }
                        if (topDestination == null && topTrack == null) topDestination = cardCollection
                        recordNativeTop(NativeSearchResult(destination = cardCollection))
                    }
                    cardCollection is CatalogDestination.Playlist -> {
                        if (!cardCollection.playlist.isAppLikedSongs()) {
                            playlists.putIfAbsent(cardCollection.playlist.id, cardCollection.playlist)
                            if (topDestination == null && topTrack == null) topDestination = cardCollection
                            recordNativeTop(NativeSearchResult(destination = cardCollection))
                        }
                    }
                    cardTarget != null && isSearchArtist(cardTarget, cardId, cardTitle, allowSubtitleArtist = true, item = card) -> {
                        val artist = CanonicalArtistIdentity.registerVerifiedArtist(
                            CatalogArtist(cardId, cardTitle, image = thumbnail(card), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                        )
                        cardParentArtist = artist
                        primaryArtists.putIfAbsent(artist.id, artist)
                        artistOrder.add(artist.id)
                        val dest = CatalogDestination.Artist(artist)
                        if (topDestination == null && topTrack == null) topDestination = dest
                        recordNativeTop(NativeSearchResult(destination = dest))
                    }
                    cardTarget != null && isUnverifiedArtistCandidate(cardTarget, cardId, cardTitle, inArtistsShelf = false, isTopCandidate = true, requestedCategory = requestedCategory, item = card) -> {
                        val candidate = CatalogArtist(
                            id = CanonicalArtistIdentity.canonicalBrowseId(cardId),
                            name = CatalogNames.clean(cardTitle).trim(),
                            image = thumbnail(card),
                            provider = CatalogProvider.YOUTUBE_MUSIC,
                            verified = false
                        )
                        unverifiedArtists.putIfAbsent(candidate.id, candidate)
                        artistOrder.add(candidate.id)
                        if (unverifiedTopArtist == null) unverifiedTopArtist = candidate
                    }
                    else -> {
                        parseCardTopTrack(card)?.let { parsed ->
                            if (topTrack == null && topDestination == null) topTrack = parsed
                        }
                    }
                }
                // Parse nested items inside the top card with parentArtist context so nested songs
                // never fall back to "Unknown" when YouTube Music omits the artist column.
                val cardContents = card.optJSONArray("contents")
                for (i in 0 until (cardContents?.length() ?: 0)) {
                    val nested = cardContents?.optJSONObject(i) ?: continue
                    val nestedList = nested.optJSONObject("musicResponsiveListItemRenderer")
                    val nestedTwoRow = nested.optJSONObject("musicTwoRowItemRenderer")
                    if (nestedList != null || nestedTwoRow != null) {
                        parseListOrTwoRow(nestedList, nestedTwoRow, parentArtist = cardParentArtist, isTopCandidate = true)
                    }
                }
                return@walk false
            }

            // Skip explicit "Videos" shelves completely in music search.
            val shelf = node.optJSONObject("musicShelfRenderer")
            if (shelf != null) {
                val shelfTitle = text(shelf.optJSONObject("title")).trim()
                if (shelfTitle.equals("Videos", ignoreCase = true)) return@walk false
                if (shelfTitle.equals("Top result", ignoreCase = true) || shelfTitle.equals("Top results", ignoreCase = true)) {
                    val rows = shelf.optJSONArray("contents")
                    for (i in 0 until (rows?.length() ?: 0)) {
                        val row = rows?.optJSONObject(i) ?: continue
                        val rowList = row.optJSONObject("musicResponsiveListItemRenderer")
                        val rowTwoRow = row.optJSONObject("musicTwoRowItemRenderer")
                        if (rowList != null || rowTwoRow != null) {
                            parseListOrTwoRow(rowList, rowTwoRow, parentArtist = null, isTopCandidate = true)
                        }
                    }
                    return@walk false
                }
                if (isArtistShelfTitle(shelfTitle)) {
                    val rows = shelf.optJSONArray("contents")
                    for (i in 0 until (rows?.length() ?: 0)) {
                        val row = rows?.optJSONObject(i) ?: continue
                        val rowList = row.optJSONObject("musicResponsiveListItemRenderer")
                        val rowTwoRow = row.optJSONObject("musicTwoRowItemRenderer")
                        if (rowList != null || rowTwoRow != null) {
                            parseListOrTwoRow(rowList, rowTwoRow, parentArtist = null, isTopCandidate = false, inArtistsShelf = true)
                        }
                    }
                    return@walk false
                }
            }

            val listItem = node.optJSONObject("musicResponsiveListItemRenderer")
            val twoRow = node.optJSONObject("musicTwoRowItemRenderer")
            if (listItem != null || twoRow != null) {
                parseListOrTwoRow(listItem, twoRow, parentArtist = null, isTopCandidate = false)
                return@walk false
            }
            true
        }

        return UnfilteredSearchResult(
            topResultTrack = topTrack?.let { tracks[it.id] ?: it },
            topResultDestination = topDestination,
            nativeTopResults = nativeTopResults.map { entry ->
                entry.track?.let { t -> NativeSearchResult(track = tracks[t.id] ?: t) } ?: entry
            },
            tracks = tracks.values.toList(),
            albums = (albums.values + linkedAlbums.values).distinctBy { it.id },
            artists = (primaryArtists.values + linkedArtists.values).distinctBy { it.id },
            playlists = playlists.values.toList(),
            catalogueSongIds = catalogueSongIds,
            ambiguousTrackIds = ambiguousTrackIds,
            videoIds = videoIds,
            continuations = continuations,
            unverifiedArtistCandidates = unverifiedArtists.values.toList(),
            unverifiedTopArtistCandidate = unverifiedTopArtist,
            artistOrder = (artistOrder + linkedArtists.keys).toList()
        )
    }

    /**
     * Parses YouTube Music's anonymous `music/get_search_suggestions` response into both
     * lightweight text autocomplete suggestions and live media preview items (capped at maxMedia).
     */
    internal fun parseSearchSuggestions(
        query: String,
        root: JSONObject,
        country: String = "US",
        language: String = "en",
        maxText: Int = 8,
        maxMedia: Int = 15
    ): com.example.search.SearchSuggestionsSnapshot {
        val textSuggestions = linkedMapOf<String, com.example.search.SearchTextSuggestion>()
        val mediaItems = linkedMapOf<String, com.example.search.SearchLiveMediaItem>()

        walk(root.opt("contents"), {}) { node ->
            val suggestionRenderer = node.optJSONObject("searchSuggestionRenderer")
                ?: node.optJSONObject("historySuggestionRenderer")
            if (suggestionRenderer != null) {
                val raw = text(suggestionRenderer.optJSONObject("suggestion"))
                    .ifBlank {
                        suggestionRenderer.optJSONObject("navigationEndpoint")
                            ?.optJSONObject("searchEndpoint")
                            ?.optString("query")
                            .orEmpty()
                    }
                    .trim()
                val key = CatalogNames.normalize(raw)
                if (raw.isNotBlank() && key.isNotBlank() && textSuggestions.size < maxText) {
                    textSuggestions.putIfAbsent(key, com.example.search.SearchTextSuggestion(text = raw, isRecent = false))
                }
                return@walk false
            }

            val item = node.optJSONObject("musicResponsiveListItemRenderer") ?: return@walk true
            if (mediaItems.size >= maxMedia) return@walk false

            val destination = collection(item, country, language)
            val target = browseEndpoint(item)
            val id = target?.let { string(it, "browseId") }.orEmpty()
            val name = text(title(item))

            when {
                destination is CatalogDestination.Album -> {
                    val album = destination.album
                    val itemKey = "album:${album.id}"
                    val artistLine = album.artists.joinToString(", ") { it.name }
                    val subtitle = listOfNotNull(artistLine.takeIf { it.isNotBlank() }, "Album").joinToString(" • ")
                    mediaItems.putIfAbsent(
                        itemKey,
                        com.example.search.SearchLiveMediaItem(
                            key = itemKey,
                            kind = com.example.search.SearchMediaKind.ALBUM,
                            title = album.title,
                            subtitle = subtitle,
                            artworkUrl = album.image,
                            destination = destination
                        )
                    )
                }
                target != null && isSearchArtist(target, id, name, allowSubtitleArtist = true, item = item) -> {
                    val artist = CanonicalArtistIdentity.canonicalize(
                        CanonicalArtistIdentity.registerVerifiedArtist(
                            CatalogArtist(id, name, image = thumbnail(item), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                        )
                    )
                    if (!CanonicalArtistIdentity.isVerifiedBrowseId(artist)) return@walk false
                    val itemKey = "artist:${artist.id}"
                    mediaItems.putIfAbsent(
                        itemKey,
                        com.example.search.SearchLiveMediaItem(
                            key = itemKey,
                            kind = com.example.search.SearchMediaKind.ARTIST,
                            title = artist.name,
                            subtitle = "Artist",
                            artworkUrl = artist.image,
                            destination = CatalogDestination.Artist(artist)
                        )
                    )
                }
                else -> {
                    YouTubeMusicApiService.parseListItemRenderer(item)?.let { parsed ->
                        if (classifyYouTubeTrack(item, parsed) != YouTubeTrackVerdict.VERIFIED_CATALOGUE_SONG) return@let
                        val track = parsed.copy(audioUrl = "", bitrateKbps = 0, qualityBadge = "")
                        val itemKey = "song:${track.id}"
                        val subtitle = listOfNotNull(
                            track.artist.takeIf { it.isNotBlank() && !isUnknownArtist(it) },
                            "Song"
                        ).joinToString(" • ")
                        mediaItems.putIfAbsent(
                            itemKey,
                            com.example.search.SearchLiveMediaItem(
                                key = itemKey,
                                kind = com.example.search.SearchMediaKind.TRACK,
                                title = track.title,
                                subtitle = subtitle,
                                artworkUrl = track.coverUrl,
                                track = track
                            )
                        )
                    }
                }
            }
            false
        }

        return com.example.search.SearchSuggestionsSnapshot(
            query = query,
            textSuggestions = textSuggestions.values.toList(),
            mediaSuggestions = mediaItems.values.take(maxMedia),
            fromFallback = false,
            isComplete = true
        )
    }

    /** Search shelves and links on matching songs both carry real browse destinations. */
    internal fun searchEntities(root: JSONObject, checkpoint: () -> Unit = {}): CatalogPage {
        validate(root)
        val albums = linkedMapOf<String, CatalogAlbum>()
        val linkedAlbums = linkedMapOf<String, CatalogAlbum>()
        val primaryArtists = linkedMapOf<String, CatalogArtist>()
        val linkedArtists = linkedMapOf<String, CatalogArtist>()
        walk(root.opt("contents"), checkpoint) { node ->
            val card = node.optJSONObject("musicCardShelfRenderer")
            val item = card ?: node.optJSONObject("musicResponsiveListItemRenderer")
                ?: node.optJSONObject("musicTwoRowItemRenderer") ?: return@walk true
            val destination = collection(item, "US", "en")
            val target = browseEndpoint(item)
            val id = target?.let { string(it, "browseId") }.orEmpty()
            val name = text(title(item))
            when {
                destination is CatalogDestination.Album -> albums.putIfAbsent(destination.album.id, destination.album)
                target != null && isSearchArtist(target, id, name, allowSubtitleArtist = true, item = item) -> {
                    val artist = CanonicalArtistIdentity.registerVerifiedArtist(
                        CatalogArtist(id, name, image = thumbnail(item), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                    )
                    primaryArtists.putIfAbsent(artist.id, artist)
                }
                destination == null && YouTubeMusicApiService.parseAnyRenderer(node) != null -> {
                    val credits = verifiedArtistCredits(item)
                    trackAlbum(item, "US", "en")?.let { linkedAlbums.putIfAbsent(it.id, it.copy(artists = credits)) }
                    credits.forEach { linkedArtists.putIfAbsent(it.id, it) }
                }
            }
            card != null
        }
        return CatalogPage(albums = (albums.values + linkedAlbums.values).distinctBy { it.id },
            artists = (primaryArtists.values + linkedArtists.values).distinctBy { it.id })
    }

    /** Artist identity is verified before this response is parsed. Only its own
     * header supplies the portrait/counts; album and song thumbnails cannot win. */
    fun artistProfile(root: JSONObject, selected: CatalogArtist): CatalogArtistProfile {
        validate(root)
        var header: JSONObject? = null
        var isDedicatedArtistHeader = false
        for (section in listOf(root.opt("header"), root.opt("contents"))) {
            if (header != null) break
            walk(section, {}) { node ->
                val dedicated = node.optJSONObject("musicImmersiveHeaderRenderer")
                    ?: node.optJSONObject("musicVisualHeaderRenderer")
                val fallbackHeader = node.optJSONObject("musicResponsiveHeaderRenderer")
                if (dedicated != null && header == null) {
                    header = dedicated
                    isDedicatedArtistHeader = true
                } else if (fallbackHeader != null && header == null) {
                    val subSegments = text(fallbackHeader.optJSONObject("subtitle"))
                        .split('•', '·').map { it.trim().lowercase() }
                    if (subSegments.none { it in setOf("album", "single", "ep", "playlist", "podcast") }) {
                        header = fallbackHeader
                    }
                }
                header == null
            }
        }
        val artistHeader = header ?: throw IOException("Unsupported artist header")
        val name = text(artistHeader.optJSONObject("title")).ifBlank { selected.name }
        if (CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName(name, providerVerified = isDedicatedArtistHeader)) {
            throw IOException("Not a verified YouTube Music artist profile")
        }
        val cleanNameForMatch = CanonicalArtistIdentity.stripTopicSuffix(name).ifBlank { name }
        val knownNames = (listOf(selected.name) + selected.aliases)
            .map { CanonicalArtistIdentity.stripTopicSuffix(it).ifBlank { it } }
            .filterNot(::isUnknownArtist)
        val browseIdVerified = CanonicalArtistIdentity.isVerifiedBrowseId(selected)
        val nameMatches = knownNames.any {
            CatalogNames.same(it, cleanNameForMatch) || CanonicalArtistIdentity.matchesCreditAlias(it, cleanNameForMatch)
        }
        if (!nameMatches && !(browseIdVerified && isDedicatedArtistHeader)) {
            throw IOException("Artist header identity mismatch")
        }
        val portrait = artistHeader.optJSONObject("foregroundThumbnail") ?: artistHeader.optJSONObject("thumbnail")
        val image = portrait?.let { thumbnail(JSONObject().put("thumbnail", it)) }.orEmpty().ifBlank { selected.image }
        val buttons = mutableListOf<JSONObject>().apply { addAll(listOfNotNull(artistHeader.optJSONObject("subscriptionButton2")?.optJSONObject("subscribeButtonRenderer"),
            artistHeader.optJSONObject("subscriptionButton")?.optJSONObject("subscribeButtonRenderer"))) }
        val buttonViewModels = mutableListOf<JSONObject>().apply { addAll(listOfNotNull(
            artistHeader.optJSONObject("subscriptionButton2")?.optJSONObject("subscribeButtonViewModel"),
            artistHeader.optJSONObject("subscriptionButton")?.optJSONObject("subscribeButtonViewModel")
        )) }
        walk(artistHeader.opt("buttons"), {}) { node ->
            node.optJSONObject("subscribeButtonRenderer")?.let(buttons::add)
            node.optJSONObject("subscribeButtonViewModel")?.let(buttonViewModels::add)
            true
        }
        val youtubeChannelId = extractSubscribeChannelId(buttons + buttonViewModels)
        val canonicalUrl = root.optJSONObject("microformat")
            ?.optJSONObject("microformatDataRenderer")
            ?.optString("urlCanonical")
            .orEmpty()
        val canonicalUrlBrowseId = Regex("""/channel/(UC[A-Za-z0-9_-]{14,62})""")
            .find(canonicalUrl)?.groupValues?.getOrNull(1).orEmpty()
        val resolvedBrowseId = when {
            CanonicalArtistIdentity.isValidBrowseIdFormat(canonicalUrlBrowseId) -> canonicalUrlBrowseId
            isDedicatedArtistHeader && CanonicalArtistIdentity.isValidBrowseIdFormat(youtubeChannelId) -> youtubeChannelId
            CanonicalArtistIdentity.isValidBrowseIdFormat(selected.id) -> CanonicalArtistIdentity.canonicalBrowseId(selected.id)
            else -> selected.id
        }
        val hasExplicitChannelRedirect = CanonicalArtistIdentity.isValidBrowseIdFormat(selected.id) &&
            CanonicalArtistIdentity.isValidBrowseIdFormat(resolvedBrowseId) &&
            (canonicalUrlBrowseId == resolvedBrowseId || (isDedicatedArtistHeader && youtubeChannelId == resolvedBrowseId)) &&
            CanonicalArtistIdentity.canonicalBrowseId(selected.id) != CanonicalArtistIdentity.canonicalBrowseId(resolvedBrowseId)
        if (hasExplicitChannelRedirect && (nameMatches || (browseIdVerified && isDedicatedArtistHeader))) {
            CanonicalArtistIdentity.registerAliasBrowseId(selected.id, resolvedBrowseId)
        }
        val mergedAliases = (selected.aliases + selected.name)
            .filter {
                !isUnknownArtist(it) && !CanonicalArtistIdentity.isTopicArtistName(it) &&
                    !CanonicalArtistIdentity.hasExplicitMultiArtistFeatureDelimiter(it) &&
                    !CatalogNames.same(it, cleanNameForMatch)
            }
            .distinctBy(CatalogNames::normalize)
        val artist = CanonicalArtistIdentity.registerVerifiedArtist(
            selected.copy(
                id = CanonicalArtistIdentity.canonicalBrowseId(resolvedBrowseId),
                name = name,
                aliases = mergedAliases,
                image = image,
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            ),
            extraAliases = mergedAliases,
            fromProfileHeader = isDedicatedArtistHeader && !CanonicalArtistIdentity.isTopicArtistName(name)
        )
        val subscribers = buttons.firstNotNullOfOrNull { button ->
            listOf("longSubscriberCountText", "subscriberCountWithSubscribeText", "shortSubscriberCountText", "subscriberCountText")
                .firstNotNullOfOrNull { field -> text(button.optJSONObject(field)).takeIf(String::isNotBlank) }
        }.orEmpty().ifBlank { text(artistHeader.optJSONObject("subscriberCountText")) }
        var description = text(artistHeader.optJSONObject("description"))
        val songs = linkedMapOf<String, MusicTrack>()
        val releases = mutableListOf<ArtistReleaseSection>()
        val related = linkedMapOf<String, CatalogArtist>()
        var moreSongs: String? = null
        walk(root.opt("contents"), {}) { node ->
            node.optJSONObject("musicDescriptionShelfRenderer")?.let {
                text(it.optJSONObject("description")).takeIf(String::isNotBlank)?.let { body -> description = body }
            }
            node.optJSONObject("musicShelfRenderer")?.let { shelf ->
                if (moreSongs == null) moreSongs = runs(shelf.optJSONObject("title")).firstNotNullOfOrNull {
                    endpoint(it.optJSONObject("navigationEndpoint"))?.let { e -> nullable(e, "browseId") }
                }
                val rows = shelf.optJSONArray("contents")
                for (index in 0 until (rows?.length() ?: 0)) rows?.optJSONObject(index)?.let { row ->
                    YouTubeMusicApiService.parseAnyRenderer(row, parentArtist = artist)?.let { song ->
                        val cleaned = song.copy(audioUrl = "", bitrateKbps = 0, qualityBadge = "")
                        val existing = songs[cleaned.id]
                        songs[cleaned.id] = if (existing == null) cleaned else TrackMetadataMerger.merge(existing, cleaned)
                    }
                }
            }
            (node.optJSONObject("musicCarouselShelfRenderer") ?: node.optJSONObject("gridRenderer"))?.let { shelf ->
                val heading = shelf.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                    ?: shelf.optJSONObject("header")?.optJSONObject("gridHeaderRenderer")
                val label = text(heading?.optJSONObject("title"))
                val target = runs(heading?.optJSONObject("title")).firstNotNullOfOrNull { endpoint(it.optJSONObject("navigationEndpoint")) }
                    ?: heading?.optJSONObject("moreContentButton")?.optJSONObject("buttonRenderer")?.optJSONObject("navigationEndpoint")?.let(::endpoint)
                val contents = shelf.optJSONArray("contents") ?: shelf.optJSONArray("items")
                val albums = (0 until (contents?.length() ?: 0)).mapNotNull { i ->
                    val row = contents?.optJSONObject(i) ?: return@mapNotNull null
                    val item = row.optJSONObject("musicTwoRowItemRenderer") ?: row.optJSONObject("musicResponsiveListItemRenderer")
                        ?: return@mapNotNull null
                    val destination = browseEndpoint(item) ?: return@mapNotNull null
                    val id = string(destination, "browseId")
                    if (pageType(destination) == "MUSIC_PAGE_TYPE_ARTIST" && CanonicalArtistIdentity.isValidBrowseIdFormat(id)) {
                        val relatedName = text(title(item))
                        if (!isUnknownArtist(relatedName)) {
                            val relArtist = CanonicalArtistIdentity.registerVerifiedArtist(
                                CatalogArtist(id, relatedName, image = thumbnail(item), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                            )
                            related.putIfAbsent(relArtist.id, relArtist)
                        }
                        return@mapNotNull null
                    }
                    if (pageType(destination) != "MUSIC_PAGE_TYPE_ALBUM" && !id.startsWith("MPRE") && !id.startsWith("OLAK5uy_")) return@mapNotNull null
                    CatalogAlbum(id, text(title(item)), listOf(artist), thumbnail(item), text(item.optJSONObject("subtitle")),
                        CatalogProvider.YOUTUBE_MUSIC, nullable(destination, "params"))
                }.distinctBy { it.id }
                if (label.isNotBlank() && albums.isNotEmpty()) releases.add(ArtistReleaseSection(label, albums,
                    target?.let { nullable(it, "browseId") }, target?.let { nullable(it, "params") }))
            }
            true
        }
        if (!isDedicatedArtistHeader && songs.isEmpty() && releases.isEmpty() && subscribers.isBlank()) {
            throw IOException("Not a verified YouTube Music artist profile")
        }
        val monthly = listOf("monthlyListenerCount", "monthlyListeners", "monthlyAudienceCount")
            .firstNotNullOfOrNull { text(artistHeader.optJSONObject(it)).takeIf(String::isNotBlank) }
            ?: listOf("subtitle", "straplineTextOne", "straplineTextTwo").firstNotNullOfOrNull {
                text(artistHeader.optJSONObject(it)).takeIf { value ->
                    Regex("(?i)monthly (?:listeners|audience)").containsMatchIn(value)
                }
            }.orEmpty()
        return CatalogArtistProfile(artist, description, subscribers, monthly,
            songs.values.toList(), moreSongs, releases, related.values.filter { it.id != artist.id },
            youtubeChannelId = youtubeChannelId,
            isDedicatedArtistHeader = isDedicatedArtistHeader)
    }

    private fun extractSubscribeChannelId(nodes: List<JSONObject>): String {
        for (button in nodes) {
            val direct = string(button, "channelId")
            if (YouTubeArtistChannelResolver.isValidChannelId(direct)) return direct
            var nested = ""
            walk(button, {}) { node ->
                if (nested.isNotEmpty()) return@walk false
                val endpoint = node.optJSONObject("subscribeEndpoint")
                val ids = endpoint?.optJSONArray("channelIds")
                if (ids != null) {
                    for (i in 0 until ids.length()) {
                        val candidate = ids.optString(i).trim()
                        if (YouTubeArtistChannelResolver.isValidChannelId(candidate)) {
                            nested = candidate
                            return@walk false
                        }
                    }
                }
                true
            }
            if (nested.isNotEmpty()) return nested
        }
        return ""
    }

    fun artistMatches(root: JSONObject, name: String): List<CatalogArtist> {
        val matches = linkedMapOf<String, CatalogArtist>()
        walk(root, {}) { node ->
            val card = node.optJSONObject("musicCardShelfRenderer")
            val item = card ?: node.optJSONObject("musicResponsiveListItemRenderer") ?: node.optJSONObject("musicTwoRowItemRenderer")
            if (item != null) {
                val target = browseEndpoint(item) ?: card?.optJSONObject("onTap")?.let(::endpoint)
                val id = target?.let { string(it, "browseId") }.orEmpty()
                val label = text(title(item))
                if (target != null && isSearchArtist(target, id, label, allowSubtitleArtist = true, item = item) &&
                    CatalogNames.same(name, label)) {
                    matches.putIfAbsent(
                        id,
                        CatalogArtist(id, label, image = thumbnail(item), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                    )
                }
                false
            } else true
        }
        return matches.values.toList()
    }

    /**
     * Prefer a unique exact verified YouTube Music artist explicitly surfaced as the provider's
     * top result, or a unique exact artist match. For shortened names / stage names (without
     * hardcoding any artist names), accept a unique featured Top Result verified artist card
     * whose canonical name dynamically matches the requested alias via `matchesCreditAlias`.
     * Ambiguous same-name artists are NEVER merged or guessed.
     */
    internal fun artistMatch(root: JSONObject, name: String): CatalogArtist? {
        val exactMatches = artistMatches(root, name)
        if (exactMatches.size > 1) return null
        if (exactMatches.size == 1) return exactMatches.single()
        val featuredAlias = linkedMapOf<String, CatalogArtist>()
        walk(root, {}) { node ->
            val card = node.optJSONObject("musicCardShelfRenderer")
            if (card != null) {
                val target = browseEndpoint(card) ?: endpoint(card.optJSONObject("onTap"))
                val id = target?.let { string(it, "browseId") }.orEmpty()
                val label = text(title(card))
                if (target != null && isSearchArtist(target, id, label) &&
                    CanonicalArtistIdentity.matchesCreditAlias(name, label)) {
                    val canonicalId = CanonicalArtistIdentity.canonicalBrowseId(id)
                    featuredAlias[canonicalId] = CatalogArtist(
                        canonicalId,
                        label,
                        image = thumbnail(card),
                        provider = CatalogProvider.YOUTUBE_MUSIC,
                        verified = true
                    )
                }
                return@walk false
            }
            true
        }
        return featuredAlias.values.singleOrNull()
    }

    internal fun encodeArtistIdentity(artist: CatalogArtist): String = JSONObject()
        .put("identityVersion", 4)
        .put("verified", true)
        .put("id", CanonicalArtistIdentity.canonicalBrowseId(artist.id))
        .put("name", artist.name)
        .put("image", artist.image)
        .put("aliases", JSONArray(artist.aliases))
        .toString()

    internal fun decodeArtistIdentity(body: String, selected: CatalogArtist): CatalogArtist {
        val row = JSONObject(body)
        val version = row.optInt("identityVersion", 0)
        val verified = row.optBoolean("verified", false)
        val id = CanonicalArtistIdentity.canonicalBrowseId(string(row, "id"))
        val name = string(row, "name").trim()
        if (version < 4 || !verified || !CanonicalArtistIdentity.isValidBrowseIdFormat(id)) {
            throw IOException("Outdated or unverified artist identity cache")
        }
        val selectedVerified = CanonicalArtistIdentity.isVerifiedBrowseId(selected)
        val selectedCanonicalId = CanonicalArtistIdentity.canonicalBrowseId(selected.id)
        if (selectedVerified && id != selectedCanonicalId) {
            throw IOException("Cached artist identity mismatch")
        }
        val storedAliases = buildList {
            row.optJSONArray("aliases")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { !isUnknownArtist(it) }?.let(::add)
                }
            }
        }
        val candidateNames = (listOf(name) + storedAliases).filterNot(::isUnknownArtist)
        val selectedNames = (listOf(selected.name) + selected.aliases).filterNot(::isUnknownArtist)
        val nameCompatible = selectedVerified || selectedNames.any { sel ->
            candidateNames.any { cand -> CatalogNames.same(sel, cand) }
        }
        if (!nameCompatible) throw IOException("Cached artist identity mismatch")
        return CanonicalArtistIdentity.registerVerifiedArtist(
            selected.copy(
                id = id,
                name = name,
                aliases = (selected.aliases + storedAliases + selected.name)
                    .filter { !isUnknownArtist(it) && !CatalogNames.same(it, name) }
                    .distinctBy(CatalogNames::normalize),
                image = string(row, "image"),
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            )
        )
    }

    internal fun encodeArtistProfile(profile: CatalogArtistProfile): String = JSONObject().put("profileVersion", 4)
        .put("artist", JSONObject(encodeArtistIdentity(profile.artist)))
        .put("description", profile.description).put("subscribers", profile.subscriberCount)
        .put("listeners", profile.monthlyListeners).put("songs", JSONArray(RecommendationTrackCodec.encode(profile.songs)))
        .put("moreSongs", profile.moreSongsBrowseId)
        .put("youtubeChannelId", profile.youtubeChannelId)
        .put("youtubeChannelUrl", profile.youtubeChannelUrl)
        .put("releases", JSONArray(profile.releases.map { section -> JSONObject()
            .put("title", section.title).put("moreId", section.moreBrowseId).put("moreParams", section.moreParams)
            .put("page", JSONObject(encodePage(CatalogPage(albums = section.albums)))) }))
        .put("related", JSONArray(profile.relatedArtists.map { JSONObject(encodeArtistIdentity(it)) })).toString()

    internal fun decodeArtistProfile(body: String, selected: CatalogArtist): CatalogArtistProfile {
        val row = JSONObject(body)
        if (row.optInt("profileVersion", 0) < 4) {
            throw IOException("Outdated artist profile cache version")
        }
        val artist = decodeArtistIdentity(row.getJSONObject("artist").toString(), selected)
        val releases = row.optJSONArray("releases")
        val related = row.optJSONArray("related")
        return CatalogArtistProfile(artist, string(row, "description"), string(row, "subscribers"), string(row, "listeners"),
            RecommendationTrackCodec.decode(row.optJSONArray("songs")?.toString() ?: "[]", maxTracks = 100), nullable(row, "moreSongs"),
            (0 until minOf(releases?.length() ?: 0, 40)).mapNotNull { i -> releases?.optJSONObject(i)?.let {
                ArtistReleaseSection(string(it, "title"), decodePage(it.getJSONObject("page").toString(), "US", "en").albums,
                    nullable(it, "moreId"), nullable(it, "moreParams")) } },
            (0 until minOf(related?.length() ?: 0, 40)).mapNotNull { i -> related?.optJSONObject(i)?.let {
                val id = CanonicalArtistIdentity.canonicalBrowseId(string(it, "id")); val name = string(it, "name")
                val verified = it.optBoolean("verified", false)
                if (verified && CanonicalArtistIdentity.isValidBrowseIdFormat(id) && !isUnknownArtist(name)) {
                    CatalogArtist(id, name, image = string(it, "image"), provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
                } else null } },
            youtubeChannelId = string(row, "youtubeChannelId"),
            youtubeChannelUrl = string(row, "youtubeChannelUrl"))
    }

    fun encodeCategories(categories: List<ExploreCategory>): String = JSONArray(categories.map { category -> JSONObject()
        .put("title", category.title).put("browseId", category.browseId).put("params", category.params)
        .put("kind", category.kind.name).put("section", category.sectionTitle) }).toString()
    fun decodeCategories(body: String): List<ExploreCategory> = JSONArray(body).let { rows ->
        (0 until rows.length()).mapNotNull { index -> rows.optJSONObject(index)?.let { row ->
            val id = string(row, "browseId"); val rawName = string(row, "title")
            if (id.isBlank() || rawName.isBlank() || isExcludedGenre(rawName)) null else ExploreCategory(normalizeGenreTitle(rawName), id, nullable(row, "params"),
                runCatching { ExploreCategoryKind.valueOf(string(row, "kind")) }.getOrDefault(ExploreCategoryKind.OTHER), string(row, "section"))
        } }.also { if (it.isEmpty()) throw IOException("No cached categories") }
    }
    fun encodePage(page: CatalogPage): String = JSONObject()
        .put("tracks", JSONArray(RecommendationTrackCodec.encode(page.tracks)))
        .put("albums", JSONArray(page.albums.map { album -> JSONObject().put("id", album.id).put("title", album.title)
            .put("image", album.image).put("year", album.year).put("params", album.browseParams)
            .put("artists", JSONArray(album.artists.map { JSONObject().put("id", it.id).put("name", it.name) })) }))
        .put("playlists", JSONArray(page.playlists.map { playlist -> JSONObject().put("id", playlist.id)
            .put("title", playlist.title).put("image", playlist.image).put("params", playlist.browseParams) }))
        .put("exploreShelfLinks", JSONArray(page.exploreShelfLinks.map { link ->
            JSONObject().put("id", link.browseId).put("params", link.params)
        })).put("token", page.browseContinuation?.token).toString()
    fun decodePage(body: String, country: String, language: String): CatalogPage {
        val root = JSONObject(body)
        val albums = root.optJSONArray("albums")
        val playlists = root.optJSONArray("playlists")
        val links = root.optJSONArray("exploreShelfLinks")
        return CatalogPage(tracks = RecommendationTrackCodec.decode(root.optJSONArray("tracks")?.toString() ?: "[]", maxTracks = Int.MAX_VALUE),
            albums = (0 until (albums?.length() ?: 0)).mapNotNull { index -> albums?.optJSONObject(index)?.let { row ->
                val artists = row.optJSONArray("artists")
                CatalogAlbum(string(row, "id"), string(row, "title"),
                    (0 until (artists?.length() ?: 0)).mapNotNull { artists?.optJSONObject(it)?.let { a -> CatalogArtist(string(a, "id"), string(a, "name")) } },
                    string(row, "image"), string(row, "year"), CatalogProvider.YOUTUBE_MUSIC, nullable(row, "params"), country, language)
            } }, playlists = (0 until (playlists?.length() ?: 0)).mapNotNull { index -> playlists?.optJSONObject(index)?.let { row ->
                CatalogPlaylist(string(row, "id"), string(row, "title"), string(row, "image"), CatalogProvider.YOUTUBE_MUSIC,
                    nullable(row, "params"), country, language)
            } }, browseContinuation = nullable(root, "token")?.let { CatalogBrowseContinuation("", null, it, country, language) },
            exploreShelfLinks = (0 until (links?.length() ?: 0)).mapNotNull { index -> links?.optJSONObject(index)?.let { row ->
                nullable(row, "id")?.let { ExploreShelfLink(it, nullable(row, "params")) }
            } })
    }
}
