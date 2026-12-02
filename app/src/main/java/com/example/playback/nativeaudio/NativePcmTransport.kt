package com.example.playback.nativeaudio

import java.nio.ByteBuffer

enum class NativePcmKind { USB, AAUDIO, ANDROID_MIXER }

/** Owned by one audio renderer. Write advances the buffer by exactly the accepted bytes. */
internal interface NativePcmTransport : AutoCloseable {
    val encoding: Int
    val inputEncoding: Int get() = encoding
    val dacLimited: Boolean get() = false
    val sampleRate: Int
    val channelCount: Int
    val deviceName: String
    val kind: NativePcmKind
    fun play(): Boolean
    fun pause()
    fun flush()
    fun drain(): Boolean = true
    fun healthy(): Boolean
    fun write(buffer: ByteBuffer): Int
    fun playedFrames(): Long
    override fun close()
}
