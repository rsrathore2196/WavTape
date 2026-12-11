package com.example.data.cache

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import coil.imageLoader
import com.example.performance.AppDispatchers
import com.example.performance.backgroundCpuParallelism
import com.example.ui.util.blurredPopupPixels
import com.example.ui.util.samplePlayerArtwork
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val ArtistBackdropEdge = 64
private const val ArtistArtworkDetail = .03f

internal data class ArtistArtwork(val source: String, val bitmap: Bitmap)
internal data class ArtistBackdrop(val image: ImageBitmap, val textRegion: Color)

@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal object ArtistBackdropCache {
    private const val VERSION = "artist-backdrop-v1"
    private const val MAX_AGE = 7L * 24 * 60 * 60 * 1000
    private data class Entry(val value: ArtistBackdrop, val createdAt: Long)
    private class Flight(val mutex: Mutex = Mutex(), var users: Int = 0)
    // Coil owns the persistent quota, eviction, and accounting. Only small textures
    // remain in RAM, and a source being processed never locks unrelated sources.
    private val cache = LruCache<String, Entry>(48)
    private val flights = mutableMapOf<String, Flight>()
    private val preparation = Semaphore(backgroundCpuParallelism(
        Runtime.getRuntime().availableProcessors()).coerceAtMost(2))
    private var generation = 0L

    private fun key(context: Context, source: String) =
        "${System.identityHashCode(context.applicationContext)}:$VERSION:$source"
    private fun fresh(time: Long) = System.currentTimeMillis() - time in 0 until MAX_AGE
    private fun cached(key: String) = cache.get(key)?.takeIf { fresh(it.createdAt) }?.value
    internal fun clearMemory() = synchronized(flights) { generation++; cache.evictAll() }

    private suspend fun get(context: Context, source: String, bitmap: Bitmap?): ArtistBackdrop? {
        val key = key(context, source)
        cached(key)?.let { return it }
        val flight = synchronized(flights) { flights.getOrPut(key) { Flight() }.also { it.users++ } }
        try {
            return flight.mutex.withLock {
                cached(key)?.let { return@withLock it }
                preparation.withPermit {
                    val version = synchronized(flights) { generation }
                    val diskKey = "$VERSION:$source"
                    val stored = withContext(AppDispatchers.Io) { read(context, diskKey) }
                    val entry = stored ?: bitmap?.let {
                        withContext(AppDispatchers.Artwork) { prepare(it) }?.let { prepared ->
                            Entry(prepared, System.currentTimeMillis())
                        }
                    } ?: return@withPermit null
                    if (stored == null) withContext(AppDispatchers.Io) {
                        write(context, diskKey, entry, version)
                    }
                    synchronized(flights) {
                        if (version == generation) cache.put(key, entry)
                    }
                    entry.value
                }
            }
        } finally {
            synchronized(flights) { if (--flight.users == 0) flights.remove(key) }
        }
    }

    private fun read(context: Context, key: String): Entry? = try {
        context.imageLoader.diskCache?.openSnapshot(key)?.use { snapshot ->
            DataInputStream(snapshot.data.toFile().inputStream().buffered()).use { input ->
                val created = input.readLong()
                val width = input.readInt()
                val height = input.readInt()
                val contrast = input.readInt()
                if (!fresh(created) || width !in 1..ArtistBackdropEdge || height !in 1..ArtistBackdropEdge) null
                else {
                    val pixels = IntArray(width * height) { input.readInt() }
                    val image = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
                    Entry(ArtistBackdrop(image, Color(contrast)), created)
                }
            }
        }
    } catch (_: java.io.IOException) { null } catch (_: IllegalStateException) { null }

    private fun write(context: Context, key: String, entry: Entry, version: Long) {
        val disk = context.imageLoader.diskCache ?: return
        val editor = synchronized(flights) {
            if (generation == version) disk.openEditor(key) else null
        } ?: return
        var committed = false
        try {
            val image = entry.value.image.asAndroidBitmap()
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            editor.metadata.toFile().writeBytes(byteArrayOf(1))
            DataOutputStream(editor.data.toFile().outputStream().buffered()).use { output ->
                output.writeLong(entry.createdAt)
                output.writeInt(image.width)
                output.writeInt(image.height)
                output.writeInt(entry.value.textRegion.toArgb())
                pixels.forEach(output::writeInt)
            }
            editor.commit()
            committed = true
        } catch (_: java.io.IOException) { /* Artwork remains usable in memory. */ }
        finally { if (!committed) runCatching { editor.abort() } }
    }

    fun peek(context: Context, source: String): ArtistBackdrop? = cached(key(context, source))

    suspend fun restore(context: Context, source: String): ArtistBackdrop? = get(context, source, null)
    suspend fun prepare(context: Context, artwork: ArtistArtwork): ArtistBackdrop? =
        get(context, artwork.source, artwork.bitmap)

    private fun prepare(bitmap: Bitmap): ArtistBackdrop? {
        if (bitmap.isRecycled || Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) return null
        val ratio = ArtistBackdropEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
        val small = if (ratio >= 1f) bitmap else Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
            (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
            true
        )
        return try {
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            if (pixels.none { it ushr 24 != 0 }) return null
            val sample = samplePlayerArtwork(pixels, small.width, small.height)
            val texture = sample.blurredPopupPixels(.032f, passes = 2)
            for (index in texture.indices) {
                texture[index] = ColorUtils.blendARGB(texture[index], sample.pixels[index], ArtistArtworkDetail)
            }
            val image = Bitmap.createBitmap(texture, sample.width, sample.height, Bitmap.Config.ARGB_8888)
                .apply { prepareToDraw() }
                .asImageBitmap()
            // Sample the artwork behind the artist name and track line.
            val textRegion = sampleArtistTextRegion(texture, sample.width, sample.height)
            ArtistBackdrop(image, textRegion)
        } finally {
            if (small !== bitmap) small.recycle()
        }
    }

    private fun sampleArtistTextRegion(pixels: IntArray, width: Int, height: Int): Color {
        val left = width * 2 / 5
        val right = (width * 9 / 10).coerceAtLeast(left + 1)
        val top = height / 5
        val bottom = (height / 2).coerceAtLeast(top + 1)
        var red = 0
        var green = 0
        var blue = 0
        for (y in top until bottom) for (x in left until right) {
            val pixel = pixels[y * width + x]
            red += android.graphics.Color.red(pixel)
            green += android.graphics.Color.green(pixel)
            blue += android.graphics.Color.blue(pixel)
        }
        val count = (right - left) * (bottom - top)
        return Color(red / count, green / count, blue / count)
    }
}
