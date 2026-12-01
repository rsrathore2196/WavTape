package com.example

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.MusicTrack
import com.example.service.SessionArtworkLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SessionArtworkLoaderTest {
    @Test fun sessionArtworkUsesASharperRenditionOfTheSameCoverWithTheOriginalAsFallback() {
        val small = Uri.parse("https://lh3.googleusercontent.com/album-id=w60-h60-l90-rj?token=original")
        val large = Uri.parse("https://lh3.googleusercontent.com/album-id=w1024-h1024-l90-rj?token=original")
        assertEquals(listOf(large, small), SessionArtworkLoader.artworkCandidates(small))
        assertEquals(listOf(large), SessionArtworkLoader.artworkCandidates(large))
        val videoCover = Uri.parse("https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg?sqp=small&rs=resize")
        val highResolution = Uri.parse("https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg")
        assertEquals(listOf(highResolution, videoCover), SessionArtworkLoader.artworkCandidates(videoCover))
    }

    @Test fun localAndUnrecognizedCoversKeepTheirOriginalUris() {
        for (uri in listOf("content://media/external/audio/albumart/1", "file:///cover.jpg",
            "https://music.example/120x120.jpg?signature=keep")) {
            assertEquals(listOf(Uri.parse(uri)), SessionArtworkLoader.artworkCandidates(Uri.parse(uri)))
        }
    }

    @Test fun mediaSessionLoadsTheSameRecordingCoverBeforeItsVideoArtwork() {
        val video = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"
        val audioCover = "https://lh3.googleusercontent.com/song=w500-h500"
        val track = MusicTrack("yt_abcdefghijk", "Song", "Artist", "Album", 180_000, video, "")
        val metadata = MediaMetadata.Builder().setArtworkUri(Uri.parse(video)).build()
        val scope = CoroutineScope(SupervisorJob())
        val square = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        try {
            val loader = SessionArtworkLoader(ApplicationProvider.getApplicationContext<Application>(), scope,
                trackForMetadata = { track.takeIf { _ -> it == metadata } },
                resolveCover = { assertEquals(track, it); audioCover },
                decodeCover = {
                    assertEquals("https://lh3.googleusercontent.com/song=w1024-h1024", it.toString())
                    square
                })
            val result = loader.loadBitmapFromMetadata(metadata)
            assertSame(result, loader.loadBitmapFromMetadata(metadata))
            assertSame(square, result!!.get(5, TimeUnit.SECONDS))
        } finally { scope.cancel() }
    }

    @Test fun mediaSessionKeepsOriginalArtworkIfTheReplacementIsNotSquare() {
        val video = "https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg"
        val original = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888)
        val invalid = Bitmap.createBitmap(108, 192, Bitmap.Config.ARGB_8888)
        val track = MusicTrack("yt_abcdefghijk", "Song", "Artist", "Album", 180_000, video, "")
        val metadata = MediaMetadata.Builder().setArtworkUri(Uri.parse(video)).build()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val loader = SessionArtworkLoader(ApplicationProvider.getApplicationContext<Application>(), scope,
                trackForMetadata = { track }, resolveCover = { "https://lh3.googleusercontent.com/wrong" },
                decodeCover = { if (it.toString() == video) original else invalid })
            assertSame(original, loader.loadBitmapFromMetadata(metadata)!!.get(5, TimeUnit.SECONDS))
        } finally { scope.cancel() }
    }

    @Test fun mediaSessionRetriesTheSameArtworkAfterATransientFailure() {
        val video = Uri.parse("https://i.ytimg.com/vi/bcdefghijkl/maxresdefault.jpg")
        val cover = "https://lh3.googleusercontent.com/recovered-song=w1024-h1024"
        val track = MusicTrack("yt_bcdefghijkl", "Recovered song", "Artist", "Album", 180_000, video.toString(), "")
        val metadata = MediaMetadata.Builder().setArtworkUri(video).build()
        val scope = CoroutineScope(SupervisorJob())
        val available = AtomicBoolean(false)
        val square = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        try {
            val loader = SessionArtworkLoader(ApplicationProvider.getApplicationContext<Application>(), scope,
                trackForMetadata = { track }, resolveCover = { cover },
                decodeCover = { uri -> square.takeIf { available.get() && uri.toString() == cover } })
            val failed = requireNotNull(loader.loadBitmapFromMetadata(metadata))
            assertThrows(ExecutionException::class.java) { failed.get(5, TimeUnit.SECONDS) }

            available.set(true)
            val retried = requireNotNull(loader.loadBitmapFromMetadata(metadata))
            assertSame(square, retried.get(5, TimeUnit.SECONDS))
            assertSame(retried, loader.loadBitmapFromMetadata(metadata))
        } finally { scope.cancel() }
    }
}
