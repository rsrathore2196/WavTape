package com.example.service

import com.example.performance.AppDispatchers
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.AtomicFile
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.C
import androidx.media3.common.Timeline
import com.example.data.remote.YouTubeAudioStreamService
import com.example.playback.ARTIST_RADIO_EXTRA
import com.example.playback.ARTIST_RADIO_SHUFFLE_EXTRA
import com.example.playback.PlaybackMode
import com.example.playback.playbackMode
import com.example.playback.moodRadio
import com.example.playback.putArtistRadio
import com.example.playback.putMoodRadio
import com.example.playback.putPlaybackMode
import com.example.recommendation.MoodRadio
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

/** One bounded writer for the real session; no Room schema changes or demo fallback. */
internal object PlaybackSessionStore {
    data class Snapshot(
        val items: List<MediaItem>, val index: Int, val positionMs: Long,
        val shuffleEnabled: Boolean = false, val repeatMode: Int = Player.REPEAT_MODE_OFF,
        val shuffleOrder: List<Int> = emptyList()
    ) {
        fun queueForRestore(): List<MediaItem> {
            if (index !in items.indices) return emptyList()
            val token = java.util.UUID.randomUUID().toString()
            return items.mapIndexed { position, item ->
                val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply {
                    putBoolean("restored_queue_item", true)
                    if (position == index) {
                        putString("session_restore_token", token)
                        putBoolean("session_shuffle", shuffleEnabled)
                        putInt("session_repeat", repeatMode)
                        putIntArray("session_order", shuffleOrder.toIntArray())
                    } else remove("session_restore_token")
                }
                item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
            }
        }
    }

    private data class Checkpoint(val snapshot: Snapshot, val generation: Long)
    private val cleared = Snapshot(emptyList(), C.INDEX_UNSET, 0L)
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val pending = Channel<Checkpoint>(Channel.CONFLATED)
    private val fileMutex = Mutex()
    private val durableGeneration = MutableStateFlow(-1L)
    @Volatile private var file: AtomicFile? = null
    private lateinit var clearMarker: AtomicFile
    @Volatile private var latest: Snapshot? = null
    private val publicationLock = Any()
    private var latestGeneration = -1L
    private data class TimelineItems(val timeline: WeakReference<Timeline>, val items: List<MediaItem>, val valid: Boolean, val order: List<Int>)
    private val timelineMutex = Mutex()
    private var retainedTimeline: TimelineItems? = null

    /** Timeline is an immutable Media3 snapshot. No Player getter runs off its looper. */
    private suspend fun prepareTimeline(timeline: Timeline): TimelineItems = timelineMutex.withLock {
        retainedTimeline?.takeIf { it.timeline.get() === timeline } ?: withContext(AppDispatchers.CpuBounded) {
            val window = Timeline.Window()
            val items = List(timeline.windowCount) { index ->
                ensureActive()
                timeline.getWindow(index, window).mediaItem
            }
            TimelineItems(WeakReference(timeline), items, items.all { isReal(it) || inlineCatalogueReference(it) != null },
                captureShuffleOrder(timeline))
        }.also { retainedTimeline = it }
    }

    suspend fun validatedTimelineItems(timeline: Timeline): List<MediaItem>? =
        prepareTimeline(timeline).takeIf { it.valid }?.items

    /** Main captures only timeline/index/position, including the final service checkpoint. */
    fun checkpoint(context: Context, timeline: Timeline, index: Int, positionMs: Long,
        shuffleEnabled: Boolean = false, repeatMode: Int = Player.REPEAT_MODE_OFF) {
        if (timeline.isEmpty || index !in 0 until timeline.windowCount) return
        val generation = checkpointGeneration.incrementAndGet()
        scope.launch {
            if (generation != checkpointGeneration.get()) return@launch
            val prepared = prepareTimeline(timeline)
            if (prepared.valid) publish(context, Snapshot(prepared.items, index, positionMs,
                shuffleEnabled, repeatMode, prepared.order), generation)
        }
    }

    @Synchronized
    private fun initialize(context: Context) {
        if (file != null) return
        val directory = context.applicationContext.noBackupFilesDir
        clearMarker = AtomicFile(File(directory, "playback_session_cleared"))
        file = AtomicFile(File(context.applicationContext.filesDir, "real_playback_session.json"))
        scope.launch {
            for ((snapshot, generation) in pending) fileMutex.withLock {
                if (synchronized(publicationLock) { generation != latestGeneration }) return@withLock
                try {
                    val queueBytes = withContext(AppDispatchers.CpuBounded) { encodedQueue(snapshot.items) }
                    val header = JSONObject().put("version", 2).put("index", snapshot.index)
                        .put("position", snapshot.positionMs).put("shuffle", snapshot.shuffleEnabled)
                        .put("repeat", snapshot.repeatMode).put("order", JSONArray(snapshot.shuffleOrder)).toString().dropLast(1).toByteArray(Charsets.UTF_8)
                    val output = requireNotNull(file).startWrite()
                    try {
                        output.write(header); output.write(",\"queue\":".toByteArray(Charsets.UTF_8))
                        output.write(queueBytes); output.write('}'.code)
                        if (synchronized(publicationLock) { generation == latestGeneration }) {
                            requireNotNull(file).finishWrite(output)
                            synchronized(publicationLock) {
                                if (snapshot.items.isNotEmpty() && generation == latestGeneration &&
                                    generation == checkpointGeneration.get()) clearMarker.delete()
                                durableGeneration.value = generation
                            }
                        } else requireNotNull(file).failWrite(output)
                    }
                    catch (error: Exception) { requireNotNull(file).failWrite(output); throw error }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("PlaybackSession", "Session checkpoint failed: ${e.message}") }
            }
        }
    }

    private var encodedItems: List<MediaItem>? = null
    private var queueBytes: ByteArray? = null
    /** Called by the single checkpoint writer on the shared CPU lane. */
    internal fun encodedQueue(items: List<MediaItem>): ByteArray {
        // MediaMetadata equality ignores the values of extras. The encoding
        // carries those values, including the artist-radio scope and entry IDs.
        val previous = encodedItems
        if (previous === items || previous != null && previous.size == items.size &&
            items.indices.all { previous[it] === items[it] }) queueBytes?.let { return it }
        val queue = JSONArray()
        items.forEach { item ->
            val meta = item.mediaMetadata
            val extras = meta.extras
            queue.put(JSONObject().put("id", item.mediaId)
                .put("uri", inlineCatalogueReference(item)?.toString() ?: if (com.example.data.model.isLocalRecording(item.mediaId) &&
                    extras?.getString("media_source") == "LOCAL" &&
                    item.mediaId.startsWith("local-audio-")) localRecordingReference(item.mediaId).toString()
                    else item.localConfiguration?.uri?.toString().orEmpty())
                .put("title", meta.title?.toString().orEmpty()).put("artist", meta.artist?.toString().orEmpty())
                .put("album", meta.albumTitle?.toString().orEmpty()).put("artwork", meta.artworkUri?.toString().orEmpty())
                .put("genre", meta.genre?.toString() ?: extras?.getString("genre").orEmpty())
                .put("source", extras?.getString("media_source").orEmpty())
                .put("bitrate", extras?.getInt("bitrate", 0) ?: 0)
                .put("duration", extras?.getLong("duration", 0L) ?: 0L)
                .put("qualityBadge", extras?.getString("qualityBadge").orEmpty()).apply {
                    listOf("singers", "writer", "language", "year", "isrc", "originalProviderTitle").forEach { key -> put(key, extras?.getString(key).orEmpty()) }
                    put("enhancerOrigin", JSONObject().apply {
                        com.example.playback.SourceTransitionOrigin.keys.forEach { key ->
                            if (extras?.containsKey(key) == true) put(key, extras.get(key))
                        }
                    })
                    put("primaryArtists", JSONArray(extras?.getStringArrayList("primaryArtists").orEmpty()))
                    val encodedCredits = com.example.data.repository.CanonicalArtistIdentity.resolveEncodedTrackCredits(
                        extras?.getString("artistCredits"),
                        item.mediaId
                    )
                    put("artistCredits", encodedCredits)
                    put("playlistEntryId", extras?.getLong("playlist_entry_id", 0L) ?: 0L)
                    put("isLiked", extras?.getBoolean("isLiked", false) ?: false)
                    put("isLossless", extras?.getBoolean("isLossless", false) ?: false)
                    put("recommendationOnly", extras?.getBoolean("recommendation_only", false) ?: false)
                    put("queueCollection", extras?.getBoolean("queue_collection", false) ?: false)
                    item.playbackMode?.let { put("playbackMode", it.name) }
                    extras?.moodRadio()?.let { put("moodRadio", it.name) }
                    extras?.getString(ARTIST_RADIO_EXTRA)?.let { name ->
                        put("artistRadio", name)
                        if (extras.getBoolean(ARTIST_RADIO_SHUFFLE_EXTRA)) put("artistRadioShuffle", true)
                    }
                })
        }
        return queue.toString().toByteArray(Charsets.UTF_8).also {
            encodedItems = items
            queueBytes = it
        }
    }

    private val stableCatalogueId = Regex("(?:yt_[a-zA-Z0-9_-]{11}|online_[a-zA-Z0-9_-]{1,64})")

    internal fun restoredAddress(id: String, address: String): String {
        val uri = Uri.parse(address)
        if (com.example.data.model.isLocalRecording(id)) return when (uri.scheme) {
            "content", "file" -> address
            else -> localRecordingReference(id).toString()
        }
        val hasTemporaryAuth = uri.scheme in setOf("http", "https") && uri.isHierarchical &&
            uri.queryParameterNames.any { field ->
                val key = field.lowercase(java.util.Locale.ROOT)
                key.startsWith("x-amz-") || key in setOf("sig", "signature", "token", "expires", "expire", "auth", "policy")
            }
        return if (hasTemporaryAuth && id.matches(stableCatalogueId)) catalogRecordingReference(id).toString()
        else YouTubeAudioStreamService.playbackUri(id, address)
    }

    private fun inlineCatalogueReference(item: MediaItem): Uri? {
        val address = item.localConfiguration?.uri?.toString() ?: return null
        if (!address.startsWith("data:application/dash+xml;base64,") || !item.mediaId.matches(stableCatalogueId)) return null
        if (!com.example.data.remote.StreamingAddons.hasRegisteredTransport(address)) return null
        return catalogRecordingReference(item.mediaId)
    }

    fun isReal(item: MediaItem): Boolean {
        val uri = item.localConfiguration?.uri ?: return false
        if (com.example.data.model.isLocalRecording(item.mediaId))
            return uri == localRecordingReference(item.mediaId) || uri.scheme in setOf("file", "content")
        if (uri.scheme == "wavtape-catalog") return item.mediaId.matches(stableCatalogueId) && uri == catalogRecordingReference(item.mediaId)
        val host = uri.host.orEmpty().lowercase(java.util.Locale.ROOT)
        return item.mediaId.isNotBlank() && uri.toString().isNotBlank() &&
            host != "soundhelix.com" && !host.endsWith(".soundhelix.com") &&
            uri.scheme in setOf("https", "http", "file", "content", "xtreme-offline", "xtreme-youtube", "xtreme-sabr", MusicCache.OFFLINE_SCHEME)
    }

    internal fun captureShuffleOrder(timeline: Timeline): List<Int> {
        val result = ArrayList<Int>(timeline.windowCount)
        var index = timeline.getFirstWindowIndex(true)
        while (index != C.INDEX_UNSET && result.size < timeline.windowCount) {
            result.add(index)
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        return result.takeIf { index == C.INDEX_UNSET && isQueueOrder(it, timeline.windowCount) }.orEmpty()
    }

    internal fun isQueueOrder(order: List<Int>, size: Int): Boolean {
        if (order.size != size) return false
        val seen = BooleanArray(size)
        for (index in order) {
            if (index !in seen.indices || seen[index]) return false
            seen[index] = true
        }
        return true
    }

    private val checkpointGeneration = java.util.concurrent.atomic.AtomicLong()

    fun clear(context: Context) {
        val generation = checkpointGeneration.incrementAndGet()
        initialize(context)
        synchronized(publicationLock) {
            if (generation != checkpointGeneration.get()) return
            // Record the clear before acknowledging the timeline removal. An older
            // checkpoint left behind by immediate process death cannot be replayed.
            try {
                val output = clearMarker.startWrite()
                try { output.write(1); clearMarker.finishWrite(output) }
                catch (failure: Exception) { clearMarker.failWrite(output); throw failure }
            } catch (_: java.io.IOException) {
                android.util.Log.w("PlaybackSession", "Clear marker could not be stored")
            }
            latestGeneration = generation
            latest = cleared
            pending.trySend(Checkpoint(cleared, generation))
        }
    }

    /** Allow task-removal to wait for the queued atomic write without blocking the player looper. */
    suspend fun awaitCheckpoint() {
        val target = checkpointGeneration.get()
        if (target == 0L) return
        withTimeoutOrNull(1_400L) { durableGeneration.first { it >= target } }
    }
    fun checkpoint(context: Context, snapshot: Snapshot) {
        if (snapshot.items.isEmpty() || snapshot.index !in snapshot.items.indices) return
        val generation = checkpointGeneration.incrementAndGet()
        scope.launch {
            val valid = withContext(AppDispatchers.CpuBounded) {
                snapshot.items.all { isReal(it) || inlineCatalogueReference(it) != null }
            }
            if (!valid || checkpointGeneration.get() != generation) return@launch
            publish(context, snapshot, generation)
        }
    }

    private fun publish(context: Context, snapshot: Snapshot, generation: Long) {
        if (generation != checkpointGeneration.get()) return
        initialize(context)
        synchronized(publicationLock) {
            if (generation == checkpointGeneration.get() && generation >= latestGeneration) {
                latestGeneration = generation
                latest = snapshot
                pending.trySend(Checkpoint(snapshot, generation))
            }
        }
    }

    suspend fun restore(context: Context, userRequested: Boolean = false): Snapshot? = withContext(AppDispatchers.Io +
        (if (userRequested) com.example.performance.CriticalWork() else kotlin.coroutines.EmptyCoroutineContext)) {
        initialize(context)
        latest?.let { return@withContext it.takeUnless { it.items.isEmpty() } }
        val startedAt = checkpointGeneration.get()
        try {
            // Keep the coherent file read atomic, then release its lock before any
            // CPU admission or gesture wait. A concurrent newer checkpoint wins.
            val text = fileMutex.withLock {
                synchronized(publicationLock) {
                    if (clearMarker.baseFile.isFile) return@withContext null
                }
                requireNotNull(file).openRead().bufferedReader().use { it.readText() }
            }
            com.example.performance.BackgroundWorkCoordinator.localDataPreparation(
                urgent = { userRequested }, awaitFrameQuiet = false) {
                val root = withContext(AppDispatchers.CpuBounded) {
                    com.example.performance.BackgroundWorkCoordinator.traceWork("Queue JSON decoding") { JSONObject(text) }
                }
                if (root.optInt("version") !in 1..2) return@localDataPreparation null
                val queue = root.getJSONArray("queue")
                if (queue.length() == 0) return@localDataPreparation null
                val ids = withContext(AppDispatchers.CpuBounded) {
                    val slice = com.example.performance.ProcessingSlice()
                    (0 until queue.length()).map { slice.checkpoint(); queue.getJSONObject(it).getString("id") }.distinct()
                }
                val known = (context.applicationContext as? com.example.XtremeMusicApp)?.database?.musicDao()?.let { dao ->
                    ids.chunked(900).flatMap { dao.getTracksByIds(it) }.associateBy { it.id }
                }.orEmpty()
                val items = withContext(AppDispatchers.CpuBounded) {
                    val slice = com.example.performance.ProcessingSlice()
                    (0 until queue.length()).map { index ->
                        slice.checkpoint()
                        currentCoroutineContext().ensureActive()
                        val entry = queue.getJSONObject(index)
                        val id = entry.getString("id")
                        val address = entry.getString("uri")
                        val url = restoredAddress(id, address)
                        val metadata = MediaMetadata.Builder().setTitle(com.example.data.repository.CatalogNames.clean(entry.optString("originalProviderTitle").ifBlank { entry.getString("title") }))
                            .setArtist(entry.getString("artist")).setAlbumTitle(entry.optString("album"))
                            .setGenre(entry.optString("genre")).setArtworkUri(entry.optString("artwork")
                                .takeIf(String::isNotBlank)?.let(Uri::parse))
                            .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                            .setExtras(Bundle().apply {
                                putString("media_source", entry.optString("source")); putInt("bitrate", entry.optInt("bitrate"))
                                putLong("duration", entry.optLong("duration")); putString("qualityBadge", entry.optString("qualityBadge"))
                                listOf("singers", "writer", "language", "year", "isrc", "originalProviderTitle").forEach { key -> putString(key, entry.optString(key)) }
                                val primary = entry.optJSONArray("primaryArtists")
                                putStringArrayList("primaryArtists", ArrayList((0 until (primary?.length() ?: 0))
                                    .map { primary!!.getString(it) }.filter(String::isNotBlank)))
                                val savedCredits = com.example.data.repository.CanonicalArtistIdentity.resolveEncodedTrackCredits(
                                    entry.optString("artistCredits"),
                                    id,
                                    fallbackRaw = known[id]?.artistCredits
                                )
                                if (savedCredits.isNotBlank() && savedCredits != "[]") {
                                    putString("artistCredits", savedCredits)
                                }
                                putLong("playlist_entry_id", entry.optLong("playlistEntryId", 0L))
                                putBoolean("isLiked", known[id]?.isLiked ?: entry.optBoolean("isLiked"))
                                putBoolean("isLossless", entry.optBoolean("isLossless"))
                                putBoolean("recommendation_only", entry.optBoolean("recommendationOnly"))
                                putBoolean("queue_collection", entry.optBoolean("queueCollection"))
                                val mode = entry.optString("playbackMode")
                                putPlaybackMode(PlaybackMode.entries.firstOrNull { it.name == mode })
                                MoodRadio.fromId(entry.optString("moodRadio"))?.let { putMoodRadio(it) }
                                entry.optString("artistRadio").takeIf(String::isNotBlank)?.let { artist ->
                                    putArtistRadio(artist, shuffle = entry.optBoolean("artistRadioShuffle"))
                                }
                                entry.optJSONObject("enhancerOrigin")?.let { origin ->
                                    com.example.playback.SourceTransitionOrigin.keys.forEach { key -> when (val value = origin.opt(key)) {
                                        is Boolean -> putBoolean(key, value)
                                        is Number -> putInt(key, value.toInt())
                                        is String -> putString(key, value)
                                    } }
                                }
                            }).build()
                        MediaItem.Builder().setMediaId(id).setUri(url).setMediaMetadata(metadata).build()
                    }
                }
                val index = root.getInt("index")
                val position = root.getLong("position")
                if (index !in items.indices || position < 0L || !items.all(::isReal)) return@localDataPreparation null
                val order = root.optJSONArray("order")?.let { values ->
                    if (values.length() != items.size) emptyList()
                    else List(values.length()) { values.optInt(it, C.INDEX_UNSET) }
                        .takeIf { isQueueOrder(it, items.size) }.orEmpty()
                }.orEmpty()
                val repeat = root.optInt("repeat", Player.REPEAT_MODE_OFF)
                    .takeIf { it in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL } ?: Player.REPEAT_MODE_OFF
                synchronized(publicationLock) {
                    latest?.takeUnless { it.items.isEmpty() } ?: if (checkpointGeneration.get() == startedAt && latest == null) {
                        Snapshot(items, index, position, root.optBoolean("shuffle"), repeat, order).also { latest = it }
                    } else null
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: java.io.FileNotFoundException) { null }
        catch (e: Exception) { android.util.Log.w("PlaybackSession", "Saved session is unavailable: ${e.message}"); null }
    }
}
