package com.example

import android.app.Application
import com.example.data.local.collaborationServerUrl
import com.example.data.local.collaborativePublicTrack
import com.example.data.model.MusicTrack
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CollaborativePlaylistPolicyTest {
    @Test fun collaborationRequiresHttpsWithoutEmbeddedCredentialsOrPaths() {
        assertEquals("https://music.example:8443/", collaborationServerUrl("https://music.example:8443").toString())
        listOf("http://music.example", "https://user:pass@music.example", "https://music.example/?token=x",
            "https://music.example/v1", "https://music.example/#token").forEach {
            assertNull(it, collaborationServerUrl(it))
        }
    }

    @Test fun publicTrackSerializationOmitsAudioArtworkAndPrivateSources() {
        val track = MusicTrack("yt_dQw4w9WgXcQ", "Recording", "Artist", "Album", 1000,
            "file:///private/art.jpg", "https://private.example/audio?token=secret")
        assertEquals(setOf("id", "title", "artist"), collaborativePublicTrack(track)?.keys()?.asSequence()?.toSet())
        assertNull(collaborativePublicTrack(track.copy(id = "local-audio-x", source = "LOCAL")))
        assertNull(collaborativePublicTrack(track.copy(id = "addon-custom")))
        assertNull(collaborativePublicTrack(track.copy(artist = "https://private.example/token")))
    }
}
