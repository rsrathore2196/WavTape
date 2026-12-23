package com.example.jam

import android.app.Application
import com.example.data.model.MusicTrack
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JamModelsAndSyncTest {

    @Test
    fun roomCodeNormalizationAndValidationMatchBackendAlphabet() {
        assertEquals("AB7K9P", JamTrackMapper.normalizeRoomCode("ab7k-9p!"))
        assertTrue(JamTrackMapper.isValidRoomCode("AB7K9P"))
        // Excluded ambiguous chars: I, L, O, 0, 1
        assertFalse(JamTrackMapper.isValidRoomCode("AB01IL"))
        assertFalse(JamTrackMapper.isValidRoomCode("ABC12"))
        assertEquals("ABCDEF", JamTrackMapper.normalizeRoomCode("io01abcdef99"))
    }

    @Test
    fun inviteIdParsingSupportsRawIdAndHttpsAndCustomSchemeLinks() {
        val id = "AbCdEfGh12345678_-xy"
        assertEquals(id, JamTrackMapper.parseInviteIdFromInput(id))
        assertEquals(id, JamTrackMapper.parseInviteIdFromInput("https://wavtape-jam-backend.vercel.app/invite/$id"))
        assertEquals(id, JamTrackMapper.parseInviteIdFromInput("wavtape://jam/invite/$id"))
        assertNull(JamTrackMapper.parseInviteIdFromInput("short"))
        assertNull(JamTrackMapper.parseInviteIdFromInput("https://example.com/rooms/AB7K9P"))
    }

    @Test
    fun trackDescriptorStrictlySanitizesUrlsAndLocalPaths() {
        val ytTrack = MusicTrack(
            id = "yt_dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            album = "Whenever You Need Somebody",
            durationMs = 213_000L,
            coverUrl = "https://lh3.googleusercontent.com/cover.jpg",
            audioUrl = "https://rr1---sn-private.googlevideo.com/videoplayback?sig=SECRET&token=TOPSECRET",
            source = "YOUTUBE",
            isrc = "gb-arl-87-00001".replace("-", ""),
            year = "Released 1987"
        )
        val descriptor = JamTrackMapper.fromMusicTrack(ytTrack)
        assertEquals("youtube_music", descriptor.provider)
        assertEquals("dQw4w9WgXcQ", descriptor.providerTrackId)
        assertEquals("yt_dQw4w9WgXcQ", descriptor.trackId)
        assertEquals("GBARL8700001", descriptor.isrc)
        assertEquals(1987, descriptor.year)
        assertEquals("https://lh3.googleusercontent.com/cover.jpg", descriptor.artworkUrl)
        assertNull(descriptor.localOnly)

        val encoded = JamJson.encodeTrack(descriptor).toString()
        assertFalse(encoded.contains("googlevideo"))
        assertFalse(encoded.contains("TOPSECRET"))
        assertFalse(encoded.contains("audioUrl"))
        assertFalse(encoded.contains("streamUrl"))
        assertFalse(encoded.contains("cookie"))

        // Signed artwork URLs and private/local URLs must be stripped.
        assertNull(JamTrackMapper.safePublicArtworkUrl("https://cdn.example.com/art.jpg?signature=abc123"))
        assertNull(JamTrackMapper.safePublicArtworkUrl("https://cdn.example.com/art.jpg?token=xyz"))
        assertNull(JamTrackMapper.safePublicArtworkUrl("http://cdn.example.com/art.jpg"))
        assertNull(JamTrackMapper.safePublicArtworkUrl("content://media/external/audio/1"))
        assertNull(JamTrackMapper.safePublicArtworkUrl("https://192.168.1.5/art.jpg"))
        assertNull(JamTrackMapper.safePublicArtworkUrl("/storage/emulated/0/Music/song.flac"))

        // Local audio tracks mark localOnly=true and never leak file paths.
        val localTrack = MusicTrack(
            id = "local-audio-42",
            title = "My Demo",
            artist = "Me",
            album = "Demos",
            durationMs = 120_000L,
            coverUrl = "content://media/external/albumart/9",
            audioUrl = "/storage/emulated/0/Music/demo.flac",
            source = "LOCAL"
        )
        val localDesc = JamTrackMapper.fromMusicTrack(localTrack)
        assertEquals("local", localDesc.provider)
        assertEquals(true, localDesc.localOnly)
        assertNull(localDesc.artworkUrl)
        assertNull(localDesc.providerTrackId)
        assertFalse(JamJson.encodeTrack(localDesc).toString().contains("/storage/"))
    }

    @Test
    fun permissionsMirrorBackendRbacMatrix() {
        // Host only mode
        assertTrue(JamPermissions.hasPermission(JamRole.HOST, JamRoomMode.HOST_ONLY, JamAction.PLAYBACK_CONTROL))
        assertTrue(JamPermissions.hasPermission(JamRole.CO_HOST, JamRoomMode.HOST_ONLY, JamAction.PLAYBACK_CONTROL))
        assertFalse(JamPermissions.hasPermission(JamRole.PARTICIPANT, JamRoomMode.HOST_ONLY, JamAction.PLAYBACK_CONTROL))
        assertFalse(JamPermissions.hasPermission(JamRole.PARTICIPANT, JamRoomMode.HOST_ONLY, JamAction.QUEUE_ADD))
        assertTrue(JamPermissions.hasPermission(JamRole.PARTICIPANT, JamRoomMode.HOST_ONLY, JamAction.CHAT_SEND))

        // Collaborative mode
        assertTrue(JamPermissions.hasPermission(JamRole.PARTICIPANT, JamRoomMode.COLLABORATIVE, JamAction.PLAYBACK_CONTROL))
        assertTrue(JamPermissions.hasPermission(JamRole.PARTICIPANT, JamRoomMode.COLLABORATIVE, JamAction.QUEUE_ADD))
        assertFalse(JamPermissions.hasPermission(JamRole.PARTICIPANT, JamRoomMode.COLLABORATIVE, JamAction.QUEUE_CLEAR))
        assertFalse(JamPermissions.hasPermission(JamRole.CO_HOST, JamRoomMode.COLLABORATIVE, JamAction.ROOM_CLOSE))
        assertFalse(JamPermissions.hasPermission(JamRole.CO_HOST, JamRoomMode.COLLABORATIVE, JamAction.ROOM_SET_MODE))
        assertTrue(JamPermissions.hasPermission(JamRole.CO_HOST, JamRoomMode.COLLABORATIVE, JamAction.INVITE_ROTATE))
        assertTrue(JamPermissions.hasPermission(JamRole.CO_HOST, JamRoomMode.COLLABORATIVE, JamAction.PARTICIPANT_KICK, JamRole.PARTICIPANT))
        assertFalse(JamPermissions.hasPermission(JamRole.CO_HOST, JamRoomMode.COLLABORATIVE, JamAction.PARTICIPANT_KICK, JamRole.HOST))
        assertTrue(JamPermissions.hasPermission(JamRole.HOST, JamRoomMode.COLLABORATIVE, JamAction.ROOM_CLOSE))
    }

    @Test
    fun clockSyncAndAuthoritativePositionHandleScheduledStartsAndRate() {
        var fakeNow = 10_000L
        val clock = JamClockSync { fakeNow }
        // Server is +500ms ahead of client clock, RTT = 40ms
        clock.recordPong(clientSentMs = 10_000L, serverReceivedMs = 10_520L, serverSentMs = 10_520L, clientReceivedMs = 10_040L)
        assertEquals(500L, clock.offsetMs)
        assertEquals(40L, clock.rttMs)
        assertEquals(10_500L, clock.serverNowMs())

        val track = JamTrackDescriptor("yt_abc", "youtube_music", title = "Song", artists = listOf("Artist"), durationMs = 200_000L)
        val scheduledPlayback = JamPlaybackState(
            status = JamPlaybackStatus.PLAYING,
            track = track,
            positionMs = 30_000L,
            positionAnchorServerMs = 11_000L,
            scheduledStartServerMs = 11_000L,
            playbackRate = 1.5f
        )
        // Before scheduled start: stay at anchor position
        assertEquals(30_000L, JamClockSync.computeAuthoritativePositionMs(scheduledPlayback, 10_800L))
        // 2s after scheduled start at 1.5x speed: +3000ms
        assertEquals(33_000L, JamClockSync.computeAuthoritativePositionMs(scheduledPlayback, 13_000L))
        // Clamped to track duration
        assertEquals(200_000L, JamClockSync.computeAuthoritativePositionMs(scheduledPlayback, 999_000L))
    }
}
