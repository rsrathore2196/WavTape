package com.example.playback.dsd

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Carries source position and filter history through Media3's DSD bypass.
 * Only the canonical payload is eligible for USB transmission. */
internal object DsdPacket {
    val descriptor = "wavtape-dsd-packet-1".toByteArray(Charsets.US_ASCII)
    const val headerBytes = 16
    private const val intermediateRate = 352_800
    private const val historyCycles = 128

    fun historyFrames(rate: Int): Int = rate / intermediateRate * historyCycles / 16

    fun historyBytes(rate: Int, channels: Int): Int = historyFrames(rate) * channels * 2

    data class Data(val frame: Long, val validBitsPerChannel: Int, val history: ByteBuffer, val payload: ByteBuffer)

    fun historyBefore(packet: Data, frame: Long, rate: Int, channels: Int): ByteBuffer? {
        val frameBytes = channels * 2
        val distance = frame - packet.frame
        if (distance !in 0..(packet.payload.limit() / frameBytes).toLong()) return null
        val past = packet.history.duplicate()
        val prefix = packet.payload.duplicate().apply { position(0); limit(distance.toInt() * frameBytes) }
        val bytes = minOf(past.remaining() + prefix.remaining(), historyBytes(rate, channels))
        val fromPrefix = minOf(prefix.remaining(), bytes)
        past.position(past.limit() - (bytes - fromPrefix))
        prefix.position(prefix.limit() - fromPrefix)
        return ByteBuffer.allocateDirect(bytes).apply { put(past); put(prefix); flip() }
    }

    fun read(source: ByteBuffer, rate: Int, channels: Int): Data {
        val bytesPerFrame = 2 * channels
        val packet = source.duplicate().order(ByteOrder.BIG_ENDIAN)
        require(packet.remaining() >= headerBytes)
        val firstFrame = packet.long
        val historyLength = packet.int
        val validBits = packet.int
        require(firstFrame in 0..rate.toLong() * 86_400 / 16 &&
            historyLength in 0..historyBytes(rate, channels) &&
            historyLength % bytesPerFrame == 0 && historyLength / bytesPerFrame <= firstFrame &&
            historyLength <= packet.remaining() && validBits > 0)
        val history = packet.slice()
        history.limit(historyLength)
        packet.position(packet.position() + historyLength)
        val payload = packet.slice()
        require(payload.remaining() % bytesPerFrame == 0 &&
            (payload.remaining() / bytesPerFrame).toLong() == (validBits.toLong() + 15) / 16)
        return Data(firstFrame, validBits, history, payload)
    }
}
