package com.example.playback.nativeaudio

import androidx.annotation.Keep
import com.example.playback.dsd.DsdFormat
import com.example.playback.dsd.DsdWire

/** View of the same profile registry that validates USB opens in the native driver. */
@Keep
internal object UsbDsdProfiles {
    internal data class Profile(
        val nativeAlternate: Int,
        val nativeMode: Int,
        val nativeRateLevel: Int,
        val dopAlternate: Int,
        val dopRateLevel: Int
    ) {
        fun isRaw(alternate: Int, protocol: Boolean): Boolean = protocol && nativeAlternate == alternate

        fun carrierRate(wire: UsbWireFormat, bitRate: Int): Int? {
            if (!DsdFormat.supportsRate(bitRate)) return null
            val wireLevel = Integer.numberOfTrailingZeros(bitRate / 2_822_400)
            return when {
                wire == UsbWireFormat.DOP && dopAlternate > 0 && wireLevel <= dopRateLevel -> bitRate / 16
                wire == UsbWireFormat.NATIVE_DSD && nativeMode in 8..9 && wireLevel <= nativeRateLevel -> bitRate / 32
                else -> null
            }
        }

        val rawOrder: DsdWire? get() = when (nativeMode) {
            8 -> DsdWire.RAW_U32_BE
            9 -> DsdWire.RAW_U32_LE
            else -> null
        }

        companion object {
            fun unpack(value: Int) = Profile(value and 15, (value ushr 4) and 15, (value ushr 8) and 15,
                (value ushr 12) and 15, (value ushr 16) and 15)
        }
    }

    private val none = Profile.unpack(0)
    private val available by lazy { runCatching { System.loadLibrary("wavtape_audio") }.isSuccess }
    fun find(vendor: Int, product: Int, revision: Int = -1): Profile =
        if (available) Profile.unpack(nativeProfile(vendor, product, revision)) else none

    /** Parse bcdDevice from the same descriptor bytes checked again by libusb at open. */
    fun find(raw: ByteArray, vendor: Int, product: Int): Profile {
        val matchesDevice = raw.size >= 18 && raw[0] == 18.toByte() && raw[1] == 1.toByte() &&
            u16(raw, 8) == vendor && u16(raw, 10) == product
        return if (matchesDevice) find(vendor, product, u16(raw, 12)) else none
    }

    private fun u16(bytes: ByteArray, index: Int) =
        (bytes[index].toInt() and 255) or ((bytes[index + 1].toInt() and 255) shl 8)

    private external fun nativeProfile(vendor: Int, product: Int, revision: Int): Int
}
