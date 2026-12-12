package com.example

import android.app.Application
import android.media.MediaDataSource
import com.example.playback.CastLanMedia
import com.example.playback.CastMediaRange
import com.example.playback.CastMediaSource
import com.example.playback.castMediaRange
import com.example.playback.reconcileCastOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CastLanMediaTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address

    @Test fun rangesRejectOverflowMultiplePartsAndBadOrder() {
        assertEquals(CastMediaRange(0, 7), castMediaRange(null, 8))
        assertEquals(CastMediaRange(4, 7), castMediaRange("bytes=4-", 8))
        assertEquals(CastMediaRange(6, 7), castMediaRange("bytes=-2", 8))
        assertEquals(CastMediaRange(6, 7), castMediaRange("bytes=6-100", 8))
        for (bad in listOf("bytes=6-2", "bytes=1-2,4-7", "bytes=9223372036854775808-", "bytes=8-", "bytes=-0"))
            assertNull(bad, castMediaRange(bad, 8))
    }

    @Test fun realSocketServesOnlyAuthorizedScopedRangesAndExpires() {
        val time = AtomicLong(10_000)
        val bytes = "abcdefgh".toByteArray()
        var opens = 0
        CastLanMedia(loopback, loopback, now = time::get).use { server ->
            val uri = URI(requireNotNull(server.publish(CastMediaSource("audio/flac", "fixture") {
                opens++
                object : MediaDataSource() {
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                        val amount = minOf(size, bytes.size - position.toInt())
                        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + amount)
                        return amount
                    }
                    override fun getSize() = bytes.size.toLong()
                    override fun close() {}
                }
            })))
            val partial = request(uri, "GET", uri.path, "Range: bytes=2-4\r\n")
            assertTrue(partial.startsWith("HTTP/1.1 206"))
            assertTrue(partial.contains("Content-Range: bytes 2-4/8"))
            assertTrue(partial.endsWith("\r\n\r\ncde"))
            assertTrue(request(uri, "HEAD", uri.path).endsWith("Content-Type: audio/flac\r\n\r\n"))
            assertTrue(request(uri, "GET", "/media/missing").startsWith("HTTP/1.1 404"))
            assertTrue(request(uri, "GET", uri.path + "/../private").startsWith("HTTP/1.1 404"))
            assertTrue(request(uri, "GET", uri.path, "Range: bytes=9-\r\n").startsWith("HTTP/1.1 416"))
            assertEquals("", runCatching { request(uri, "GET", uri.path, source = "127.0.0.2") }.getOrDefault(""))
            assertEquals(3, opens)
            time.addAndGet(121_000)
            assertFalse(server.active)
            assertEquals("", runCatching { request(uri, "GET", uri.path) }.getOrDefault(""))
        }
    }

    @Test fun replacementsPreserveUnprojectedOccurrencesAndShuffleOrder() {
        val queue = listOf("duplicate-1", "unsupported", "duplicate-2", "track", "unprojected")
        val play = listOf("unsupported", "duplicate-1", "duplicate-2", "track", "unprojected")
        val known = listOf("duplicate-1", "duplicate-2", "track")
        val result = requireNotNull(reconcileCastOrder(queue, play, known,
            listOf("track", "duplicate-2", "new"), 1, shuffle = true))
        assertEquals(listOf("unsupported", "duplicate-2", "track", "unprojected", "new"), result.queue)
        assertEquals(listOf("unsupported", "track", "duplicate-2", "new", "unprojected"), result.playback)
        assertEquals("duplicate-2", result.queue[result.selected])
        assertNull(reconcileCastOrder(queue, play, known, listOf("duplicate-1", "duplicate-1"), 1, false))
        assertNull(reconcileCastOrder(queue, play, known, listOf("unsupported"), 0, false))
    }

    private fun request(uri: URI, method: String, path: String, headers: String = "", source: String = "127.0.0.1"): String =
        Socket().use { socket ->
            socket.bind(InetSocketAddress(InetAddress.getByName(source), 0))
            socket.connect(InetSocketAddress(uri.host, uri.port), 2_000)
            socket.soTimeout = 3_000
            socket.getOutputStream().write("$method $path HTTP/1.1\r\nHost: ${uri.authority}\r\n$headers\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readText()
        }
}
