package com.example.playback

import android.content.Context
import android.media.MediaDataSource
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import com.example.data.local.LocalMusicCatalog
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.downloads.OfflineDownloads
import com.example.performance.AppDispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class CastMediaRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1
}

internal fun castMediaRange(value: String?, size: Long): CastMediaRange? {
    if (size <= 0) return null
    if (value == null) return CastMediaRange(0, size - 1)
    val match = Regex("bytes=([0-9]{0,19})-([0-9]{0,19})").matchEntire(value) ?: return null
    val start = match.groupValues[1]
    val end = match.groupValues[2]
    if (start.isEmpty()) {
        val suffix = end.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return CastMediaRange((size - suffix).coerceAtLeast(0), size - 1)
    }
    val from = start.toLongOrNull()?.takeIf { it in 0 until size } ?: return null
    val to = (if (end.isEmpty()) size - 1 else end.toLongOrNull() ?: return null).coerceAtMost(size - 1)
    return CastMediaRange(from, to).takeIf { to >= from }
}

internal data class CastMediaSource(val mime: String, val source: String, val open: () -> MediaDataSource?)

internal fun castMediaMime(value: String?): String? = when (value?.lowercase(java.util.Locale.ROOT)) {
    "audio/mp3", "audio/mpeg" -> "audio/mpeg"
    "audio/mp4", "audio/x-m4a" -> "audio/mp4"
    "audio/aac", "audio/aac-adts" -> "audio/aac"
    "audio/flac", "audio/x-flac" -> "audio/flac"
    "audio/wav", "audio/x-wav", "audio/wave" -> "audio/wav"
    "audio/ogg", "application/ogg" -> "audio/ogg"
    "audio/webm" -> "audio/webm"
    else -> null
}

internal suspend fun prepareCastMedia(context: Context, item: MediaItem): CastMediaSource? = withContext(AppDispatchers.Io) {
    val uri = item.localConfiguration?.uri ?: return@withContext null
    if (item.localConfiguration?.drmConfiguration != null) return@withContext null
    if (uri.scheme == OfflineDownloads.SCHEME) {
        val downloads = OfflineDownloads.get(context)
        downloads.loadLedger()
        val record = downloads.records.value[item.mediaId] ?: return@withContext null
        val mime = castMediaMime(record.plan?.mime) ?: return@withContext null
        if (downloads.localTrack(record.track) == null) return@withContext null
        return@withContext CastMediaSource(mime, "Offline download") { downloads.openProgressiveRead(item.mediaId) }
    }
    if (!isLocalRecording(item.mediaId)) return@withContext null
    val metadata = item.mediaMetadata
    val track = MusicTrack(item.mediaId, metadata.title.toString(), metadata.artist.toString(),
        metadata.albumTitle.toString(), 0, "", uri.toString(), source = "LOCAL")
    val recording = LocalMusicCatalog.get(context).resolve(track) ?: return@withContext null
    val address = Uri.parse(recording.audioUrl).takeIf { it.scheme == "content" } ?: return@withContext null
    val providerMime = castMediaMime(context.contentResolver.getType(address))
    fun open(): MediaDataSource? {
        val descriptor = context.contentResolver.openAssetFileDescriptor(address, "r") ?: return null
        try {
            val length = descriptor.length
            if (length <= 0 || descriptor.startOffset < 0L || descriptor.startOffset > Long.MAX_VALUE - length) {
                descriptor.close()
                return null
            }
            val stream = descriptor.createInputStream()
            try { stream.channel.position(descriptor.startOffset) }
            catch (_: IOException) { stream.close(); return null }
            return object : MediaDataSource() {
                override fun getSize() = length
                override fun readAt(position: Long, bytes: ByteArray, offset: Int, size: Int): Int {
                    if (position !in 0 until length) return -1
                    return android.system.Os.pread(descriptor.fileDescriptor, bytes, offset,
                        minOf(size.toLong(), length - position).toInt(), descriptor.startOffset + position)
                }
                override fun close() = stream.close()
            }
        } catch (failure: Exception) {
            descriptor.close()
            throw failure
        }
    }
    val mime = open()?.use { stream ->
        providerMime ?: castHeaderMime(stream)
    } ?: return@withContext null
    CastMediaSource(mime, "Local file", ::open)
}

private fun castHeaderMime(stream: MediaDataSource): String? {
    val head = ByteArray(16)
    if (stream.readAt(0, head, 0, head.size) < head.size) return null
    fun at(offset: Int, chars: String) = chars.indices.all { head[offset + it].toInt() == chars[it].code }
    return when {
        at(0, "fLaC") -> "audio/flac"
        at(0, "OggS") -> "audio/ogg"
        at(0, "RIFF") && at(8, "WAVE") -> "audio/wav"
        at(4, "ftyp") -> "audio/mp4"
        else -> null
    }
}

/** One scoped listener per explicitly authorized Cast session. The receiver address, not a request header, identifies the peer. */
internal class CastLanMedia(
    bind: Inet4Address,
    private val receiver: Inet4Address,
    private val onClosed: () -> Unit = {},
    private val now: () -> Long = SystemClock::elapsedRealtime
) : AutoCloseable {
    private val random = SecureRandom()
    private val origin = "http://${bind.hostAddress}"
    private val socket = ServerSocket().apply {
        try {
            bind(InetSocketAddress(bind, 0), 8)
            soTimeout = 2_000
        } catch (failure: Exception) { close(); throw failure }
    }
    private val workers = ThreadPoolExecutor(0, 4, 10, TimeUnit.SECONDS, SynchronousQueue())
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val routes = ConcurrentHashMap<String, CastMediaSource>()
    private val closed = AtomicBoolean()
    private val deadline = now() + 8 * 60 * 60_000L
    @Volatile private var lease = now() + 120_000L

    init {
        Thread(::accept, "WavTape Cast media").apply { isDaemon = true; start() }
    }

    fun publish(media: CastMediaSource): String? {
        if (!active || routes.size >= 375) return null
        val secret = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val path = "/media/$secret"
        routes[path] = media
        return "$origin:${socket.localPort}$path"
    }

    val active: Boolean get() = !closed.get() && now() < minOf(lease, deadline)
    fun renew() { if (active) lease = now() + 120_000L }

    private fun accept() {
        try {
            while (active) {
                val connection = try { socket.accept() } catch (_: SocketTimeoutException) { continue }
                if (connection.inetAddress != receiver || !active) {
                    connection.close()
                    continue
                }
                clients.add(connection)
                try { workers.execute {
                    try { connection.use(::serve) }
                    catch (_: Exception) { }
                    finally { clients.remove(connection) }
                } } catch (_: RejectedExecutionException) {
                    clients.remove(connection)
                    connection.close()
                }
            }
        } catch (_: IOException) { }
        finally { close() }
    }

    private fun serve(connection: Socket) {
        connection.soTimeout = 2_000
        val input = BufferedInputStream(connection.getInputStream())
        val output = BufferedOutputStream(connection.getOutputStream())
        val headerDeadline = now() + 4_000L
        fun line(limit: Int): String {
            val line = StringBuilder()
            while (line.length < limit && now() < headerDeadline) {
                when (val c = input.read()) {
                    13 -> { if (input.read() == 10) return line.toString() else throw IOException() }
                    in 32..126, 9 -> line.append(c.toChar())
                    else -> throw IOException()
                }
            }
            throw IOException()
        }
        fun respond(code: String, headers: String = "", length: Long = 0) {
            output.write(("HTTP/1.1 $code\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                "Access-Control-Allow-Origin: *\r\nAccess-Control-Expose-Headers: Content-Range, Accept-Ranges\r\n" +
                "Content-Length: $length\r\n$headers\r\n").toByteArray(Charsets.US_ASCII))
        }

        val fields = line(256).split(' ')
        if (fields.size != 3 || fields[2] !in setOf("HTTP/1.0", "HTTP/1.1")) return
        val method = fields[0]
        var range: String? = null
        var total = 0
        while (true) {
            val header = line(2048)
            if (header.isEmpty()) break
            total += header.length + 2
            if (total > 8192 || ':' !in header) return
            if (header.substringBefore(':').equals("Range", true)) {
                if (range != null) return
                range = header.substringAfter(':').trim()
            }
        }
        if (!active) return
        val media = routes[fields[1]]
        when {
            media == null -> respond("404 Not Found")
            method == "OPTIONS" -> respond("204 No Content",
                "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: Range\r\n")
            method !in setOf("GET", "HEAD") -> respond("405 Method Not Allowed", "Allow: GET, HEAD, OPTIONS\r\n")
            else -> {
                val stream = media.open() ?: return
                stream.use {
                    val size = stream.size
                    val interval = castMediaRange(range, size)
                    if (interval == null) {
                        respond("416 Range Not Satisfiable", "Content-Range: bytes */$size\r\n")
                    } else {
                        val partial = if (range == null) "" else "Content-Range: bytes ${interval.start}-${interval.end}/$size\r\n"
                        respond(if (range == null) "200 OK" else "206 Partial Content",
                            "Accept-Ranges: bytes\r\nContent-Type: ${media.mime}\r\n$partial", interval.length)
                        if (method == "GET") {
                            val buffer = ByteArray(32 * 1024)
                            var position = interval.start
                            while (active && position <= interval.end) {
                                val count = stream.readAt(position, buffer, 0, minOf(buffer.size.toLong(), interval.end - position + 1).toInt())
                                if (count <= 0) throw IOException()
                                output.write(buffer, 0, count)
                                position += count
                            }
                        }
                    }
                }
            }
        }
        output.flush()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        routes.clear()
        runCatching { socket.close() }
        clients.forEach { runCatching { it.close() } }
        workers.shutdownNow()
        onClosed()
    }
}

internal fun localCastEndpoint(context: Context, peer: InetAddress): CastLanMedia? {
    val receiver = peer as? Inet4Address ?: return null
    if (!receiver.isSiteLocalAddress) return null
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val network = manager.activeNetwork ?: return null
    val caps = manager.getNetworkCapabilities(network) ?: return null
    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
        !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return null
    fun sameSubnet(source: InetAddress, prefix: Int): Boolean {
        if (source !is Inet4Address || !source.isSiteLocalAddress || prefix !in 8..32) return false
        val from = source.address
        val to = receiver.address
        return (0 until 4).all { index ->
            val bits = (prefix - index * 8).coerceIn(0, 8)
            val mask = (0xff shl (8 - bits)) and 0xff
            ((from[index].toInt() xor to[index].toInt()) and mask) == 0
        }
    }
    val local = manager.getLinkProperties(network)?.linkAddresses
        ?.firstOrNull { sameSubnet(it.address, it.prefixLength) }?.address as? Inet4Address ?: return null
    lateinit var callback: ConnectivityManager.NetworkCallback
    val server = CastLanMedia(local, receiver, {
        runCatching { manager.unregisterNetworkCallback(callback) }
    })
    callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(changed: Network) { if (changed != network) server.close() }
        override fun onLost(lost: Network) { if (lost == network) server.close() }
        override fun onLinkPropertiesChanged(changed: Network, properties: android.net.LinkProperties) {
            if (changed == network && properties.linkAddresses.none { it.address == local }) server.close()
        }
    }
    try {
        manager.registerDefaultNetworkCallback(callback)
        if (manager.activeNetwork != network) server.close()
    } catch (_: RuntimeException) { server.close() }
    return server.takeIf { it.active }
}
