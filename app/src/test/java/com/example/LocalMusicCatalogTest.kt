package com.example

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.MediaStore
import androidx.room.Room
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.example.data.local.LocalAudioLocation
import com.example.data.local.LocalFileState
import com.example.data.local.LocalAudioMetadata
import com.example.service.PlaybackSessionStore
import com.example.service.localRecordingReference
import com.example.service.localRecordingTrack
import com.example.service.withLocalRecording
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalAudioFilter
import com.example.data.local.LocalMusicCatalog
import com.example.data.local.MusicDatabase
import com.example.data.local.PlaylistEntity
import com.example.data.local.TrackEntity
import com.example.data.remote.AudioRoutingService
import com.example.data.repository.StreamResolver
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LocalMusicCatalogTest {
    @Test fun retriesAndExpiresPendingMovesAfterRestartWithoutCatalogueEvents() = runBlocking {
        val app: Application = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        val file = File(app.cacheDir, "digest.wav").apply { writeBytes(pcmWave()) }
        val opens = AtomicInteger(0)
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "audio/wav"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                sortOrder: String?) = MatrixCursor(projection ?: emptyArray())
            override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor {
                if (uri.lastPathSegment == "2") {
                    opens.incrementAndGet()
                    throw java.io.FileNotFoundException()
                }
                return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
            }
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val volume = MediaStore.getExternalVolumeNames(app).minOrNull() ?: "external"
        val scope = "media:$volume"
        fun uri(id: Int) = Uri.withAppendedPath(MediaStore.Files.getContentUri(volume), id.toString())
        val firstJob = SupervisorJob()
        val restoredJob = SupervisorJob()
        val dbName = "digest_restart_test.db"
        app.deleteDatabase(dbName)
        fun openDatabase() = Room.databaseBuilder(app, MusicDatabase::class.java, dbName).build()
        var database = openDatabase()
        var dao = database.localAudioDao()
        val start = System.currentTimeMillis()
        val pendingExpiry = start + 18_000L
        try {
            val pending = requireNotNull(LocalAudioMetadata.read(app, LocalAudioMetadata.Candidate(uri(1), "Retry.wav", "Music",
                file.length(), 1, scope = scope), 0)).copy(uri = uri(2).toString(), relocationFrom = "old",
                    relocationExpiresAt = pendingExpiry, fingerprint = "pending")
            val healthy = pending.copy(id = "healthy", uri = uri(3).toString(), title = "Healthy", searchText = "healthy", relocationFrom = "",
                relocationExpiresAt = 0, fingerprint = "independent")
            val old = pending.copy(id = "old", uri = uri(4).toString(), relocationFrom = "", relocationExpiresAt = 0,
                contentDigest = "a".repeat(64))
            dao.save(listOf(pending, healthy, old))
            dao.saveLocations(listOf(pending, healthy, old).map { row ->
                LocalAudioLocation(row.uri, row.id, scope, 0,
                    if (row.id == old.id) LocalFileState.DELETED.code else LocalFileState.READY.code, 0)
            })
            val power = shadowOf(app.getSystemService(PowerManager::class.java))
            power.setIsPowerSaveMode(true)
            val catalog = LocalMusicCatalog(app, database, scope = CoroutineScope(firstJob + Dispatchers.IO))
            suspend fun entry(id: String) = dao.byId(listOf(id)).single()
            suspend fun waitUntil(condition: suspend () -> Boolean) = withTimeout(8_000L) {
                while (!condition()) delay(25L)
            }
            waitUntil { entry(pending.id).digestRetryCount == 1 }
            assertTrue(entry(healthy.id).contentDigest.isEmpty())
            power.setIsPowerSaveMode(false)
            waitUntil { entry(healthy.id).contentDigest.length == 64 }
            val retryAt = entry(pending.id).digestRetryAfter
            assertTrue(retryAt >= start + 15_000L)
            assertEquals(1, opens.get())
            assertTrue(catalog.tracks("Retry", "", "", "Title", 10, 0).isEmpty())
            firstJob.cancelAndJoin()
            database.close()
            database = openDatabase()
            dao = database.localAudioDao()

            // Start just before the stored deadline and provide no refresh signal.
            val offset = retryAt - System.currentTimeMillis() - 250L
            val restored = LocalMusicCatalog(app, database, now = { System.currentTimeMillis() + offset },
                scope = CoroutineScope(restoredJob + Dispatchers.IO))
            waitUntil { entry(pending.id).digestRetryCount == 2 }
            assertTrue(entry(pending.id).digestRetryAfter >= retryAt + 30_000L)
            assertEquals(2, opens.get())
            waitUntil { restored.tracks("Retry", "", "", "Title", 10, 0).isNotEmpty() }
            assertEquals(pending.id, restored.tracks("Retry", "", "", "Title", 10, 0).single().id)
            assertEquals("a".repeat(64), entry(old.id).contentDigest)
            assertTrue(file.isFile)
        } finally {
            firstJob.cancelAndJoin()
            restoredJob.cancelAndJoin()
            database.close()
            app.deleteDatabase(dbName)
        }
    }

    @Test fun paginatesAndRescansAuthorizedMetadataWithoutChangingSavedTrackIdentity() = runBlocking {
        val app: Application = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        val wave = File(app.cacheDir, "example.wav").apply { writeBytes(pcmWave()) }
        val aiff = File(app.cacheDir, "reference.aiff").apply { writeBytes(pcmAiff()) }
        val moving = largeWave(File(app.cacheDir, "moving.wav"), 7)
        val ambiguous = largeWave(File(app.cacheDir, "ambiguous.wav"), 9)
        val inaccessibleIds = mutableSetOf<Long>()
        val oldArtwork = File(app.noBackupFilesDir, "library-artwork/old/cover").apply {
            parentFile!!.mkdirs()
            java.io.RandomAccessFile(this, "rw").use { it.setLength(96L * 1024 * 1024) }
            setLastModified(1L)
        }
        var inaccessible: Long? = null
        val fake = File(app.cacheDir, "malformed.wav").apply { writeText("This is not PCM.") }
        val contents = (1L..131L).associateWith { if (it == 131L) "Invalid.wav" else "Song %03d.wav".format(it) }.toMutableMap()
        contents[130L] = "Reference.aiff"
        var scanFailure = false
        var generation = 1L
        val rowGenerations = mutableMapOf<Long, Long>()
        val selections = mutableListOf<String>()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun call(method: String, arg: String?, extras: Bundle?): Bundle = Bundle().apply {
                when (method) {
                    "get_version" -> putString(Intent.EXTRA_TEXT, "fixture-version")
                    "get_generation" -> putLong(Intent.EXTRA_INDEX, generation)
                }
            }
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                sortOrder: String?): MatrixCursor? {
                if (selection != null) selections.add(selection)
                if (scanFailure && (selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L) >= 128) return null
                return MatrixCursor(projection ?: emptyArray()).apply {
                val after = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                for ((id, name) in contents.toSortedMap()) {
                    if (selection?.contains("_id = ?") == true && id != after) continue
                    if (selection?.contains("_id > ?") == true && id <= after) continue
                    if (uri.pathSegments.size == 3 && uri.lastPathSegment?.toLongOrNull() != id) continue
                    val rowGeneration = rowGenerations[id] ?: 1L
                    if (selection?.contains("generation_modified > ?") == true && selectionArgs != null &&
                        rowGeneration !in (selectionArgs[selectionArgs.size - 2].toLong() + 1)..selectionArgs.last().toLong()) continue
                    addRow(projection.orEmpty().map<String, Any?> { column ->
                        when (column) {
                            MediaStore.MediaColumns._ID -> id
                            MediaStore.MediaColumns.DISPLAY_NAME -> name
                            MediaStore.MediaColumns.SIZE -> when (id) {
                                129L, 132L, 133L -> moving.length()
                                128L, 134L, 135L -> ambiguous.length()
                                130L, in 136L..147L -> aiff.length()
                                else -> wave.length()
                            }
                            MediaStore.MediaColumns.DATE_ADDED -> id
                            MediaStore.MediaColumns.DATE_MODIFIED,
                            MediaStore.MediaColumns.GENERATION_MODIFIED -> rowGeneration
                            MediaStore.MediaColumns.RELATIVE_PATH -> "Music/Collection/"
                            else -> null
                        }
                    }.toTypedArray())
                }
            }
            }
            override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor {
                if (uri.lastPathSegment?.toLongOrNull() in inaccessibleIds ||
                    inaccessible != null && uri.lastPathSegment?.toLongOrNull() == inaccessible)
                    throw java.io.FileNotFoundException()
                val file = when (uri.lastPathSegment?.toLongOrNull()) {
                    129L, 132L, 133L -> moving
                    128L, 134L, 135L -> ambiguous
                    130L, in 136L..147L -> aiff
                    131L -> fake
                    else -> wave
                }
                return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
            }
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val volume = MediaStore.getExternalVolumeNames(app).minOrNull() ?: "external"
        val movingUri = Uri.withAppendedPath(MediaStore.Files.getContentUri(volume), "129")
        val reachedCheckpoint = CompletableDeferred<Unit>()
        val interruptedDigest = launch(Dispatchers.IO) {
            LocalAudioMetadata.contentDigest(app, movingUri, moving.length(), progress = {}) {
                reachedCheckpoint.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(8_000L) { reachedCheckpoint.await() }
        interruptedDigest.cancelAndJoin()
        assertTrue(moving.isFile)
        val database = Room.inMemoryDatabaseBuilder(app, MusicDatabase::class.java).build()
        try {
            val catalog = LocalMusicCatalog(app, database)
            catalog.refresh()
            catalog.completeDigests()
            val accessible = catalog.tracks("", "", "", "Title", 1, 0).single()
            database.localAudioDao().save((1..20).map { id ->
                accessible.copy(id = "unavailable-$id", uri = "content://ungranted/audio/$id",
                    scope = "content://ungranted/tree/music", title = "000 $id")
            })
            database.localAudioDao().saveLocations((1..20).map { id ->
                LocalAudioLocation("content://ungranted/audio/$id", "unavailable-$id", "content://ungranted/tree/music",
                    0L, LocalFileState.READY.code, 0L)
            })
            val first = catalog.tracks("", "", "", "Title", 128, 0)
            assertEquals(128, first.size)
            val rest = catalog.tracks("", "", "", "Title", 128, 128)
            assertEquals(130, (first + rest).map { it.id }.toSet().size)
            assertEquals(2, rest.size)
            val testAiff = catalog.tracks("Reference", "", "", "Title", 10, 0).single()
            assertEquals("AIFF", testAiff.codec)
            assertEquals("Tag Artist", testAiff.artist)
            assertEquals("Tag Album", testAiff.album)
            assertEquals(24, testAiff.bitDepth)
            assertEquals(44_100, testAiff.sampleRate)
            val cover = File(requireNotNull(Uri.parse(testAiff.artwork).path))
            assertTrue(cover.isFile)
            assertFalse("An unreferenced older image cannot keep new covers out", oldArtwork.exists())
            assertTrue(cover.delete())
            catalog.refresh()
            catalog.loadVisibleArtwork(listOf(testAiff.id))
            assertEquals(testAiff.artwork, catalog.tracks("Reference", "", "", "Title", 10, 0).single().artwork)
            assertTrue(cover.isFile)
            val original = catalog.tracks("Song 001", "", "", "Title", 10, 0).single()
            assertFalse(StreamResolver.needsResolution(original.track()))
            assertFalse(StreamResolver.needsResolution(original.track().copy(audioUrl = "")))
            val filter = LocalAudioFilter()
            val collection = catalog.collection("", "Folders", "Music/Collection", "Added", filter)
            assertEquals(130, collection.size)
            assertEquals(testAiff.id, collection.first().id)
            assertEquals(original.id, collection.last().id)
            assertEquals(130, catalog.count("", "", "", filter))
            assertEquals(130, catalog.groups("", "Folders", 64, 0).single().count)
            assertEquals(collection.map { it.id }.toSet(),
                catalog.collection("", "", "", "Title", filter, shuffle = true).map { it.id }.toSet())
            assertEquals(0, catalog.count("", "", "", filter.copy(excludedFolders = listOf("Music/Collection"))))
            assertEquals(1, catalog.count("tag album", "", "", filter))
            assertEquals(2, catalog.count("", "", "", filter.copy(minDurationMs = 1000)))
            generation = 2L
            rowGenerations[130L] = generation
            selections.clear()
            catalog.refresh(full = false, reconcile = false, changedRows = listOf(Uri.parse(testAiff.uri)))
            assertTrue(selections.any { it.contains("generation_modified > ?") })
            assertTrue(selections.any { it.contains("_id = ?") })
            assertTrue(selections.none { it.startsWith("_id > ?") && !it.contains("generation_modified > ?") })
            assertEquals(2L, catalog.tracks("Reference", "", "", "Title", 10, 0).single().generation)
            scanFailure = true
            catalog.refresh()
            assertEquals(130, catalog.count("", "", "", filter))
            assertTrue(catalog.scanIncomplete.value)
            scanFailure = false
            val remoteMatch = original.track().copy(id = "yt_123", source = "YOUTUBE", audioUrl = "https://example.com/track")
            assertEquals(2, AudioRoutingService.mergeTracks(listOf(original.track(), remoteMatch)).size)
            database.musicDao().mergeTrackMetadata(TrackEntity.fromMusicTrack(original.track()).copy(isLiked = true))
            val playlist = database.musicDao().insertPlaylist(PlaylistEntity(title = "Local tracks"))
            database.musicDao().appendPlaylistTrack(playlist, TrackEntity.fromMusicTrack(original.track()))

            val oldAmbiguous = catalog.tracks("Song 128", "", "", "Title", 10, 0).single()
            val movingOriginal = catalog.tracks("Song 129", "", "", "Title", 10, 0).single()
            assertTrue(movingOriginal.size > 8 * 1024 * 1024)
            assertEquals(64, movingOriginal.contentDigest.length)
            database.musicDao().mergeTrackMetadata(TrackEntity.fromMusicTrack(movingOriginal.track()).copy(isLiked = true))
            contents[1L] = "Renamed.wav"
            contents.remove(129L)
            contents[132L] = "Moved.wav"
            contents.remove(2L)
            catalog.refresh()
            catalog.completeDigests()
            val renamed = catalog.tracks("Renamed", "", "", "Title", 10, 0).single()
            assertEquals(original.id, renamed.id)
            assertTrue(catalog.tracks("Song 002", "", "", "Title", 10, 0).isEmpty())
            val moved = catalog.tracks("Moved", "", "", "Title", 10, 0).single()
            assertEquals(movingOriginal.id, moved.id)
            val localReference = MediaItem.Builder().setMediaId(moved.id).setUri(localRecordingReference(moved.id))
                .setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply { putLong("playlist_entry_id", 77L) }).build())
                .build()
            assertTrue(PlaybackSessionStore.isReal(localReference))
            assertEquals(moved.uri, catalog.resolve(movingOriginal.track())?.audioUrl)
            val recovered = requireNotNull(catalog.resolve(localReference.localRecordingTrack()))
            val media = withLocalRecording(localReference, recovered)
            assertEquals(moved.uri, media.localConfiguration?.uri.toString())
            assertEquals(77L, media.mediaMetadata.extras?.getLong("playlist_entry_id"))
            assertEquals(movingOriginal.id, recovered.id)
            assertTrue(database.musicDao().getTrackById(movingOriginal.id)!!.isLiked)

            inaccessible = 132L
            assertNull(catalog.resolve(recovered))
            assertEquals(LocalFileState.INACCESSIBLE.code,
                database.localAudioDao().locationByUri(listOf(moved.uri)).single().state)
            assertEquals(0, catalog.count("Moved", "", "", filter))
            val alternative = Uri.parse(moved.uri).buildUpon().path(Uri.parse(moved.uri).path!!.replace("/file/", "/audio/media/")).build()
            database.localAudioDao().saveLocations(listOf(LocalAudioLocation(alternative.toString(), moved.id,
                moved.scope, moved.seen, LocalFileState.READY.code, 0L)))
            inaccessible = null
            assertEquals(alternative.toString(), catalog.resolve(recovered)?.audioUrl)
            database.localAudioDao().missing(moved.scope, alternative.toString())
            catalog.refresh()
            assertEquals(moved.uri, catalog.resolve(recovered)?.audioUrl)
            contents[133L] = "Independent copy.wav"
            catalog.refresh()
            assertNotEquals(movingOriginal.id, catalog.tracks("Independent copy", "", "", "Title", 10, 0).single().id)
            assertTrue(database.musicDao().getTrackById(original.id)!!.isLiked)
            assertEquals(original.id, database.musicDao().playlistTracks(playlist).single().id)

            contents.remove(128L)
            contents[134L] = "Ambiguous first.wav"
            contents[135L] = "Ambiguous second.wav"
            catalog.refresh()
            catalog.completeDigests()
            val copies = catalog.tracks("Ambiguous", "", "", "Title", 10, 0)
            assertEquals(2, copies.size)
            assertFalse(copies.any { it.id == oldAmbiguous.id })
            assertNull(catalog.resolve(oldAmbiguous.track()))

            val dao = database.localAudioDao()
            val originalLocation = dao.locationByUri(listOf(original.uri)).single()
            val overlapping = originalLocation.copy(scope = "content://test/tree/overlap")
            dao.saveLocations(listOf(overlapping))
            assertEquals(2, dao.locationByUri(listOf(original.uri)).size)
            dao.missing(overlapping.scope, overlapping.uri)
            assertEquals(original.uri, catalog.resolve(original.track())?.audioUrl)

            val retryRows = first.filter { it.uri.substringAfterLast('/').toLong() in 10L..49L }
            assertEquals(40, retryRows.size)
            val retryLocations = dao.locationByUri(retryRows.map { it.uri })
            inaccessibleIds += 10L..49L
            val now = System.currentTimeMillis()
            dao.saveLocations(retryLocations.map { it.copy(state = LocalFileState.INACCESSIBLE.code, retryAfter = 1L) })
            catalog.retryDueFiles(listOf(original.scope), now)
            var attempts = dao.locationByUri(retryRows.map { it.uri })
            assertEquals(32, attempts.count { it.retryCount == 1 })
            assertEquals(8, attempts.count { it.retryCount == 0 })
            catalog.retryDueFiles(listOf(original.scope), now + 20_000L)
            catalog.retryDueFiles(listOf(original.scope), now + 20_000L)
            attempts = dao.locationByUri(retryRows.map { it.uri })
            assertEquals(40, attempts.count { it.retryCount == 2 })
            assertTrue(attempts.all { it.retryAfter >= now + 30_000L })
            inaccessibleIds.clear()
            catalog.retryDueFiles(listOf(original.scope), now + 60_000L)
            catalog.retryDueFiles(listOf(original.scope), now + 60_000L)
            assertTrue(dao.locationByUri(retryRows.map { it.uri }).all { it.state == LocalFileState.READY.code && it.retryCount == 0 })

            for (id in 136L..147L) contents[id] = "Extra image $id.aiff"
            catalog.refresh()
            val visibleCovers = catalog.tracks("Reference", "", "", "Title", 20, 0)
            assertEquals(13, visibleCovers.size)
            assertTrue(cover.delete())
            catalog.loadVisibleArtwork(visibleCovers.map { it.id })
            assertTrue(catalog.tracks("Reference", "", "", "Title", 20, 0).all { it.artwork == testAiff.artwork })

            assertTrue(LocalAudioMetadata.ownsDownloadStorage(app.noBackupFilesDir,
                File(app.noBackupFilesDir, "offline_audio/record/media/0.exo")))
            assertFalse(LocalAudioMetadata.ownsDownloadStorage(app.noBackupFilesDir,
                File(app.noBackupFilesDir, "offline_audio_copy/0.exo")))

            shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
            assertTrue(catalog.tracks("", "", "", "Title", 128, 0).isEmpty())
            assertEquals(0, catalog.count("", "", "", filter))
            assertTrue(catalog.groups("", "Folders", 64, 0).isEmpty())
            assertTrue(catalog.collection("", "", "", "Title", filter).isEmpty())
            catalog.refresh()
            assertEquals(original.id, database.musicDao().playlistTracks(playlist).single().id)
            assertTrue(wave.isFile)
        } finally { database.close() }
    }

    private fun largeWave(file: File, marker: Int): File {
        val bytes = 12 * 1024 * 1024
        val header = pcmWave().copyOf(44)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(4, bytes + 36).putInt(40, bytes)
        java.io.RandomAccessFile(file, "rw").use {
            it.write(header)
            it.setLength(bytes.toLong() + header.size)
            it.seek(1024)
            it.write(marker)
        }
        return file
    }

    private fun pcmWave() = ByteBuffer.allocate(444).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(436).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(2).putInt(44_100).putInt(176_400).putShort(4).putShort(16)
        put("data".toByteArray()).putInt(400)
    }.array()

    private fun pcmAiff(): ByteArray {
        val tags = java.io.ByteArrayOutputStream().apply {
            fun frame(id: String, value: ByteArray) {
                write(id.toByteArray())
                write(ByteBuffer.allocate(6).putInt(value.size).array())
                write(value)
            }
            for ((id, text) in listOf("TIT2" to "Reference", "TPE1" to "Tag Artist", "TALB" to "Tag Album")) {
                frame(id, byteArrayOf(0) + text.toByteArray())
            }
            val png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPYoBEAAAK0ASl262lYAAAAAElFTkSuQmCC")
            frame("APIC", byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + png)
        }.toByteArray()
        val id3 = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, (tags.size shr 7).toByte(),
            (tags.size and 127).toByte()) + tags
        val size = 654 + 8 + id3.size + (id3.size and 1)
        return ByteBuffer.allocate(size).apply {
            put("FORM".toByteArray()).putInt(size - 8).put("AIFFCOMM".toByteArray()).putInt(18)
            putShort(2).putInt(100).putShort(24).putShort(0x400e).putLong(44_100L shl 48)
            put("SSND".toByteArray()).putInt(608).putInt(0).putInt(0)
            position(654)
            put("ID3 ".toByteArray()).putInt(id3.size).put(id3)
        }.array()
    }
}
