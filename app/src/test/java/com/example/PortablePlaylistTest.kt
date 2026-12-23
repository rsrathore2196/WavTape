package com.example

import android.app.Application
import com.example.data.importer.PortablePlaylist
import com.example.data.importer.portableM3u
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistTrackCrossRef
import com.example.data.local.PlaylistWithTracks
import com.example.data.local.TrackEntity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PortablePlaylistTest {
    private val public = TrackEntity("yt_dQw4w9WgXcQ", "Sample", "Singer", "Album", 211_000,
        "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?secret=value", "https://private.example/?key=secret")
    private val local = public.copy(id = "local-audio-abc", title = "Local cover", source = "LOCAL",
        coverUrl = "file:///storage/private/art.png", audioUrl = "content://private/audio")
    private val playlist = PlaylistWithTracks(PlaylistEntity(1, "Evening", "A few favorites"), listOf(public, local),
        listOf(PlaylistTrackCrossRef(1, public.id, 0, 1), PlaylistTrackCrossRef(1, local.id, 1, 2),
            PlaylistTrackCrossRef(1, public.id, 2, 3)))

    @Test fun preservesMetadataAndDuplicateOccurrencesWithoutTransportData() {
        val export = PortablePlaylist.from(playlist, includeSnapshot = true)
        val json = export.encode()
        assertEquals(export, PortablePlaylist.read(json.byteInputStream()))
        assertEquals(listOf("Sample", "Local cover", "Sample"), export.tracks.map { it.title })
        assertEquals(listOf(public.id, "", public.id), export.tracks.map { it.id })
        for (secret in listOf("private.example", "content://", "file://", "secret", "local-audio-abc")) assertFalse(json.contains(secret))
        assertTrue(export.readable().endsWith("Download WavTape:\nhttps://wavtape.pages.dev/"))
    }

    @Test fun ignoresLegacyRulesAndRejectsVersionsSizesAndPrivatePathMetadata() {
        val export = PortablePlaylist.from(playlist, includeSnapshot = false)
        assertTrue(PortablePlaylist.read(export.encode().byteInputStream()).tracks.isEmpty())
        val withLegacyRules = export.encode().dropLast(1) + ",\"rules\":{\"any\":false,\"sort\":\"TITLE\",\"limit\":100,\"conditions\":[]}}"
        assertEquals(export.title, PortablePlaylist.read(withLegacyRules.byteInputStream()).title)
        assertThrows(IllegalArgumentException::class.java) {
            PortablePlaylist.read(export.encode().replace("\"version\":1", "\"version\":9").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortablePlaylist.read(ByteArray(2 * 1024 * 1024 + 1).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortablePlaylist.read(export.encode().replace("Evening", "file:///storage/private").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortablePlaylist.read(export.encode().replace("\"version\":1", "\"version\":1.1").byteInputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortablePlaylist.read(("{\"tracks\":" + "[".repeat(10_000) + "]".repeat(10_000) + "}").byteInputStream())
        }
    }

    @Test fun sharesArchiveIdentityAndSupportsEmptyOrdinaryPlaylists() {
        val archive = public.copy(id = "ia_collection:song.flac", source = "INTERNET_ARCHIVE",
            audioUrl = "https://archive.org/download/collection/song.flac")
        val rows = listOf(archive, archive.copy(id = "ia_collection:private.flac",
            audioUrl = "https://archive.org/download/collection/private.flac?token=private"))
        val imported = PortablePlaylist.from(PlaylistWithTracks(playlist.playlist, rows), true)
        assertEquals(listOf(archive.id, ""), PortablePlaylist.read(imported.encode().byteInputStream()).tracks.map { it.id })
        val empty = PortablePlaylist.from(PlaylistWithTracks(playlist.playlist, emptyList()), true)
        assertEquals(empty, PortablePlaylist.read(empty.encode().byteInputStream()))
    }

    @Test fun unavailableOccurrencesKeepTheirSlotsAndProgressCountsDuplicates() = kotlinx.coroutines.runBlocking<Unit> {
        val rows = PortablePlaylist.from(playlist, true).tracks
        val checked = mutableListOf<Int>()
        val result = PortablePlaylist.resolveOccurrences(rows, checked::add) {
            if (it.id == public.id) it.metadata() else null
        }
        assertEquals(listOf(public.id, null, public.id), result.map { it?.id })
        assertEquals(listOf(3), checked)
    }

    @Test fun m3u8HasOnlyCompatiblePublicFiles() {
        val archive = public.toMusicTrack().copy(id = "ia_collection:song.flac",
            audioUrl = "https://archive.org/download/collection/song.flac")
        val key = requireNotNull(com.example.data.remote.ArchiveFileKey.fromId(archive.id))
        com.example.data.remote.ArchiveFileEvidence.remember(key, archive)
        val exported = portableM3u(listOf(public.toMusicTrack(), archive, local.toMusicTrack()))
        assertEquals("#EXTM3U\n#EXTINF:211,Singer - Sample\nhttps://archive.org/download/collection/song.flac\n", exported)
    }
}
