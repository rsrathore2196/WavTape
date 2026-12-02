package com.example.playback.nativeaudio

import androidx.media3.common.C

internal data class UsbPcmProfile(
    val streamInterface: Int,
    val alternate: Int,
    val endpoint: Int,
    val feedbackEndpoint: Int,
    val protocol: Int,
    val clockId: Int,
    val controlInterface: Int,
    val bytesPerFrame: Int,
    val maxPacketBytes: Int,
    val interval: Int,
    val feedbackInterval: Int,
    val volumeUnit: Int,
    val encoding: Int,
    val validBits: Int
)

/** Parses only the active configuration. Unknown topology, implicit feedback and ambiguous routes fall back. */
internal object UsbPcmDescriptors {
    private const val CONFIGURATION = 2
    private const val INTERFACE = 4
    private const val ENDPOINT = 5
    private const val ASSOCIATION = 0x0b
    private const val CLASS_INTERFACE = 0x24

    internal fun find(
        raw: ByteArray,
        configuration: Int,
        rate: Int,
        channels: Int,
        encodings: List<Int>,
        sourceValidBits: Int
    ): List<UsbPcmProfile> {
        if (raw.size !in 9..65535 || configuration !in 1..255 || rate !in 8000..768000 ||
            channels !in 1..2 || sourceValidBits !in 1..32) return emptyList()
        val descriptors = configurationDescriptors(raw, configuration) ?: return emptyList()
        val interfaces = mutableListOf<UsbAudioInterface>()
        var current: UsbAudioInterface? = null
        for (descriptor in descriptors) {
            if (descriptor.type == INTERFACE) {
                if (descriptor.size < 9) return emptyList()
                current = UsbAudioInterface(descriptor)
                interfaces.add(current)
            } else current?.descriptors?.add(descriptor)
        }
        if (interfaces.distinctBy { it.number to it.alternate }.size != interfaces.size) return emptyList()

        val associations = descriptors.filter { it.type == ASSOCIATION }
        if (associations.any { it.size < 8 || it[3] <= 0 || it[2] + it[3] > 256 }) return emptyList()
        return interfaces.asSequence()
            .filter { it.isAudio && it.subclass == 2 && it.alternate > 0 && it.protocol in listOf(0, 0x20) }
            .mapNotNull { streamingProfile(it, interfaces, associations, rate, channels) }
            .filter { it.validBits >= sourceValidBits && it.encoding in encodings }
            .sortedWith(compareBy({ encodings.indexOf(it.encoding) }, { it.validBits }, { it.alternate }))
            .take(16)
            .toList()
    }

    private fun streamingProfile(
        streaming: UsbAudioInterface,
        interfaces: List<UsbAudioInterface>,
        associations: List<Descriptor>,
        rate: Int,
        channels: Int
    ): UsbPcmProfile? {
        val classTwo = streaming.protocol == 0x20
        val descriptors = streaming.descriptors.filter { it.type == CLASS_INTERFACE }
        val general = descriptors.singleOrNull { it[2] == 1 } ?: return null
        val format = descriptors.singleOrNull { it[2] == 2 } ?: return null
        val width: Int
        val depth: Int
        if (classTwo) {
            if (general.size < 16 || general[5] != 1 || general.le(6, 4) != 1L || general[10] != channels ||
                !matchesChannels(general.le(11, 4), channels) || format.size < 6 || format[3] != 1) return null
            width = format[4]
            depth = format[5]
        } else {
            if (general.size < 7 || general.le(5, 2) != 1L || format.size < 8 || format[3] != 1 ||
                format[4] != channels || !supportsUac1Rate(format, rate)) return null
            width = format[5]
            depth = format[6]
        }
        val encoding = when (width) {
            2 -> C.ENCODING_PCM_16BIT
            3 -> C.ENCODING_PCM_24BIT
            4 -> C.ENCODING_PCM_32BIT
            else -> return null
        }
        if (depth !in 1..width * 8 || general[3] <= 0) return null
        val control = controlPath(streaming, interfaces, associations, general[3], channels, classTwo) ?: return null

        val endpoints = streaming.descriptors.filter { it.type == ENDPOINT }
        if (endpoints.size !in 1..2 || endpoints.size != streaming.interfaceEndpointCount ||
            endpoints.any { it.size < 7 || it[2] and 0x70 != 0 || it[2] and 0x0f == 0 ||
                it[3] and 3 != 1 || it[6] !in 1..16 }) return null
        if (streaming.descriptors.any { it.type == 0x30 }) return null // USB 3 companion packet configuration.
        val output = endpoints.singleOrNull { it[2] and 0x80 == 0 && (it[3] shr 4) and 3 == 0 } ?: return null
        val capacity = output.le(4, 2).toInt()
        val payload = capacity and 0x7ff
        val extraTransactions = (capacity shr 11) and 3
        if (capacity and 0xe000 != 0 || payload !in 1..1024 || extraTransactions > 2) return null
        val maxPacketBytes = payload * (extraTransactions + 1)

        val synchronization = (output[3] shr 2) and 3
        val namedFeedback = output[8].coerceAtLeast(0)
        val feedback = if (synchronization == 1) {
            val candidate = endpoints.singleOrNull {
                it[2] and 0x80 != 0 && ((it[3] shr 4) and 3 == 1 ||
                    !classTwo && namedFeedback != 0 && it[2] == namedFeedback && (it[3] shr 4) and 3 == 0)
            } ?: return null
            if (namedFeedback != 0 && candidate[2] != namedFeedback || candidate.le(4, 2) !in 3L..4L) return null
            candidate
        } else {
            if (synchronization !in 2..3 || endpoints.size != 1 || namedFeedback != 0) return null
            null
        }
        return UsbPcmProfile(
            streamInterface = streaming.number,
            alternate = streaming.alternate,
            endpoint = output[2],
            feedbackEndpoint = feedback?.get(2) ?: 0,
            protocol = if (classTwo) 2 else 1,
            clockId = control.clockId,
            controlInterface = control.interfaceNumber,
            bytesPerFrame = width * channels,
            maxPacketBytes = maxPacketBytes,
            interval = output[6],
            feedbackInterval = feedback?.get(6) ?: 0,
            volumeUnit = control.volumeUnit,
            encoding = encoding,
            validBits = depth
        )
    }

    private fun supportsUac1Rate(format: Descriptor, rate: Int): Boolean {
        val count = format[7]
        if (count == 0) return format.size >= 14 && rate.toLong() in format.le(8, 3)..format.le(11, 3)
        if (count < 0 || format.size < 8 + count * 3) return false
        return (0 until count).any { format.le(8 + it * 3, 3) == rate.toLong() }
    }

    private fun matchesChannels(mask: Long, channels: Int): Boolean =
        if (channels == 1) mask == 0L || mask == 4L else mask == 3L

    private data class ControlPath(val interfaceNumber: Int, val volumeUnit: Int, val clockId: Int)

    private fun controlPath(
        streaming: UsbAudioInterface,
        interfaces: List<UsbAudioInterface>,
        associations: List<Descriptor>,
        terminalId: Int,
        channels: Int,
        classTwo: Boolean
    ): ControlPath? {
        val available = interfaces.filter {
            it.isAudio && it.subclass == 1 && it.alternate == 0 && it.protocol == streaming.protocol
        }
        val controls = available.filter {
            if (!classTwo) true else {
                val matching = associations.filter { descriptor ->
                    streaming.number >= descriptor[2] && streaming.number < descriptor[2] + descriptor[3]
                }
                if (matching.isEmpty()) available.size == 1
                else matching.size == 1 && matching[0][4] == 1 && matching[0][2] == it.number
            }
        }
        return controls.mapNotNull { control ->
            val descriptors = control.descriptors.filter { it.type == CLASS_INTERFACE }
            val header = descriptors.singleOrNull { it[2] == 1 } ?: return@mapNotNull null
            if (classTwo) {
                if (header.size < 9 || header.le(3, 2) != 0x0200L) return@mapNotNull null
            } else {
                if (header.size < 8 || header.le(3, 2) != 0x0100L ||
                    header.size < 8 + header[7] ||
                    (0 until header[7]).none { header[8 + it] == streaming.number }) return@mapNotNull null
            }
            val entities = descriptors.filter { it[2] != 1 }
            if (entities.any { it.size < 4 || it[3] <= 0 } || entities.distinctBy { it[3] }.size != entities.size)
                return@mapNotNull null
            val input = entities.singleOrNull { it[2] == 2 && it[3] == terminalId } ?: return@mapNotNull null
            if (input.size < (if (classTwo) 17 else 12) || input.le(4, 2) != 0x0101L) return@mapNotNull null
            val inputChannels = if (classTwo) input[8] else input[7]
            val inputMask = if (classTwo) input.le(9, 4) else input.le(8, 2)
            if (inputChannels != channels || !matchesChannels(inputMask, channels)) return@mapNotNull null

            // One feature unit directly on the stream, with an unambiguous
            // downstream physical terminal. A mixer/selector requires a graph negotiation.
            val feature = entities.singleOrNull { it[2] == 6 && it[4] == terminalId } ?: return@mapNotNull null
            if (classTwo) {
                if (feature.size < 6 + (channels + 1) * 4 || feature.le(5, 4) and 15L != 15L)
                    return@mapNotNull null
            } else {
                val controlSize = feature[5]
                if (controlSize <= 0 || feature.size < 7 + controlSize * (channels + 1) ||
                    feature[6] and 3 != 3) return@mapNotNull null
            }
            val terminal = entities.singleOrNull { it[2] == 3 && it[7] == feature[3] }
                ?: return@mapNotNull null
            if (terminal.size < (if (classTwo) 12 else 9) ||
                terminal.le(4, 2) !in 0x0300L..0x06ffL) return@mapNotNull null

            val clockId = if (classTwo) {
                val id = input[7]
                if (id <= 0 || terminal[8] != id) return@mapNotNull null
                val clock = entities.singleOrNull { it[2] == 0x0a && it[3] == id }
                    ?: return@mapNotNull null
                if (clock.size < 8 || clock[5] and 3 !in listOf(1, 3)) return@mapNotNull null
                id
            } else 0
            ControlPath(control.number, feature[3], clockId)
        }.singleOrNull()
    }

    private fun configurationDescriptors(raw: ByteArray, configuration: Int): List<Descriptor>? {
        var offset = 0
        var selected: List<Descriptor>? = null
        while (offset < raw.size) {
            val header = descriptor(raw, offset, raw.size) ?: return null
            if (header.type != CONFIGURATION) {
                offset += header.size
                continue
            }
            if (header.size < 9) return null
            val configLength = header.le(2, 2).toInt()
            if (configLength < header.size || configLength > raw.size - offset) return null
            val end = offset + configLength
            if (header[5] == configuration) {
                if (selected != null) return null
                val items = ArrayList<Descriptor>()
                var cursor = offset + header.size
                while (cursor < end) {
                    if (items.size >= 4096) return null
                    val item = descriptor(raw, cursor, end) ?: return null
                    if (item.type == CONFIGURATION) return null
                    items.add(item)
                    cursor += item.size
                }
                selected = items
            }
            offset = end
        }
        return selected
    }

    private fun descriptor(raw: ByteArray, offset: Int, end: Int): Descriptor? {
        if (end - offset < 2) return null
        val length = raw[offset].toInt() and 255
        if (length !in 2..(end - offset)) return null
        return Descriptor(raw, offset, length)
    }

    private class Descriptor(private val bytes: ByteArray, private val offset: Int, val size: Int) {
        val type get() = this[1]

        operator fun get(index: Int): Int = if (index in 0 until size) bytes[offset + index].toInt() and 255 else -1

        fun le(index: Int, width: Int): Long {
            if (index < 0 || index + width > size) return -1
            var result = 0L
            for (i in 0 until width) result = result or (this[index + i].toLong() shl (8 * i))
            return result
        }
    }

    private class UsbAudioInterface(descriptor: Descriptor) {
        val number = descriptor[2]
        val alternate = descriptor[3]
        val interfaceEndpointCount = descriptor[4]
        val isAudio = descriptor[5] == 1
        val subclass = descriptor[6]
        val protocol = descriptor[7]
        val descriptors = ArrayList<Descriptor>()
    }
}
