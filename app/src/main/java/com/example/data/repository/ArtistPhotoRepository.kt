package com.example.data.repository

import android.content.Context
import com.example.data.remote.YouTubeMusicApiService
import com.example.performance.AppDispatchers
import com.example.performance.BackgroundWorkCoordinator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Only verified artist entities supply portraits. Track artwork is never a portrait fallback. */
object ArtistPhotoRepository {
    private val locks = Array(8) { Mutex() }
    private val persistenceLock = Mutex()
    private const val PHOTO_VERSION = 9
    private const val PHOTO_TTL = 7 * 86_400_000L
    internal const val MAX_RESTORED_PORTRAITS = 512
    internal const val HOT_PORTRAIT_KEYS = "portrait_hot_keys_v1"
    @Volatile private var restoreDemanded = false
    private data class Photo(val expires: Long, val url: String?, val source: String,
        val musicBrainzId: String = "", val catalogId: String = "",
        val canonicalName: String = "", val verified: Boolean = false)
    private val memory = android.util.LruCache<String, Photo>(512)
    private val rejectedImages = ConcurrentHashMap<String, Long>()
    private val upgrades = ConcurrentHashMap<String, Job>()
    private val photoRevision = MutableStateFlow(0L)
    private val identityRevision = MutableStateFlow(0L)
    val identities: StateFlow<Long> = identityRevision.asStateFlow()
    private val photoScope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val photoSlots = Semaphore(2)
    internal var identityRequest: suspend (CatalogArtist, Context) -> CatalogArtist? = YouTubeMusicApiService::artistIdentity
    private class Flight(val result: Deferred<String?>, var readers: Int = 0)
    private val flights = mutableMapOf<String, Flight>()
    private var warmup: Deferred<Unit>? = null
    private val placeholderImage = Regex("(?i)(?:no[_-]?image|default[_-]?(?:artist|avatar)|placeholder)")
    private val mbidPattern = Regex("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private fun mbid(value: String): String = value.trim().takeIf {
        it.matches(mbidPattern) && it != "00000000-0000-0000-0000-000000000000"
    }.orEmpty()
    private fun verifiedBrowseId(artist: CatalogArtist): String? {
        val canonical = CanonicalArtistIdentity.canonicalBrowseId(artist.id)
        if (artist.provider == CatalogProvider.YOUTUBE_MUSIC && artist.verified &&
            CanonicalArtistIdentity.isValidBrowseIdFormat(canonical)) return canonical
        return CanonicalArtistIdentity.byBrowseId(canonical)?.browseId
    }
    private fun key(artist: CatalogArtist): String = verifiedBrowseId(artist)?.let { "portrait:channel:$it" }
        ?: mbid(artist.musicBrainzId).lowercase(java.util.Locale.ROOT)
            .takeIf(String::isNotBlank)?.let { "portrait:mbid:$it" }
        ?: "portrait:${CatalogNames.normalize(artist.name)}"
    private fun cachedEntry(artist: CatalogArtist): Photo? {
        val verifiedId = verifiedBrowseId(artist)
        if (verifiedId != null) {
            return memory.get("portrait:channel:$verifiedId")?.takeIf { compatible(it, artist) }
        }
        return memory.get(key(artist))?.takeIf { compatible(it, artist) }
            ?: memory.get("portrait:${CatalogNames.normalize(artist.name)}")?.takeIf { compatible(it, artist) }
    }
    private fun compatible(photo: Photo, artist: CatalogArtist): Boolean {
        val requested = mbid(artist.musicBrainzId)
        if (photo.musicBrainzId.isNotBlank() && requested.isNotBlank())
            return photo.musicBrainzId.equals(requested, true)
        val artistVerifiedId = verifiedBrowseId(artist)
        if (photo.catalogId.isNotBlank() && artistVerifiedId != null) {
            return CanonicalArtistIdentity.canonicalBrowseId(photo.catalogId) == artistVerifiedId
        }
        return true
    }
    private fun image(value: String?): String? = value?.takeIf {
        (it.startsWith("https://") || it.startsWith("http://")) && !placeholderImage.containsMatchIn(it)
    }?.replaceFirst("http://", "https://")?.takeIf { (rejectedImages[it] ?: 0L) <= System.currentTimeMillis() }

    fun cachedPhoto(artist: CatalogArtist): String? = cachedEntry(artist)
        ?.takeIf { it.source == "youtube" && it.verified }?.url?.let(::image)
    fun initialPhoto(artist: CatalogArtist): String? = cachedPhoto(artist)
        ?: image(artist.image).takeIf { verifiedBrowseId(artist) != null }
    /** Memory-only, provider-verified aliases; never fuzzy-merge unrelated performers. */
    fun canonicalName(name: String): String =
        CanonicalArtistIdentity.byExactName(name)?.canonicalName?.takeIf(String::isNotBlank)
            ?: memory.get("portrait:${CatalogNames.normalize(name)}")
                ?.takeIf { it.source == "youtube" && it.verified }?.canonicalName?.takeIf(String::isNotBlank)
            ?: name
    /** Memory-only identity shared by rankings and artist navigation; never starts enrichment. */
    fun cachedArtist(name: String): CatalogArtist {
        CanonicalArtistIdentity.byExactName(name)?.let { record ->
            val saved = memory.get("portrait:channel:${record.browseId}")
                ?.takeIf { it.source == "youtube" && it.verified }
            return record.toCatalogArtist(
                fallbackImage = saved?.url?.let(::image).orEmpty()
            )
        }
        val saved = memory.get("portrait:${CatalogNames.normalize(name)}")
            ?.takeIf { it.source == "youtube" && it.verified }
        val browseId = saved?.catalogId?.let(CanonicalArtistIdentity::canonicalBrowseId)
            ?.takeIf { CanonicalArtistIdentity.isValidBrowseIdFormat(it) }.orEmpty()
        return CatalogArtist(
            id = browseId,
            name = saved?.canonicalName?.takeIf(String::isNotBlank) ?: name,
            image = saved?.url?.let(::image).orEmpty(),
            provider = CatalogProvider.YOUTUBE_MUSIC,
            verified = browseId.isNotBlank()
        )
    }
    fun observePhoto(artist: CatalogArtist): Flow<String?> = photoRevision.map { cachedPhoto(artist) }
        .distinctUntilChanged().flowOn(AppDispatchers.Io)

    fun rejectPhoto(url: String) {
        val now = System.currentTimeMillis()
        if ((rejectedImages[url] ?: 0L) > now) return
        if (rejectedImages.size >= 512) rejectedImages.keys.firstOrNull()?.let(rejectedImages::remove)
        rejectedImages[url] = now + 3_600_000L
        photoRevision.update { it + 1L }
    }

    /** Explicit bounded broad restoration; visible portraits use targeted restoration instead. */
    @Synchronized
    fun prewarm(context: Context, automatic: Boolean = false): Deferred<Unit> {
        if (!automatic) restoreDemanded = true
        return warmup ?: photoScope.async {
        val prefs = context.applicationContext.getSharedPreferences("artist_images_v2", Context.MODE_PRIVATE)
        val hot = runCatching { prefs.getStringSet(HOT_PORTRAIT_KEYS, null) }.getOrNull()
        val entries = if (hot != null) hot.asSequence().filter { it.startsWith("portrait:") }
            .take(MAX_RESTORED_PORTRAITS).mapNotNull { key ->
                runCatching { prefs.getString(key, null) }.getOrNull()?.let { key to it }
            }.toList()
        else prefs.all.asSequence().filter { it.key.startsWith("portrait:") }
            .take(MAX_RESTORED_PORTRAITS).mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toList()
        restoreEntries(entries, automatic)
        }.also { warmup = it }
    }

    private suspend fun restoreEntries(entries: List<Pair<String, String>>, automatic: Boolean = false) {
        val now = System.currentTimeMillis()
        var changed = false
        var identitiesChanged = false
        withContext(AppDispatchers.CpuBounded) {
            for ((index, entry) in entries.withIndex()) {
                if (index % 64 == 0) {
                    ensureActive()
                    if (automatic) BackgroundWorkCoordinator.yieldToInteraction(awaitFrameQuiet = false, bypass = { restoreDemanded })
                    else yield()
                }
                val row = runCatching { JSONObject(entry.second) }.getOrNull() ?: continue
                val version = row.optInt("version")
                val source = row.optString("source")
                val verified = row.optBoolean("verified", false)
                // Safely invalidate pre-v8 portrait/identity caches that accepted unverified UC IDs.
                if (version != PHOTO_VERSION || source != "youtube" || !verified) continue
                val url = image(row.optString("image"))
                val expires = row.optLong("expires")
                val canonical = row.optString("canonicalName")
                val catalogId = CanonicalArtistIdentity.canonicalBrowseId(row.optString("catalogId"))
                val validBrowseId = CanonicalArtistIdentity.isValidBrowseIdFormat(catalogId)
                if (!validBrowseId) continue
                if (canonical.isNotBlank()) {
                    CanonicalArtistIdentity.register(catalogId, canonical, image = url.orEmpty())
                }
                if (expires > now || url != null) synchronized(memory) {
                    // Disk restoration cannot overwrite a newer in-flight provider result.
                    if (memory.get(entry.first) == null) {
                        memory.put(entry.first, Photo(expires, url, source, mbid(row.optString("mbid")),
                            catalogId, canonical, verified = true))
                        changed = true
                        if (canonical.isNotBlank() && !entry.first.startsWith("portrait:mbid:") && !entry.first.startsWith("portrait:channel:") &&
                            entry.first.removePrefix("portrait:") != CatalogNames.normalize(canonical)) identitiesChanged = true
                    }
                }
            }
        }
        if (changed) photoRevision.update { it + 1L }
        if (identitiesChanged) identityRevision.update { it + 1L }
    }

    private suspend fun restoreArtist(context: Context, artist: CatalogArtist) {
        CanonicalArtistIdentity.hydrate(context)
        if (cachedEntry(artist) != null) return
        val prefs = context.applicationContext.getSharedPreferences("artist_images_v2", Context.MODE_PRIVATE)
        val verifiedId = verifiedBrowseId(artist)
        val keys = if (verifiedId != null) listOf("portrait:channel:$verifiedId")
            else listOf(key(artist), "portrait:${CatalogNames.normalize(artist.name)}").distinct()
        val entries = keys.mapNotNull { k -> runCatching { prefs.getString(k, null) }.getOrNull()?.let { k to it } }
        restoreEntries(entries)
    }

    /** Targeted disk restoration never waits for broad prewarming or network admission. */
    suspend fun restoreSaved(context: Context, artists: List<CatalogArtist>) = withContext(AppDispatchers.Io) {
        val start = android.os.SystemClock.elapsedRealtime()
        val requested = artists.take(15)
        requested.forEach { artist ->
            try { restoreArtist(context.applicationContext, artist) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Retain memory portraits if persistent storage is unavailable. */ }
        }
        android.util.Log.d("ArtistPortrait", "saved-ready requested=${requested.size} ready=${requested.count { initialPhoto(it) != null }} elapsedMs=${android.os.SystemClock.elapsedRealtime() - start}")
    }

    private suspend fun sharedRefresh(context: Context, artist: CatalogArtist): String? {
        val identity = key(artist)
        val flight = synchronized(flights) {
            flights.getOrPut(identity) { Flight(photoScope.async(start = CoroutineStart.LAZY) { refresh(context, artist) }) }
                .also { it.readers++ }
        }
        try { flight.result.start(); return flight.result.await() }
        finally { synchronized(flights) {
            flight.readers--
            if (flight.readers == 0) {
                if (flights[identity] === flight) flights.remove(identity)
                if (!flight.result.isCompleted) flight.result.cancel()
            }
        } }
    }

    private fun needsRefresh(photo: Photo, now: Long) = photo.expires <= now
    private fun improvedIdentity(photo: Photo, artist: CatalogArtist) =
        photo.musicBrainzId.isBlank() && mbid(artist.musicBrainzId).isNotBlank() ||
            photo.catalogId.isBlank() && artist.id.isNotBlank()

    private fun upgradeLater(context: Context, artist: CatalogArtist) {
        val identity = key(artist)
        synchronized(upgrades) {
            if (upgrades[identity]?.isActive == true) return
            val job = photoScope.launch(start = CoroutineStart.LAZY) {
                try {
                    BackgroundWorkCoordinator.startup(BackgroundWorkCoordinator.StartupPriority.DEFERRED,
                        label = "Artist portrait upgrade") {
                        // Admission precedes identity locks; never park an optional CPU
                        // continuation while it owns a portrait mutex or network permit.
                        BackgroundWorkCoordinator.finishBoundedBatch { sharedRefresh(context, artist) }
                    }
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { /* A failed cache write must not crash the application. */ }
            }
            upgrades[identity] = job
            job.invokeOnCompletion { upgrades.remove(identity, job) }
            job.start()
        }
    }

    suspend fun photo(context: Context, artist: CatalogArtist, refreshInBackground: Boolean = true): String? = withContext(AppDispatchers.Io) {
        CanonicalArtistIdentity.hydrate(context)
        val canonicalInput = CanonicalArtistIdentity.canonicalize(artist)
        val name = CatalogNames.normalize(canonicalInput.name)
        if (name in setOf("", "unknown", "unknown artist", "various artists")) return@withContext null
        if (cachedEntry(canonicalInput) == null) {
            restoreArtist(context, canonicalInput)
        }
        val cached = cachedEntry(canonicalInput)
        val now = System.currentTimeMillis()
        val identity = cached?.takeIf { it.verified }?.catalogId?.takeIf { CanonicalArtistIdentity.isVerifiedBrowseId(it) }
        val selected = if (verifiedBrowseId(canonicalInput) == null && identity != null) {
            canonicalInput.copy(
                id = identity,
                name = cached.canonicalName.ifBlank { canonicalInput.name },
                aliases = (canonicalInput.aliases + canonicalInput.name).distinct(),
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            )
        } else canonicalInput
        image(cached?.takeIf { it.verified }?.url)?.let {
            if (needsRefresh(requireNotNull(cached), now) || improvedIdentity(cached, selected)) {
                if (refreshInBackground) upgradeLater(context.applicationContext, selected)
                else BackgroundWorkCoordinator.optionalProcessing {
                    BackgroundWorkCoordinator.awaitOptionalBatch()
                    sharedRefresh(context.applicationContext, selected)
                }
            }
            return@withContext cachedPhoto(selected) ?: it
        }
        if (cached != null && cached.url == null && cached.expires > now && !improvedIdentity(cached, selected))
            return@withContext null
        // Uncached visible portraits use bounded IO immediately, not the 15-second optional idle gate.
        BackgroundWorkCoordinator.awaitNavigationIdle()
        sharedRefresh(context.applicationContext, selected)
    }

    private suspend fun refresh(context: Context, artist: CatalogArtist): String? = withContext(AppDispatchers.Io) {
        val identity = key(artist)
        val lockKey = mbid(artist.musicBrainzId).ifBlank { identity }
        locks[(lockKey.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            val cached = cachedEntry(artist)
            val now = System.currentTimeMillis()
            if (cached != null && cached.verified && !needsRefresh(cached, now) && !improvedIdentity(cached, artist) &&
                (cached.url == null || image(cached.url) != null)) return@withLock image(cached.url)
            photoSlots.withPermit {
                var failed = false
                suspend fun attempt(load: suspend () -> String?): String? = try {
                    withTimeout(6_000L) { image(load()) }
                } catch (_: TimeoutCancellationException) { failed = true; null }
                  catch (e: CancellationException) { throw e }
                  catch (_: Exception) { failed = true; null }
                val source = "youtube"
                var verifiedIdentity = artist
                var identityVerified = false
                val started = android.os.SystemClock.elapsedRealtime()
                android.util.Log.d("ArtistPortrait", "lookup-start key=${identity.hashCode()} knownId=${verifiedBrowseId(artist) != null}")
                val result = attempt {
                    identityRequest(artist, context)?.let { resolved ->
                        if (resolved.provider == CatalogProvider.YOUTUBE_MUSIC && resolved.verified &&
                            CanonicalArtistIdentity.isVerifiedBrowseId(resolved.id)) {
                            verifiedIdentity = resolved.copy(
                                musicBrainzId = artist.musicBrainzId,
                                aliases = (resolved.aliases + artist.aliases).distinct()
                            )
                            identityVerified = true
                            resolved.image
                        } else null
                    }
                } ?: image(cached?.takeIf { it.verified }?.url)?.takeIf { cached?.source == "youtube" }
                android.util.Log.d("ArtistPortrait", "lookup-end key=${identity.hashCode()} elapsedMs=${android.os.SystemClock.elapsedRealtime() - started} verified=$identityVerified photo=${result != null} failed=$failed")
                val completed = System.currentTimeMillis()
                val retry = if (failed) 60_000L else if (result == null) 3_600_000L else PHOTO_TTL
                val validVerifiedId = verifiedIdentity.id.let(CanonicalArtistIdentity::canonicalBrowseId).takeIf {
                    identityVerified && CanonicalArtistIdentity.isValidBrowseIdFormat(it)
                } ?: cached?.takeIf { it.verified }?.catalogId?.let(CanonicalArtistIdentity::canonicalBrowseId)
                    ?.takeIf { CanonicalArtistIdentity.isValidBrowseIdFormat(it) }.orEmpty()
                val isVerifiedEntry = validVerifiedId.isNotBlank()
                val canonical = if (isVerifiedEntry) verifiedIdentity.name else cached?.canonicalName.orEmpty()
                if (isVerifiedEntry && canonical.isNotBlank()) {
                    CanonicalArtistIdentity.register(
                        browseId = validVerifiedId,
                        canonicalName = canonical,
                        aliases = listOf(artist.name) + verifiedIdentity.aliases,
                        image = result.orEmpty(),
                        context = context
                    )
                }
                val photo = Photo(
                    expires = completed + retry,
                    url = result,
                    source = source,
                    musicBrainzId = mbid(verifiedIdentity.musicBrainzId).ifBlank { cached?.musicBrainzId.orEmpty() },
                    catalogId = validVerifiedId,
                    canonicalName = canonical,
                    verified = isVerifiedEntry
                )
                val aliases = (if (isVerifiedEntry)
                    listOf(artist.name, verifiedIdentity.name) + verifiedIdentity.aliases else listOf(artist.name))
                    .map(CatalogNames::normalize).filter(String::isNotBlank).distinct()
                val body = withContext(AppDispatchers.CpuBounded) { JSONObject().put("version", PHOTO_VERSION)
                    .put("image", result.orEmpty()).put("source", source).put("expires", photo.expires)
                    .put("mbid", photo.musicBrainzId).put("catalogId", photo.catalogId)
                    .put("canonicalName", photo.canonicalName).put("verified", isVerifiedEntry)
                    .toString() }
                val edits = linkedMapOf<String, String>()
                var identitiesChanged = false
                if (isVerifiedEntry) {
                    for (alias in aliases) {
                        val aliasKey = "portrait:$alias"
                        synchronized(memory) {
                            val previous = memory.get(aliasKey)
                            // Never let a different verified artist overwrite an existing homonym's name entry.
                            val conflict = previous != null && previous.verified &&
                                previous.catalogId.isNotBlank() &&
                                CanonicalArtistIdentity.canonicalBrowseId(previous.catalogId) != validVerifiedId
                            if (!conflict && !(previous != null && previous.expires > completed && image(previous.url) != null &&
                                    previous.expires > photo.expires) && (previous == null || compatible(previous, verifiedIdentity))) {
                                if (photo.canonicalName.isNotBlank() &&
                                    CatalogNames.normalize(previous?.canonicalName?.takeIf(String::isNotBlank) ?: alias) != CatalogNames.normalize(photo.canonicalName))
                                    identitiesChanged = true
                                memory.put(aliasKey, photo); edits[aliasKey] = body
                            }
                        }
                    }
                    val verifiedKey = "portrait:channel:$validVerifiedId"
                    synchronized(memory) {
                        val previous = memory.get(verifiedKey)
                        if (previous == null || previous.expires <= completed || image(previous.url) == null ||
                            previous.expires <= photo.expires) {
                            memory.put(verifiedKey, photo); edits[verifiedKey] = body
                        }
                    }
                }
                if (edits.isNotEmpty()) {
                    // A slower fallback must not persist over a newer preferred
                    // portrait after the in-memory priority check has completed.
                    persistenceLock.withLock {
                        val current = edits.filterKeys { memory.get(it) == photo }
                        if (current.isNotEmpty()) {
                            val prefs = context.getSharedPreferences("artist_images_v2", Context.MODE_PRIVATE)
                            val hot = synchronized(memory) { memory.snapshot().keys.toSet() }
                            prefs.edit().putStringSet(HOT_PORTRAIT_KEYS, hot)
                                .also { edit -> current.forEach { (key, value) -> edit.putString(key, value) } }.commit()
                        }
                    }
                    photoRevision.update { it + 1L }
                    if (identitiesChanged) identityRevision.update { it + 1L }
                }
                cachedPhoto(if (isVerifiedEntry) verifiedIdentity else artist)
            }
        }
    }

}
