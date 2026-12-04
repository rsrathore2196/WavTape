package com.example.echo

import androidx.annotation.Keep

/** Rust runs bounded, synchronous operations. Call only from an Echo worker or CPU dispatcher. */
@Keep
internal object EchoNative {
    val available: Boolean by lazy {
        try {
            System.loadLibrary("wavtape_echo")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic external fun landmarks(pcm: ShortArray): LongArray?
    @JvmStatic external fun melody(pcm: ShortArray): FloatArray?
    @JvmStatic external fun melodyKeys(input: FloatArray, forQuery: Boolean): LongArray?
    @JvmStatic external fun melodyError(input: FloatArray, reference: FloatArray): Float
    @JvmStatic external fun lyricEvidence(phrase: String, lyrics: String): Int
    @JvmStatic external fun databaseVersion(path: String): String?
    @JvmStatic external fun matchDatabase(path: String, input: FloatArray): String?
}
