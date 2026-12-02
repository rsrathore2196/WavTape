package com.example.playback.nativeaudio

import android.content.Context
import android.util.AtomicFile
import com.example.performance.AppDispatchers
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Volume memory is local to this installation and can only reduce startup gain. */
internal object UsbVolumeMemory {
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val values = ConcurrentHashMap<String, Float>()
    private val loaded = AtomicBoolean()
    private val scheduled = AtomicBoolean()
    private val diskLock = Any()
    private val digestPattern = Regex("[a-f0-9]{64}")
    private const val LIMIT = 64

    fun deviceKey(vendor: Int, product: Int, serial: String?): String? {
        val identity = serial?.trim()?.takeIf {
            it.length in 3..128 && it.none(Char::isISOControl) &&
                it.lowercase() !in setOf("unknown", "default", "123456", "12345678", "0123456789", "serial") &&
                it.any { ch -> ch != '0' }
        } ?: return null
        return PhysicalPcmEvidenceStore.sha256("WAVTAPE-USB-DEVICE-1\n$vendor\n$product\n$identity\n".toByteArray())
    }

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "usb-dac-volume-v1"))

    fun preload(context: Context) {
        if (loaded.get()) return
        synchronized(diskLock) {
            if (loaded.get()) return
            runCatching {
                file(context).openRead().bufferedReader().useLines { lines ->
                    lines.take(LIMIT).forEach { line ->
                        val key = line.substringBefore(' ')
                        val level = line.substringAfter(' ', "").toFloatOrNull()
                        if (digestPattern.matches(key) && level != null && level in 0f..1f) {
                            values.putIfAbsent(key, level)
                        }
                    }
                }
            }
            loaded.set(true)
        }
    }

    fun load(context: Context, identity: String, descriptors: String, control: Int, unit: Int): Session =
        Session(context.applicationContext,
            PhysicalPcmEvidenceStore.sha256("$identity\n$descriptors\n$control\n$unit\n".toByteArray()))

    internal class Session(private val context: Context, private val key: String) {
        private val startupCeiling = values[key]

        fun initialCeiling(): Float? = startupCeiling

        fun remember(level: Float) {
            if (level !in 0f..1f) return
            if (values.put(key, level) == level || !scheduled.compareAndSet(false, true)) return
            scope.launch {
                preload(context)
                synchronized(diskLock) {
                    scheduled.set(false)
                    if (values.size > LIMIT) {
                        values.keys.filter { it != key }.take(values.size - LIMIT).forEach(values::remove)
                    }
                    val storage = file(context)
                    val output = runCatching { storage.startWrite() }.getOrNull() ?: return@synchronized
                    try {
                        for ((id, volume) in values) output.write("$id $volume\n".toByteArray())
                        storage.finishWrite(output)
                    } catch (_: Exception) {
                        storage.failWrite(output)
                    }
                }
            }
        }
    }
}
