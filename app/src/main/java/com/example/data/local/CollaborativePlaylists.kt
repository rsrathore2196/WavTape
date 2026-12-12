package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalAudioFile
import com.example.data.remote.CatalogHttpException
import com.example.data.remote.catalogRequest
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

@Entity(tableName = "collaborative_playlists",
    indices = [Index(value = ["remoteId"], unique = true)],
    foreignKeys = [ForeignKey(entity = PlaylistEntity::class, parentColumns = ["playlistId"],
        childColumns = ["playlistId"], onDelete = ForeignKey.CASCADE)])
internal data class CollaborativePlaylist(
    @PrimaryKey val playlistId: Long, val remoteId: String, val role: String,
    val snapshot: String, val pending: String, val nextSequence: Long, val problem: String
)

@Dao
internal interface CollaborativePlaylistDao {
    @Query("SELECT * FROM collaborative_playlists WHERE playlistId = :id")
    fun observe(id: Long): Flow<CollaborativePlaylist?>
    @Query("SELECT * FROM collaborative_playlists WHERE playlistId = :id")
    suspend fun mapping(id: Long): CollaborativePlaylist?
    @Query("SELECT * FROM collaborative_playlists WHERE remoteId = :id")
    suspend fun remote(id: String): CollaborativePlaylist?
    @Query("SELECT COUNT(*) FROM collaborative_playlists")
    suspend fun count(): Int
    @Upsert suspend fun save(value: CollaborativePlaylist)
    @Query("DELETE FROM collaborative_playlists WHERE playlistId = :id")
    suspend fun detach(id: Long)
}

internal data class CollaborativeMember(val id: String, val name: String, val role: String)
internal data class CollaborationDetails(val role: String, val contributors: Map<String, String>,
    val members: List<CollaborativeMember>, val hasPendingEdits: Boolean, val problem: String) {
    val editable get() = problem.isEmpty() && role in setOf("owner", "editor")
}

private val remoteIdentifier = Regex("[a-zA-Z0-9_-]{16,96}")
private val publicTrackId = Regex("(?:yt_[a-zA-Z0-9_-]{11}|online_[a-zA-Z0-9_-]{1,64})")
private val mediaType = "application/json".toMediaType()

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun CollaborativePlaylist.details(): CollaborationDetails {
    val data = JSONObject(snapshot)
    return CollaborationDetails(role, data.getJSONArray("tracks").objects().associate {
        it.getString("id") to it.getString("contributor")
    }, data.getJSONArray("members").objects().map {
        CollaborativeMember(it.getString("id"), it.getString("name"), it.getString("role"))
    }, JSONArray(pending).length() > 0, problem)
}

internal fun collaborativePublicTrack(track: MusicTrack): JSONObject? {
    if (track.isLocalAudioFile() || !track.id.matches(publicTrackId)) return null
    fun safeLabel(value: String) = value.filterNot(Char::isISOControl).trim().take(180)
        .takeIf { it.isNotBlank() && "://" !in it }
    val title = safeLabel(track.fullTitle) ?: return null
    val artist = safeLabel(track.artist) ?: return null
    return JSONObject().put("id", track.id).put("title", title).put("artist", artist)
}

internal fun collaborationServerUrl(raw: String): HttpUrl? {
    val url = raw.trim().takeIf { it.length <= 1024 }?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
        url.encodedPath != "/") return null
    return url
}

/** Optional, one server per device identity. Room retains the replica and the acknowledged edit sequence. */
internal class CollaborativePlaylistStore(private val context: Context, private val db: MusicDatabase) {
    private data class Credential(val url: HttpUrl, val token: String)
    private val dao = db.collaborativePlaylistDao()
    private val music = db.musicDao()
    private val auth = Mutex()
    private val operations = Mutex()
    private val preferences by lazy {
        val master = MasterKey.Builder(context, "wavtape.collaboration.master")
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(context, "collaboration_secure", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build()
    private var cooldownUntil = 0L

    fun observe(id: Long): Flow<CollaborativePlaylist?> = dao.observe(id)
    fun details(row: CollaborativePlaylist?): CollaborationDetails? = row?.details()

    private fun credential(): Credential? = preferences.getString("identity", null)?.let {
        val json = JSONObject(it)
        Credential(requireNotNull(collaborationServerUrl(json.getString("server"))), json.getString("token"))
    }

    suspend fun configured(): Boolean = withContext(AppDispatchers.Io) { credential() != null }

    suspend fun register(address: String, name: String) = withContext(AppDispatchers.Io) {
        auth.withLock {
            val url = requireNotNull(collaborationServerUrl(address)) { "Enter an HTTPS server address without a path" }
            require(name.isNotBlank() && name.length <= 56) { "Enter a display name" }
            val known = credential()
            if (known?.url == url) return@withLock
            check(known == null || dao.count() == 0) { "Keep local copies of existing collaborations before changing servers" }
            val response = request(url, null, listOf("register"), JSONObject().put("name", name.trim()))
            val token = response.getString("token")
            require(token.matches(remoteIdentifier))
            check(preferences.edit().putString("identity",
                JSONObject().put("server", url.toString()).put("token", token).toString()).commit())
        }
    }

    suspend fun enable(playlist: PlaylistWithTracks) = withContext(AppDispatchers.Io) {
        operations.withLock {
            val id = playlist.playlist.playlistId
            if (dao.mapping(id) != null) return@withLock
            check(db.smartPlaylistDao().rule(id) == null) { "Smart playlists cannot be shared for manual editing" }
            val tracks = playlist.musicTracks.distinctBy { it.id }.map { track ->
                requireNotNull(collaborativePublicTrack(track)) { "This playlist contains a recording without a public catalogue ID" }
            }
            require(tracks.size <= 1000) { "Collaborative playlists support up to 1,000 tracks" }
            val credential = checkNotNull(credential()) { "Set up a collaboration server first" }
            val attemptKey = "enable:$id"
            val attempt = preferences.getString(attemptKey, null) ?: UUID.randomUUID().toString().also {
                check(preferences.edit().putString(attemptKey, it).commit())
            }
            val snapshot = call(credential, listOf("playlists"), JSONObject().put("request", attempt)
                .put("title", playlist.playlist.title).put("tracks", JSONArray(tracks)))
            saveRemote(snapshot, id)
            preferences.edit().remove(attemptKey).apply()
        }
    }

    suspend fun join(code: String): Long = withContext(AppDispatchers.Io) {
        operations.withLock {
            val credential = checkNotNull(credential()) { "Set up a collaboration server first" }
            val invite = code.trim()
            require(invite.matches(remoteIdentifier)) { "Enter a valid invitation code" }
            val snapshot = call(credential, listOf("join"), JSONObject().put("code", invite))
            saveRemote(snapshot, dao.remote(snapshot.getString("id"))?.playlistId)
        }
    }

    suspend fun invitation(id: Long, role: String): String = manage(id, "invite", JSONObject().put("role", role)).getString("code")

    suspend fun changeMember(id: Long, user: String, role: String) {
        manage(id, "member", JSONObject().put("user", user).put("role", role), saveResponse = true)
    }

    suspend fun disable(id: Long) {
        manage(id, "disable", JSONObject())
        detach(id)
    }

    suspend fun detach(id: Long) = operations.withLock { dao.detach(id) }

    private suspend fun manage(id: Long, action: String, body: JSONObject, saveResponse: Boolean = false): JSONObject =
        withContext(AppDispatchers.Io) {
            operations.withLock {
                val mapping = checkNotNull(dao.mapping(id))
                check(mapping.role == "owner")
                val result = call(checkNotNull(credential()), listOf("playlists", mapping.remoteId, action), body)
                if (saveResponse) saveRemote(result, id)
                result
            }
        }

    /** Returns false for ordinary playlists. Shared edits survive process death before synchronization. */
    suspend fun edit(id: Long, edit: JSONObject): Boolean = withContext(AppDispatchers.Io) {
        val handled = operations.withLock {
            val current = dao.mapping(id) ?: return@withLock false
            check(current.details().editable) { "Your role cannot edit this playlist" }
            val pending = JSONArray(current.pending)
            check(pending.length() < 128) { "Reconnect to sync pending edits before making more changes" }
            edit.put("sequence", current.nextSequence)
            pending.put(edit)
            val next = current.copy(pending = pending.toString(), nextSequence = current.nextSequence + 1)
            db.withTransaction {
                dao.save(next)
                materialize(next)
            }
            true
        }
        if (handled) {
            CollaborationSyncWorker.schedule(context, id)
            sync(id)
        }
        handled
    }

    suspend fun sync(id: Long) = withContext(AppDispatchers.Io) {
        operations.withLock {
            val mapping = dao.mapping(id) ?: return@withLock
            if (mapping.problem.isNotEmpty()) return@withLock
            val saved = credential() ?: return@withLock
            val time = android.os.SystemClock.elapsedRealtime()
            if (time < cooldownUntil) return@withLock
            try {
                val pending = JSONArray(mapping.pending)
                val root = listOf("playlists", mapping.remoteId)
                val result = if (pending.length() == 0) call(saved, root) else {
                    val batch = JSONArray(List(minOf(pending.length(), 32)) { pending.getJSONObject(it) })
                    call(saved, root + "edits", JSONObject().put("edits", batch))
                }
                saveRemote(result, id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: CatalogHttpException) {
                when (failure.status) {
                    401, 403 -> dao.save(mapping.copy(problem = "Access changed. Refresh to check your current role."))
                    409 -> dao.save(mapping.copy(problem = "The server rejected a queued edit. Refresh to restore the server’s order."))
                    429 -> cooldownUntil = time + (failure.retryAfter ?: 60).coerceIn(1, 600) * 1_000
                    else -> cooldownUntil = time + 10_000
                }
            } catch (_: IOException) {
                cooldownUntil = time + 10_000
            }
        }
    }

    suspend fun recheck(id: Long) = withContext(AppDispatchers.Io) {
        operations.withLock {
            val mapping = checkNotNull(dao.mapping(id))
            val response = call(checkNotNull(credential()), listOf("playlists", mapping.remoteId))
            val acknowledged = response.getLong("applied")
            db.withTransaction {
                // Recheck after a rejected batch intentionally replaces that batch with the server snapshot.
                dao.save(mapping.copy(pending = "[]", nextSequence = acknowledged + 1, problem = ""))
                saveRemote(response, id)
            }
        }
    }

    private suspend fun saveRemote(snapshot: JSONObject, id: Long?): Long = db.withTransaction {
        val remoteId = snapshot.getString("id")
        val role = snapshot.getString("role")
        val applied = snapshot.getLong("applied")
        require(remoteId.matches(remoteIdentifier) && role in setOf("owner", "editor", "viewer") && applied in 0 until Long.MAX_VALUE)
        val tracks = snapshot.getJSONArray("tracks")
        require(tracks.length() <= 1_000)
        require(snapshot.getJSONArray("members").length() <= 64)
        val playlist = id ?: music.insertPlaylist(PlaylistEntity(title = snapshot.getString("title").take(120)))
        val previous = dao.mapping(playlist)
        check(previous == null || previous.remoteId == remoteId)
        val pending = previous?.let { JSONArray(it.pending).objects().filter { edit -> edit.getLong("sequence") > applied } }.orEmpty()
        val retained = if (role == "viewer") emptyList() else pending
        val binding = CollaborativePlaylist(playlist, remoteId, role, snapshot.toString(), JSONArray(retained).toString(),
            maxOf(retained.lastOrNull()?.getLong("sequence") ?: 0L, applied) + 1, "")
        if (previous != binding) {
            dao.save(binding)
            materialize(binding)
        }
        playlist
    }

    private suspend fun materialize(binding: CollaborativePlaylist) {
        val addresses = LinkedHashMap<String, JSONObject>()
        val snapshot = JSONObject(binding.snapshot)
        for (track in snapshot.getJSONArray("tracks").objects()) {
            val id = track.getString("id")
            if (id.matches(publicTrackId)) addresses.putIfAbsent(id, track)
        }
        for (edit in JSONArray(binding.pending).objects()) {
            val id = edit.optString("trackId")
            when (edit.getString("kind")) {
                "add" -> edit.getJSONObject("track").let { addresses.putIfAbsent(it.getString("id"), it) }
                "remove" -> addresses.remove(id)
                "move" -> addresses.remove(id)?.let { track ->
                    val rest = addresses.toMap()
                    addresses.clear()
                    for ((itemId, item) in rest) {
                        if (itemId == edit.optString("before")) addresses[id] = track
                        addresses[itemId] = item
                    }
                    addresses.putIfAbsent(id, track)
                }
            }
        }
        val previous = music.playlistEntries(binding.playlistId)
        if (previous.map { it.trackId } == addresses.keys.toList()) return
        val rows = addresses.map { (id, track) ->
            val youtube = id.startsWith("yt_")
            TrackEntity(id, track.getString("title").take(180), track.getString("artist").take(180), "", 0,
                if (youtube) "https://i.ytimg.com/vi/${id.removePrefix("yt_")}/hqdefault.jpg" else "",
                if (youtube) "" else com.example.service.catalogRecordingReference(id).toString(),
                bitrateKbps = 0, qualityBadge = "", source = if (youtube) "Extended Stream" else "HD Stream")
        }
        music.insertMissingTracks(rows)
        val entries = previous.associateBy { it.trackId }
        music.deletePlaylistTrackRefs(binding.playlistId)
        music.insertPlaylistTrackRefs(rows.mapIndexed { order, track ->
            PlaylistTrackCrossRef(binding.playlistId, track.id, order, entries[track.id]?.entryId ?: 0L)
        })
    }

    internal suspend fun needsSync(id: Long): Boolean = dao.mapping(id)?.let {
        it.problem.isBlank() && JSONArray(it.pending).length() > 0
    } == true

    companion object {
        @Volatile private var instance: CollaborativePlaylistStore? = null

        fun get(context: Context): CollaborativePlaylistStore = instance ?: synchronized(this) {
            instance ?: CollaborativePlaylistStore(context.applicationContext, MusicDatabase.getDatabase(context))
                .also { instance = it }
        }
    }

    private suspend fun call(credential: Credential, path: List<String>, body: JSONObject? = null) =
        request(credential.url, credential.token, path, body)

    private suspend fun request(base: HttpUrl, token: String?, path: List<String>, body: JSONObject?): JSONObject {
        val url = base.newBuilder().addPathSegment("v1").apply { path.forEach(::addPathSegment) }.build()
        val request = Request.Builder().url(url).apply {
            token?.let { header("Authorization", "Bearer $it") }
            if (body != null) post(body.toString().toRequestBody(mediaType))
        }.build()
        return JSONObject(http.catalogRequest(request, maxResponseBytes = 1_700_000))
    }
}
