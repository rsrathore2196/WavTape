package com.example.playback.nativeaudio

import com.example.playback.DacLimitedPcm
import com.example.playback.BitPerfectPcm
import java.nio.ByteBuffer

/** Feeds a negotiated DAC format while keeping the renderer clock in input frames. */
internal class DacLimitedTransport(
    internal val output: NativePcmTransport,
    override val inputEncoding: Int,
    private val inputRate: Int,
    outputValidBits: Int
) : NativePcmTransport by output {
    override val dacLimited = true
    private val converter = DacLimitedPcm(inputEncoding, output.channelCount, inputRate, output.sampleRate,
        output.encoding, outputValidBits)
    private var pending = ByteBuffer.allocateDirect(0)
    private var tailGenerated = false

    override fun write(buffer: ByteBuffer): Int {
        val result = pushPending()
        if (result < 0 || pending.hasRemaining()) return result.coerceAtMost(0)
        val start = buffer.position()
        prepare(converter.destinationCapacityFor(buffer.remaining()))
        converter.process(buffer, pending)
        pending.flip()
        val accepted = buffer.position() - start
        // Accepted input is recoverable from the sink's PCM history if this write
        // fails on the following call.
        pushPending()
        return accepted
    }

    override fun drain(): Boolean {
        if (pushPending() < 0 || pending.hasRemaining()) return false
        if (!tailGenerated) {
            prepare(converter.destinationCapacityFor(0))
            tailGenerated = converter.drain(pending)
            pending.flip()
        }
        return pushPending() >= 0 && tailGenerated && !pending.hasRemaining()
    }

    private var writeFailed = false

    private fun pushPending(): Int {
        if (writeFailed) return -1
        if (!pending.hasRemaining()) return 0
        return output.write(pending).also { if (it < 0) writeFailed = true }
    }

    private fun prepare(bytes: Int) {
        if (pending.capacity() < bytes) pending = ByteBuffer.allocateDirect(bytes)
        pending.clear()
    }

    override fun healthy(): Boolean = !writeFailed && output.healthy()

    override fun playedFrames(): Long {
        val frames = output.playedFrames().coerceAtLeast(0)
        return frames / sampleRate * inputRate + frames % sampleRate * inputRate / sampleRate
    }

    /** USB freezes its ring and excludes every in-flight packet from the replayable suffix. */
    fun unsubmittedInputFrames(): Long {
        val queued = (output as? UsbPcmTransport)?.unsubmittedFrames() ?: return -1
        if (queued < 0) return -1
        val frameBytes = channelCount * BitPerfectPcm.bytesPerSample(encoding)
        return converter.unsubmittedInputFrames(queued + pending.remaining() / frameBytes)
    }

    override fun flush() {
        output.flush()
        converter.reset()
        pending.position(pending.limit())
        tailGenerated = false
        writeFailed = false
    }
}
