package com.example

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalMusicCatalog
import com.example.data.local.MusicDatabase
import com.example.data.local.PlaylistEntity
import com.example.data.local.TrackEntity
import com.example.data.remote.AudioRoutingService
import com.example.data.repository.StreamResolver
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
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
    @Test fun paginatesAndRescansAuthorizedMetadataWithoutChangingSavedTrackIdentity() = runBlocking {
        val app: Application = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        val wave = File(app.cacheDir, "example.wav").apply { writeBytes(pcmWave()) }
        val aiff = File(app.cacheDir, "reference.aiff").apply { writeBytes(pcmAiff()) }
        val fake = File(app.cacheDir, "malformed.wav").apply { writeText("This is not PCM.") }
        val contents = (1L..131L).associateWith { if (it == 131L) "Invalid.wav" else "Song %03d.wav".format(it) }.toMutableMap()
        contents[130L] = "Reference.aiff"
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                sortOrder: String?) = MatrixCursor(projection ?: emptyArray()).apply {
                val after = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                for ((id, name) in contents.toSortedMap()) {
                    if (id <= after) continue
                    addRow(projection.orEmpty().map<String, Any?> { column ->
                        when (column) {
                            MediaStore.MediaColumns._ID -> id
                            MediaStore.MediaColumns.DISPLAY_NAME -> name
                            MediaStore.MediaColumns.SIZE -> wave.length()
                            MediaStore.MediaColumns.DATE_MODIFIED,
                            MediaStore.MediaColumns.GENERATION_MODIFIED -> 1
                            MediaStore.MediaColumns.RELATIVE_PATH -> "Music/Collection/"
                            else -> null
                        }
                    }.toTypedArray())
                }
            }
            override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor {
                val file = when (uri.lastPathSegment?.toLongOrNull()) { 130L -> aiff; 131L -> fake; else -> wave }
                return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
            }
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val database = Room.inMemoryDatabaseBuilder(app, MusicDatabase::class.java).build()
        try {
            val catalog = LocalMusicCatalog(app, database)
            catalog.refresh()
            val first = catalog.tracks("", "", "", "Title", 128, 0)
            val rest = catalog.tracks("", "", "", "Title", 128, 128)
            assertEquals(130, (first + rest).map { it.id }.toSet().size)
            assertEquals(2, rest.size)
            val testAiff = catalog.tracks("Reference", "", "", "Title", 10, 0).single()
            assertEquals("AIFF", testAiff.codec)
            assertEquals(24, testAiff.bitDepth)
            assertEquals(44_100, testAiff.sampleRate)
            val original = catalog.tracks("Song 001", "", "", "Title", 10, 0).single()
            assertFalse(StreamResolver.needsResolution(original.track()))
            val remoteMatch = original.track().copy(id = "yt_123", source = "YOUTUBE", audioUrl = "https://example.com/track")
            assertEquals(2, AudioRoutingService.mergeTracks(listOf(original.track(), remoteMatch)).size)
            database.musicDao().mergeTrackMetadata(TrackEntity.fromMusicTrack(original.track()).copy(isLiked = true))
            val playlist = database.musicDao().insertPlaylist(PlaylistEntity(title = "Local tracks"))
            database.musicDao().appendPlaylistTrack(playlist, TrackEntity.fromMusicTrack(original.track()))

            contents[1L] = "Renamed.wav"
            contents.remove(2L)
            catalog.refresh()
            val renamed = catalog.tracks("Renamed", "", "", "Title", 10, 0).single()
            assertEquals(original.id, renamed.id)
            assertTrue(catalog.tracks("Song 002", "", "", "Title", 10, 0).isEmpty())
            assertTrue(database.musicDao().getTrackById(original.id)!!.isLiked)
            assertEquals(original.id, database.musicDao().playlistTracks(playlist).single().id)
            shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
            assertTrue(catalog.tracks("", "", "", "Title", 128, 0).isEmpty())
            catalog.refresh()
            assertEquals(original.id, database.musicDao().playlistTracks(playlist).single().id)
            assertTrue(wave.isFile)
        } finally { database.close() }
    }

    private fun pcmWave() = ByteBuffer.allocate(444).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(436).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(2).putInt(44_100).putInt(176_400).putShort(4).putShort(16)
        put("data".toByteArray()).putInt(400)
    }.array()

    private fun pcmAiff() = ByteBuffer.allocate(654).apply {
        put("FORM".toByteArray()).putInt(646).put("AIFFCOMM".toByteArray()).putInt(18)
        putShort(2).putInt(100).putShort(24).putShort(0x400e).putLong(44_100L shl 48)
        put("SSND".toByteArray()).putInt(608).putInt(0).putInt(0)
    }.array()
}
