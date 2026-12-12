package com.example.service

import android.media.MediaDataSource
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec

internal data class CachedAnalysisMedia(val version: String, val source: MediaDataSource)

/** Bounded, cache-only random access for audio inspection. */
internal class CacheAnalysisReader(
    private val uri: Uri, private val factory: DataSource.Factory, private val length: Long,
    private val byteBudget: Long = 24L * 1024 * 1024,
    private val onClose: () -> Unit = {}
) : MediaDataSource() {
    private var reader: DataSource? = null
    private var offset = -1L
    private var closed = false
    private var analyzedBytes = 0L

    @Synchronized
    override fun readAt(position: Long, bytes: ByteArray, start: Int, size: Int): Int {
        if (closed || position !in 0 until length) return -1
        if (size == 0) return 0
        if (reader == null || offset != position) {
            reader?.close()
            val source = factory.createDataSource()
            reader = source
            try { source.open(DataSpec.Builder().setUri(uri).setPosition(position).build()) }
            catch (error: Exception) { reader = null; source.close(); throw error }
            offset = position
        }
        val budget = byteBudget - analyzedBytes
        if (budget <= 0) throw java.io.IOException("Analysis read budget reached")
        val read = checkNotNull(reader).read(bytes, start, minOf(size.toLong(), length - offset, budget).toInt())
        if (read > 0) {
            offset += read
            analyzedBytes += read
        }
        return read
    }

    override fun getSize(): Long = length

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try { reader?.close() } finally { reader = null; onClose() }
    }
}
