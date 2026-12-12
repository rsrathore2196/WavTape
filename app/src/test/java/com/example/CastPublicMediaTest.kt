package com.example

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.example.playback.publicCastItem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CastPublicMediaTest {
    private fun item(url: String) = MediaItem.Builder().setMediaId("public-id").setUri(url)
        .setMediaMetadata(MediaMetadata.Builder().setTitle("Recording")
            .setArtworkUri(Uri.parse("file:///private/art.png"))
            .setExtras(Bundle().apply { putString("private_token", "never transmit") }).build())
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse("content://private/source")).build())
        .build()

    @Test fun receiverGetsOnlyPublicTransportAndPublicMetadata() {
        val address = "https://archive.org/download/recording/track%201.flac"
        val public = requireNotNull(publicCastItem(item(address)))
        assertEquals(address, public.localConfiguration?.uri.toString())
        assertEquals("audio/flac", public.localConfiguration?.mimeType)
        assertNull(public.mediaMetadata.extras)
        assertNull(public.mediaMetadata.artworkUri)
        assertNull(public.requestMetadata.mediaUri)
    }

    @Test fun rejectsPrivateAndUnsupportedTransportReferences() {
        for (address in listOf("https://archive.org/download/item/song.flac?token=private",
            "https://user@archive.org/download/item/song.flac", "https://archive.org.example.test/download/item/song.flac",
            "https://archive.org/download/item/song.dsf", "content://recording/private.wav",
            "xtreme-offline://saved/32", "https://archive.org/details/item")) {
            assertNull(address, publicCastItem(item(address)))
        }
    }

    @Test fun mixedQueueUsesOccurrencePositionsInTheShuffledOrder() {
        val order = listOf(4, 2, 0, 3, 1)
        val selection = requireNotNull(com.example.playback.castQueueWindow(order, 0, setOf(4, 2, 0, 1)))
        assertEquals(listOf(4, 2, 0), selection.indices)
        assertEquals(2, selection.start)
        assertNull(com.example.playback.castQueueWindow(order, 3, setOf(4, 2, 0, 1)))
    }

    @Test fun eligibleUnsignedSaavnAudioCanCastButPrivateAddressesCannot() {
        val address = "https://aac.saavncdn.com/123/example_320.mp4"
        assertEquals("audio/mp4", publicCastItem(item(address))?.localConfiguration?.mimeType)
        assertNull(publicCastItem(item(address + "?token=secret")))
        assertNull(publicCastItem(item("https://aac.saavncdn.com.evil.test/123/example_320.mp4")))
    }
}
