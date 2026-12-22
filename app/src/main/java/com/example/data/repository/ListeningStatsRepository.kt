package com.example.data.repository

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.room.withTransaction
import com.example.data.local.*
import com.example.performance.AppDispatchers
import com.example.recommendation.HomeRecommendationPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONArray
import java.time.LocalDate
import java.util.UUID

/** One application-owned serialized writer; no service-owned job can cancel an enqueued flush. */
@OptIn(ExperimentalCoroutinesApi::class)
class ListeningStatsRepository internal constructor(context: Context, suppliedDatabase: MusicDatabase? = null,
    pendingFile: java.io.File? = null, private val dateProvider: () -> LocalDate = { LocalDate.now() }) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val database = suppliedDatabase ?: MusicDatabase.getDatabase(app)
    private data class Pending(val snapshot: ListeningSnapshot, val revision: Long)
    private data class Flush(val target: Long, val completion: CompletableDeferred<Unit>)
    private val journalWakeup = Channel<Unit>(Channel.CONFLATED)
    private val aggregateWakeup = Channel<Unit>(Channel.CONFLATED)
    private val inputLock = Any()
    private val latest = linkedMapOf<String, Pending>()
    private val pendingSince = linkedMapOf<String, Long>()
    private var inputRevision = 0L
    private val journalBarriers = mutableListOf<CompletableDeferred<Unit>>()
    private val barriers = mutableListOf<Flush>()
    private val journalLock = Mutex()
    private val aggregationLock = Mutex()
    private val durable = linkedMapOf<String, Pending>()
    private var journalLoaded = false
    private val journalFile = pendingFile ?: java.io.File(app.noBackupFilesDir, "listening_pending_v1.json")
    private val journal by lazy { ListeningCheckpointJournal(journalFile) }
    private val revisions = MutableStateFlow(0L)
    internal val calendarDates = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { trySend(dateProvider()) }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        androidx.core.content.ContextCompat.registerReceiver(app, receiver, filter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        trySend(dateProvider())
        awaitClose { app.unregisterReceiver(receiver) }
    }.distinctUntilChanged()
    private val _progress = MutableStateFlow<ListeningSnapshot?>(null)
    val progress = _progress.asStateFlow()
    private val summaries = android.util.LruCache<String, ListeningSummary>(8)
    private var lastHistoryRecord: ListeningEventEntity? = null
    private val origin by lazy {
        val prefs = app.getSharedPreferences("listening_stats", Context.MODE_PRIVATE)
        prefs.getString("origin", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("origin", it).commit())
        }
    }
    init {
        synchronized(Companion) { repositories[database] = java.lang.ref.WeakReference(this) }
        // Journaling must never wait for metadata queries or a Room transaction.
        // Both consumers reuse the existing IO pool; neither owns a timer or thread.
        scope.launch {
            for (signal in journalWakeup) {
                var completions = emptyList<CompletableDeferred<Unit>>()
                try {
                    journalLock.withLock {
                        if (!journalLoaded) {
                            val restored = journal.read()
                            synchronized(inputLock) {
                                restored.filterNot { com.example.data.model.isLocalTrackIdOrSource(it.track.id, it.track.source) }
                                    .forEach { snapshot ->
                                        val current = latest[snapshot.occurrence]
                                        latest[snapshot.occurrence] = Pending(merge(snapshot, current?.snapshot ?: snapshot), current?.revision ?: 0L)
                                        pendingSince[snapshot.occurrence] = 0L
                                    }
                            }
                            journalLoaded = true
                        }
                        val updates = synchronized(inputLock) {
                            completions = journalBarriers.toList(); journalBarriers.clear()
                            latest.values.toList()
                        }
                        val next = LinkedHashMap(durable)
                        updates.forEach { update -> next[update.snapshot.occurrence] = Pending(
                            merge(next[update.snapshot.occurrence]?.snapshot, update.snapshot), update.revision) }
                        if (next != durable) journal.write(next.values.map { it.snapshot })
                        durable.clear(); durable.putAll(next)
                    }
                    completions.forEach { it.complete(Unit) }
                    aggregateWakeup.trySend(Unit)
                } catch (cancelled: CancellationException) {
                    completions.forEach { it.completeExceptionally(cancelled) }; throw cancelled
                } catch (error: Exception) {
                    // Includes barriers queued before a failed initial journal read.
                    synchronized(inputLock) { completions = completions + journalBarriers; journalBarriers.clear() }
                    completions.forEach { it.completeExceptionally(java.io.IOException("Listening journal is pending", error)) }
                    android.util.Log.w("ListeningStats", "Journal checkpoint pending; will retry on the next checkpoint", error)
                }
            }
        }
        scope.launch {
            for (signal in aggregateWakeup) {
              aggregationLock.withLock {
                val committed = mutableListOf<Pending>()
                var failure: Exception? = null
                try {
                    val batch = journalLock.withLock { durable.values.toList() }
                    for (entry in batch) {
                        try {
                            val changed = persist(entry.snapshot)
                            committed += entry
                            if (changed.totals) invalidateAffected(entry.snapshot, changed.identity)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { failure = error; break }
                    }
                    if (committed.isNotEmpty()) {
                        val protected = journalLock.withLock {
                            val next = LinkedHashMap(durable)
                            committed.forEach { entry ->
                                if (next[entry.snapshot.occurrence]?.revision == entry.revision) next.remove(entry.snapshot.occurrence)
                            }
                            // Commit acknowledgement before retiring a replay watermark.
                            journal.write(next.values.map { it.snapshot })
                            durable.clear(); durable.putAll(next)
                            synchronized(inputLock) {
                                committed.forEach { entry ->
                                    val id = entry.snapshot.occurrence
                                    if (latest[id]?.revision == entry.revision) {
                                        latest.remove(id); pendingSince.remove(id)
                                    } else pendingSince[id]?.let { pendingSince[id] = maxOf(it, entry.revision + 1) }
                                }
                                (durable.keys + pendingSince.keys).toList().ifEmpty { listOf("") }
                            }
                        }
                        // A large failed backlog must not exceed SQLite's bind limit.
                        // Defer optional pruning rather than losing replay protection.
                        if (protected.size <= 512) database.listeningStatsDao().pruneCheckpoints(protected)
                    }
                } catch (cancelled: CancellationException) {
                    completeBarriers(cancelled); throw cancelled
                } catch (error: Exception) { failure = error }
                completeBarriers(failure)
                if (failure != null) android.util.Log.w("ListeningStats", "Durable listening checkpoint awaiting aggregation", failure)
              }
            }
        }
        journalWakeup.trySend(Unit) // Replay only when this repository is first used.
    }
    private fun completeBarriers(failure: Throwable? = null) = synchronized(inputLock) {
        val iterator = barriers.iterator()
        while (iterator.hasNext()) {
            val barrier = iterator.next()
            if (pendingSince.values.none { it <= barrier.target }) {
                barrier.completion.complete(Unit); iterator.remove()
            } else if (failure != null) {
                barrier.completion.completeExceptionally(java.io.IOException("Listening checkpoint is pending", failure)); iterator.remove()
            }
        }
    }
    private fun invalidateAffected(snapshot: ListeningSnapshot, identityChanged: Boolean) = synchronized(summaries) {
        if (identityChanged) summaries.evictAll()
        summaries.snapshot().keys.forEach { cacheKey ->
            val parts = cacheKey.split('|')
            if (snapshot.days.keys.any { day ->
                val bucket = if (parts[1].length == 7) day.take(7) else day
                bucket >= parts[1] && bucket < parts[2]
            }) summaries.remove(cacheKey)
        }
        revisions.update { it + 1 }
    }
    private fun merge(old: ListeningSnapshot?, next: ListeningSnapshot): ListeningSnapshot {
        if (old == null) return next
        val days = (old.days.keys + next.days.keys).associateWith { day ->
            val a = old.days[day] ?: ListeningDay()
            val b = next.days[day] ?: ListeningDay()
            ListeningDay(maxOf(a.millis, b.millis), maxOf(a.plays, b.plays))
        }
        return next.copy(days = days, listenedMs = days.values.sumOf { it.millis },
            finished = old.finished || next.finished, playing = !old.finished && next.playing)
    }
    fun record(snapshot: ListeningSnapshot) {
        if (com.example.data.model.isLocalTrackIdOrSource(snapshot.track.id, snapshot.track.source)) return
        _progress.value = snapshot
        synchronized(inputLock) {
            val revision = ++inputRevision
            latest[snapshot.occurrence] = Pending(merge(latest[snapshot.occurrence]?.snapshot, snapshot), revision)
            pendingSince.putIfAbsent(snapshot.occurrence, revision)
        }
        journalWakeup.trySend(Unit)
    }
    /** Acknowledges durable intent independently of potentially slow Room aggregation. */
    suspend fun flushJournal() {
        val completion = CompletableDeferred<Unit>()
        synchronized(inputLock) { journalBarriers += completion }
        journalWakeup.send(Unit)
        completion.await()
    }
    suspend fun flush() {
        val target = synchronized(inputLock) { inputRevision }
        flushJournal()
        val completion = CompletableDeferred<Unit>()
        synchronized(inputLock) { barriers += Flush(target, completion) }
        aggregateWakeup.send(Unit)
        completion.await()
    }
    internal fun close() {
        val cancelled = CancellationException("Listening repository closed")
        scope.cancel()
        synchronized(Companion) { if (repositories[database]?.get() === this) repositories.remove(database)
            if (instance === this) instance = null }
        synchronized(inputLock) { journalBarriers.forEach { it.completeExceptionally(cancelled) }; journalBarriers.clear() }
        completeBarriers(cancelled)
    }
    private data class Persisted(val totals: Boolean, val identity: Boolean)
    private suspend fun persist(snapshot: ListeningSnapshot): Persisted {
        val isLocal = com.example.data.model.isLocalTrackIdOrSource(snapshot.track.id, snapshot.track.source)
        // Reuse rich catalog metadata already owned by the library. The service's
        // decoder metadata must not replace credits, language, artwork or favorites.
        if (!isLocal) CanonicalArtistIdentity.hydrate(app)
        val saved = database.musicDao().getTrackById(snapshot.track.id)
        val (track, artists) = withContext(AppDispatchers.CpuBounded) {
            if (isLocal) {
                val base = saved?.toMusicTrack() ?: snapshot.track
                val metadata = base.copy(
                    durationMs = snapshot.track.durationMs.takeIf { it > 0 } ?: base.durationMs
                )
                val localArtist = metadata.artist.takeIf(String::isNotBlank)?.let { name ->
                    listOf(CatalogArtist(id = "", name = name, provider = CatalogProvider.YOUTUBE_MUSIC, verified = false, sourceTrackId = metadata.id))
                }.orEmpty()
                return@withContext metadata to localArtist
            }
            val original = saved?.toMusicTrack() ?: snapshot.track
            val mergedCredits = CanonicalArtistIdentity.mergeTrackArtistCredits(
                original.artistCredits.ifEmpty { CanonicalArtistIdentity.creditsForTrack(original.id) },
                snapshot.track.artistCredits.ifEmpty { CanonicalArtistIdentity.creditsForTrack(snapshot.track.id) }
            )
            val metadata = original.copy(
                durationMs = snapshot.track.durationMs.takeIf { it > 0 } ?: original.durationMs,
                isrc = RecordingIdentity.isrc(snapshot.track.isrc) ?: original.isrc,
                primaryArtists = original.primaryArtists.ifEmpty { snapshot.track.primaryArtists },
                artistCredits = mergedCredits
            )
            val repairedCredits = CanonicalArtistIdentity.repairCredits(
                mergedCredits,
                fallbackArtistText = metadata.artist,
                fallbackPrimaryArtists = metadata.primaryArtists
            )
            val resolvedArtists = if (repairedCredits.isNotEmpty()) {
                repairedCredits.map { credit ->
                    if (credit.verified && CanonicalArtistIdentity.isVerifiedBrowseId(credit.browseId)) {
                        CanonicalArtistIdentity.canonicalize(
                            CatalogArtist(
                                id = credit.browseId,
                                name = credit.name,
                                provider = CatalogProvider.YOUTUBE_MUSIC,
                                verified = true,
                                sourceTrackId = metadata.id
                            )
                        )
                    } else {
                        CatalogArtist(
                            id = "",
                            name = credit.name,
                            provider = CatalogProvider.YOUTUBE_MUSIC,
                            verified = false,
                            sourceTrackId = metadata.id
                        )
                    }
                }.distinctBy { artist ->
                    if (artist.verified && CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)) "id:${artist.id}"
                    else "name:${CatalogNames.normalize(artist.name)}"
                }
            } else {
                HomeRecommendationPolicy.listeningArtists(original, snapshot.track).map { name ->
                    val canonical = CanonicalArtistIdentity.canonicalize(
                        CatalogArtist(
                            id = "",
                            name = name,
                            provider = CatalogProvider.YOUTUBE_MUSIC,
                            verified = false,
                            sourceTrackId = metadata.id
                        )
                    )
                    if (canonical.verified) canonical else CatalogArtist(
                        id = "",
                        name = name,
                        provider = CatalogProvider.YOUTUBE_MUSIC,
                        verified = false,
                        sourceTrackId = metadata.id
                    )
                }.distinctBy { artist ->
                    if (artist.verified && CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)) "id:${artist.id}"
                    else "name:${CatalogNames.normalize(artist.name)}"
                }
            }
            metadata to resolvedArtists
        }
        val key = ListeningClock.songKey(track)
        val credits = artists.joinToString(", ") { it.name }
        val origin = origin
        var changed = false
        var rekeyed = false
        var historyRecord: ListeningEventEntity? = null
        database.withTransaction {
            val dao = database.listeningStatsDao()
            val catalogKey = "catalog:${track.id}"
            if (key != catalogKey) {
                // A later verified ISRC can enrich an existing catalog track. Merge
                // its already-counted aggregates before applying just this delta.
                val priorRows = dao.songRows(catalogKey)
                for (row in priorRows) {
                    if (dao.migrateSongIdentity(row, key)) rekeyed = true
                }
            }
            val checkpoint = dao.checkpoint(snapshot.occurrence)
            // The journal acknowledges committed entries before pruning their
            // watermarks. An existing history occurrence without a watermark is
            // retired, never a new play, even if an old cumulative snapshot reappears.
            if (checkpoint == null && database.listeningEventDao().getActualPlayForOccurrence(snapshot.occurrence) != null)
                return@withTransaction
            val previous = checkpoint?.takeIf { it.occurrence == snapshot.occurrence }?.let { decodeDays(it.days) }.orEmpty()
            val cumulative = (previous.keys + snapshot.days.keys).associateWith { day ->
                val old = previous[day] ?: ListeningDay()
                val incoming = snapshot.days[day] ?: ListeningDay()
                ListeningDay(maxOf(old.millis, incoming.millis), maxOf(old.plays, incoming.plays))
            }
            for ((day, total) in cumulative) {
                val old = previous[day] ?: ListeningDay()
                val millis = (total.millis - old.millis).coerceAtLeast(0)
                val plays = (total.plays - old.plays).coerceAtLeast(0)
                if (millis == 0L && plays == 0L) continue
                changed = true
                for (bucket in listOf(day, day.take(7))) {
                    suspend fun addTotal(kind: String, id: String, artist: String, artistId: String) {
                        val existing = dao.row(origin, bucket, kind, id)
                        dao.put(ListeningTotal(origin, bucket, kind, id, track.id, track.title,
                            artist, artistId, track.coverUrl, track.durationMs, track.isrc,
                            (existing?.listenedMs ?: 0) + millis, (existing?.plays ?: 0) + plays))
                    }
                    val primaryVerifiedId = artists.firstOrNull()
                        ?.takeIf { it.verified && CanonicalArtistIdentity.isVerifiedBrowseId(it.id) }?.id.orEmpty()
                    addTotal("song", key, credits.ifBlank { track.artist }, primaryVerifiedId)
                    for (artist in artists) {
                        val verifiedId = artist.id.takeIf { artist.verified && CanonicalArtistIdentity.isVerifiedBrowseId(it) }.orEmpty()
                        val id = verifiedId.ifBlank { CatalogNames.normalize(artist.name) }
                        addTotal("artist", id, artist.name, verifiedId)
                    }
                }
            }
            // Home/history keeps its existing ranking semantics and reads this
            // same service-owned occurrence; Stats uses the qualified totals.
            val eventId = checkpoint?.takeIf { it.occurrence == snapshot.occurrence }?.eventId ?: 0L
            if (saved == null) database.musicDao().mergeTrackMetadata(TrackEntity.fromMusicTrack(track))
            else if (saved.isrc.isBlank() && RecordingIdentity.isrc(track.isrc) != null)
                database.musicDao().rememberRecordingIsrc(track.id, track.isrc)
            val listened = cumulative.values.sumOf { it.millis }
            val event = ListeningEventEntity.fromTrack(track, snapshot.occurrence, listened,
                track.durationMs, "ACTUAL_PLAY", completed = track.durationMs > 0 && listened >= track.durationMs * .9,
                skipped = snapshot.finished && listened < 15_000)
                .let { it.copy(id = eventId, artistName = credits.ifBlank { it.artistName }) }
            val history = database.listeningEventDao()
            val priorEvent = lastHistoryRecord?.takeIf { it.id == eventId && it.sessionId == snapshot.occurrence }
                ?: if (eventId > 0) history.getEventsByIds(listOf(eventId)).firstOrNull() else null
            fun meaningful(millis: Long) = millis >= 30_000 || (track.durationMs > 0 && millis >= (track.durationMs + 1) / 2)
            // Stats checkpoint every 15s; ordinary Home/history publications keep
            // their existing 30s cadence, plus milestones and playback transitions.
            val publishHistory = priorEvent == null || snapshot.finished || !snapshot.playing ||
                listened - priorEvent.playedDurationMs >= 30_000 ||
                meaningful(listened) && !meaningful(priorEvent.playedDurationMs)
            val published = if (publishHistory) event.copy(id = history.insertListeningEvent(event)) else requireNotNull(priorEvent)
            if (listened > 0L && published.timestamp > (saved?.lastPlayedAt ?: 0L)) {
                database.musicDao().updateLastPlayed(track.id, published.timestamp)
            }
            historyRecord = published
            dao.checkpoint(ListeningCheckpoint(occurrence = snapshot.occurrence, days = encodeDays(cumulative), eventId = published.id))
        }
        lastHistoryRecord = historyRecord
        return Persisted(changed || rekeyed, rekeyed)
    }
    fun peek(period: ListeningPeriod, today: LocalDate = dateProvider()): ListeningSummary? = summaries[key(period, today)]
    fun observe(period: ListeningPeriod): Flow<ListeningSummary> = combine(revisions, calendarDates) { _, day -> day }.mapLatest { day ->
        summary(period, day)
    }.distinctUntilChanged().flowOn(AppDispatchers.Io)
    suspend fun summary(period: ListeningPeriod, today: LocalDate = dateProvider()): ListeningSummary {
        val cacheKey = key(period, today)
        summaries[cacheKey]?.let { return it }
        val revision = revisions.value
        val (start, end) = period.bounds(today)
        val rows = database.withTransaction {
            val dao = database.listeningStatsDao()
            dao.range("song", start.length, start, end) to dao.range("artist", start.length, start, end)
        }
        val result = withContext(AppDispatchers.CpuBounded) { ListeningSummary.from(rows.first, rows.second) }
        synchronized(summaries) {
            if (revision == revisions.value) summaries.put(cacheKey, result)
        }
        return result
    }
    suspend fun playbackTracks(rows: List<com.example.data.model.MusicTrack>): List<com.example.data.model.MusicTrack> = withContext(AppDispatchers.Io) {
        val saved = database.musicDao().getTracksByIds(rows.map { it.id })
        withContext(AppDispatchers.CpuBounded) {
            val byId = saved.associateBy { it.id }
            rows.map { byId[it.id]?.toMusicTrack() ?: it }
        }
    }

    internal suspend fun pulseHistory(period: ListeningPeriod): PulseHistory = withContext(AppDispatchers.Database) {
        val today = dateProvider()
        val zone = java.time.ZoneId.systemDefault()
        val (start, end) = period.bounds(today)
        val selected = PulseWindow(start, end)
        val current = if (period == ListeningPeriod.LIFETIME) {
            PulseWindow(today.minusDays(90).toString(), today.toString())
        } else selected
        val days = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(current.start), LocalDate.parse(current.end))
        val previous = PulseWindow(LocalDate.parse(current.start).minusDays(days).toString(), current.start)
        database.withTransaction {
            val dao = database.listeningStatsDao()
            suspend fun read(window: PulseWindow): PulseRows {
                val first = if (window.start.length == 10) LocalDate.parse(window.start).atStartOfDay(zone).toInstant().toEpochMilli() else 0L
                val last = if (window.end.length == 10) LocalDate.parse(window.end).atStartOfDay(zone).toInstant().toEpochMilli() else Long.MAX_VALUE
                return PulseRows(window, dao.range("song", window.start.length, window.start, window.end),
                    dao.range("artist", window.start.length, window.start, window.end),
                    database.listeningEventDao().getPulseOccurrences(first, last))
            }
            val totals = read(selected)
            val latest = if (current == selected) totals else read(current)
            val earlier = read(previous)
            val earlierArtists = if (latest.songs.sumOf { it.plays } >= 3 && earlier.songs.sumOf { it.plays } >= 3)
                dao.artistsHeardBefore(current.start).toHashSet() else emptySet()
            PulseHistory(period, totals, latest, earlier, earlierArtists)
        }
    }

    internal suspend fun pulseDiscoveryHistory(): PulseDiscoveryHistory = withContext(AppDispatchers.Database) {
        database.withTransaction {
            val dao = database.listeningStatsDao()
            val (start, end) = ListeningPeriod.LIFETIME.bounds(dateProvider())
            PulseDiscoveryHistory(dao.range("song", start.length, start, end), dao.lastSongDays().associate { it.identity to it.lastDay },
                database.musicDao().getAllFavoriteTracksSync().map(TrackEntity::toMusicTrack)
                    .filterNot { com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) },
                database.listeningEventDao().getPulseOccurrences(0L, Long.MAX_VALUE))
        }
    }

    internal suspend fun pulseReplayRaw(
        month: java.time.YearMonth,
        extraTrackIds: Collection<String> = emptyList()
    ): PulseReplayRaw = withContext(AppDispatchers.Database) {
        val zone = java.time.ZoneId.systemDefault()
        val startDate = month.atDay(1)
        val endDate = month.plusMonths(1).atDay(1)
        val startMs = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = endDate.atStartOfDay(zone).toInstant().toEpochMilli()
        database.withTransaction {
            val dao = database.listeningStatsDao()
            val start = startDate.toString()
            val end = endDate.toString()
            val monthlySongs = dao.range("song", 7, month.toString(), month.plusMonths(1).toString())
            val monthlyArtists = dao.range("artist", 7, month.toString(), month.plusMonths(1).toString())
            val daily = dao.dailySongs(start, end)
            val songs = monthlySongs.ifEmpty { daily }
            val artists = monthlyArtists.ifEmpty { dao.range("artist", 10, start, end) }
            // This query is already bounded by the calendar month. Keep every occurrence in that range.
            val occurrences = database.listeningEventDao().getPulseOccurrences(startMs, endMs, limit = -1)
            val trackIds = (extraTrackIds + songs.map { it.trackId } + daily.map { it.trackId } + occurrences.map { it.trackId })
                .filter { it.isNotBlank() }
                .distinct()
                .take(400)
            val savedTracks = if (trackIds.isEmpty()) emptyList() else {
                trackIds.chunked(200).flatMap { database.musicDao().getTracksByIds(it) }
            }
            PulseReplayRaw(
                songs = songs,
                artists = artists,
                dailySongs = daily,
                occurrences = occurrences,
                tracksById = savedTracks.associateBy { it.id }
            )
        }
    }
    fun invalidate() = synchronized(summaries) { summaries.evictAll(); revisions.update { it + 1 } }
    private fun key(period: ListeningPeriod, date: LocalDate) = period.bounds(date).let { "${period.name}|${it.first}|${it.second}" }
    companion object {
        private val repositories = java.util.WeakHashMap<MusicDatabase, java.lang.ref.WeakReference<ListeningStatsRepository>>()
        private val backupUsers = java.util.IdentityHashMap<ListeningStatsRepository, Int>()
        private val temporaryRepositories = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ListeningStatsRepository, Boolean>())
        @Volatile private var instance: ListeningStatsRepository? = null
        /** Flush recovered durable intent and all checkpoints admitted at this
         * barrier. The caller captures/merges rows in one Room transaction.
         * Never opens a different database or runs a second writer beside playback. */
        internal suspend fun <T> withPreparedDatabase(context: Context, database: MusicDatabase, block: suspend (String) -> T): T {
            val repository = synchronized(this) {
                (repositories[database]?.get() ?: run {
                        val shared = java.io.File(context.applicationContext.noBackupFilesDir, "listening_pending_v1.json")
                        val ownedElsewhere = repositories.entries.any { (db, ref) -> db !== database && ref.get()?.journalFile == shared }
                        val file = if (ownedElsewhere) java.io.File(shared.parentFile,
                            "listening_pending_${database.openHelper.databaseName?.hashCode() ?: System.identityHashCode(database)}.json") else shared
                        ListeningStatsRepository(context, database, file).also { temporaryRepositories.add(it) }
                    }).also { backupUsers[it] = (backupUsers[it] ?: 0) + 1 }
            }
            try {
                repository.flush()
                return repository.aggregationLock.withLock {
                    // Journal writes remain independent of Room. Capture a new
                    // durable cutoff after acquiring writer ownership, including
                    // checkpoints admitted while the first barrier was completing.
                    repository.flushJournal()
                    val cut = repository.journalLock.withLock { repository.durable.values.toList() }
                    withContext(AppDispatchers.Database) {
                        for (entry in cut) {
                            val changed = repository.persist(entry.snapshot)
                            if (changed.totals) repository.invalidateAffected(entry.snapshot, changed.identity)
                        }
                        // The journal is deliberately left intact until the normal
                        // writer acknowledges these committed watermarks.
                        try { block(repository.origin) }
                        finally { repository.aggregateWakeup.trySend(Unit) }
                    }
                }
            } finally {
              // A temporary writer drains its acknowledgement before retirement;
              // a service connecting meanwhile promotes it under the same registry lock.
              if (synchronized(this) { repository in temporaryRepositories }) withContext(NonCancellable) {
                  try { repository.flush() }
                  catch (error: Exception) { android.util.Log.w("ListeningStats", "Backup journal retained for recovery", error) }
              }
              synchronized(this) {
                val remaining = (backupUsers[repository] ?: 1) - 1
                if (remaining > 0) backupUsers[repository] = remaining
                else {
                    backupUsers.remove(repository)
                    if (temporaryRepositories.remove(repository)) repository.close()
                }
            } }
        }
        internal fun invalidateDatabase(database: MusicDatabase) {
            synchronized(this) { repositories[database]?.get() }?.invalidate()
        }
        internal fun peekInstance(): ListeningStatsRepository? = instance

        fun get(context: Context): ListeningStatsRepository = instance ?: synchronized(this) {
            instance ?: run {
                val database = MusicDatabase.getDatabase(context)
                (repositories[database]?.get() ?: ListeningStatsRepository(context, database)).also {
                    temporaryRepositories.remove(it) // Playback/UI now owns its lifetime.
                    instance = it
                }
            }
        }
        suspend fun flushExisting() { instance?.flush() }
        suspend fun flushJournalExisting() { instance?.flushJournal() }
        fun invalidateExisting() { instance?.invalidate() }
        fun encodeDays(days: Map<String, ListeningDay>) = JSONObject().apply {
            days.forEach { (day, value) -> put(day, JSONArray().put(value.millis).put(value.plays)) }
        }.toString()
        fun decodeDays(text: String): Map<String, ListeningDay> = JSONObject(text).let { json ->
            json.keys().asSequence().associateWith { day -> json.getJSONArray(day).let { ListeningDay(it.getLong(0), it.getLong(1)) } }
        }
    }
}

internal data class PulseWindow(val start: String, val end: String)
internal data class PulseRows(val window: PulseWindow, val songs: List<ListeningTotal>, val artists: List<ListeningTotal>,
    val occurrences: List<ListeningEventEntity>)
internal data class PulseHistory(val period: ListeningPeriod, val selected: PulseRows, val current: PulseRows,
    val previous: PulseRows, val earlierArtistIds: Set<String>)
internal data class PulseDiscoveryHistory(val songs: List<ListeningTotal>, val lastDays: Map<String, String>,
    val likes: List<com.example.data.model.MusicTrack>, val occurrences: List<ListeningEventEntity>)
internal data class PulseReplayRaw(
    val songs: List<ListeningTotal>,
    val artists: List<ListeningTotal>,
    val dailySongs: List<ListeningTotal>,
    val occurrences: List<ListeningEventEntity>,
    val tracksById: Map<String, TrackEntity>
)

data class ListeningSummary(val millis: Long, val plays: Long, val songs: List<ListeningTotal>, val artists: List<ListeningTotal>,
    val songCount: Int = songs.size, val artistCount: Int = artists.size) {
    companion object {
        fun from(songs: List<ListeningTotal>, artists: List<ListeningTotal>, artistLimit: Int = 5): ListeningSummary {
            val filteredSongs = songs.filterNot {
                com.example.data.model.isLocalRecording(it.trackId) ||
                    it.identity.startsWith("catalog:local-audio-") ||
                    it.identity.startsWith("catalog:local-dsd-")
            }
            val rawFilteredArtists = artists.filterNot { com.example.data.model.isLocalRecording(it.trackId) }
            // Expand historical combined artist rows (e.g. "Diljit Dosanjh & Hard Kaur") into individual
            // artist totals while strictly protecting verified single-entity artist and band names.
            val filteredArtists = rawFilteredArtists.flatMap { row ->
                val rawName = CatalogNames.clean(row.artist).trim()
                val canonicalRowId = if (CanonicalArtistIdentity.isValidBrowseIdFormat(row.artistId)) {
                    CanonicalArtistIdentity.canonicalBrowseId(row.artistId)
                } else ""
                val ownerRecord = canonicalRowId.takeIf(String::isNotBlank)?.let { CanonicalArtistIdentity.byBrowseId(it) }
                // Protect confirmed single-entity artist/band names whose verified record matches the full name.
                if (ownerRecord != null && CatalogNames.same(ownerRecord.canonicalName, rawName)) {
                    return@flatMap listOf(row)
                }
                val isMalformedRow = if (canonicalRowId.isNotBlank() &&
                    CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(canonicalRowId)
                ) {
                    CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit(rawName, canonicalRowId)
                } else {
                    CanonicalArtistIdentity.isMalformedCombinedArtistName(rawName)
                }
                if (!isMalformedRow) return@flatMap listOf(row)

                val parts = CanonicalArtistIdentity.splitMalformedCombinedArtistNames(rawName, canonicalRowId)
                if (parts.size <= 1) return@flatMap listOf(row)

                val trackCredits = CanonicalArtistIdentity.creditsForTrack(row.trackId)
                val ownerIndex = if (ownerRecord != null) {
                    parts.indexOfFirst { part ->
                        CatalogNames.same(part, ownerRecord.canonicalName) ||
                            ownerRecord.aliases.any { alias -> CatalogNames.same(part, alias) } ||
                            CanonicalArtistIdentity.matchesCreditAlias(part, ownerRecord.canonicalName)
                    }
                } else -1

                parts.mapIndexed { idx, part ->
                    val creditMatch = trackCredits.firstOrNull { credit ->
                        credit.verified && CanonicalArtistIdentity.isValidBrowseIdFormat(credit.browseId) &&
                            (CatalogNames.same(part, credit.name) ||
                                CanonicalArtistIdentity.matchesCreditAlias(part, credit.name))
                    }
                    val partId = when {
                        creditMatch != null -> CanonicalArtistIdentity.canonicalBrowseId(creditMatch.browseId)
                        idx == ownerIndex && ownerRecord != null -> ownerRecord.browseId
                        else -> ""
                    }
                    val partName = partId.takeIf(String::isNotBlank)
                        ?.let { CanonicalArtistIdentity.byBrowseId(it)?.canonicalName }
                        ?: creditMatch?.name
                        ?: part
                    row.copy(
                        identity = if (partId.isNotBlank()) "id:$partId" else "name:${CatalogNames.normalize(partName)}",
                        artist = partName,
                        artistId = partId
                    )
                }
            }
            // Map normalized artist names to a verified browseId ONLY when unambiguous (never merge homonyms).
            val idsByName = linkedMapOf<String, MutableSet<String>>()
            for (row in filteredArtists) {
                val verifiedId = row.artistId.takeIf { CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(it) }
                    ?: CanonicalArtistIdentity.resolveFromTracks(row.artist, listOf(row.track()))?.browseId
                if (!verifiedId.isNullOrBlank()) {
                    val norm = CatalogNames.normalize(row.artist)
                    if (norm.isNotBlank()) idsByName.getOrPut(norm) { LinkedHashSet() }.add(verifiedId)
                }
            }
            val uniqueArtistIds = idsByName.mapNotNull { (norm, ids) ->
                ids.singleOrNull()?.let { norm to it }
            }.toMap()
            val ambiguousNames = idsByName.filterValues { it.size > 1 }.keys
            fun resolveVerifiedId(row: ListeningTotal): String {
                if (CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(row.artistId)) {
                    return CanonicalArtistIdentity.canonicalBrowseId(row.artistId)
                }
                CanonicalArtistIdentity.resolveFromTracks(row.artist, listOf(row.track()))?.browseId
                    ?.takeIf(String::isNotBlank)?.let { return it }
                val norm = CatalogNames.normalize(row.artist)
                if (norm in ambiguousNames) return ""
                uniqueArtistIds[norm]?.let { return it }
                val cached = ArtistPhotoRepository.cachedArtist(row.artist)
                return cached.id.takeIf { cached.verified && CanonicalArtistIdentity.isVerifiedBrowseId(it) }.orEmpty()
            }
            fun merge(rows: List<ListeningTotal>, artist: Boolean) = rows.groupBy { row ->
                if (artist) {
                    val verifiedId = resolveVerifiedId(row)
                    if (verifiedId.isNotBlank()) "id:$verifiedId"
                    else "name:${CatalogNames.normalize(row.artist)}"
                } else row.identity
            }.values.map { group ->
                val verifiedId = if (artist) group.firstNotNullOfOrNull { resolveVerifiedId(it).takeIf(String::isNotBlank) }.orEmpty()
                else group.firstOrNull { CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(it.artistId) }?.artistId.orEmpty()
                val canonicalName = if (artist && verifiedId.isNotBlank()) {
                    CanonicalArtistIdentity.byBrowseId(verifiedId)?.canonicalName ?: group.first().artist
                } else group.first().artist
                group.first().copy(
                    artist = canonicalName,
                    listenedMs = group.sumOf { it.listenedMs },
                    plays = group.sumOf { it.plays },
                    artistId = verifiedId
                )
            }
            val mergedSongs = merge(filteredSongs, false)
            val mergedArtists = merge(filteredArtists, true).filter { it.listenedMs > 0 }
            return ListeningSummary(filteredSongs.sumOf { it.listenedMs }, filteredSongs.sumOf { it.plays },
                mergedSongs.filter { it.plays > 0 }.sortedWith(compareByDescending<ListeningTotal> { it.plays }
                    .thenByDescending { it.listenedMs }.thenBy { it.identity }).take(5),
                mergedArtists.sortedWith(compareByDescending<ListeningTotal> { it.listenedMs }
                    .thenBy { it.identity }).take(artistLimit),
                mergedSongs.count { it.listenedMs > 0 || it.plays > 0 }, mergedArtists.size)
        }
    }
}
