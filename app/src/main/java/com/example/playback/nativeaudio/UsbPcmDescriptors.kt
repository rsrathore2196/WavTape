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
    val validBits: Int,
    val fixedClock: Boolean = false,
    val discreteRates: List<Int> = emptyList(),
    val minimumRate: Int = 0,
    val maximumRate: Int = 0,
    val clockSelectors: List<UsbClockSelector> = emptyList()
)

internal data class UsbClockSelector(val entity: Int, val pin: Int)

internal enum class UsbWireFormat { PCM, DOP, NATIVE_DSD }

/** Parses only the active configuration. Unknown topology, implicit feedback and ambiguous routes fall back. */
internal object UsbPcmDescriptors {
    private const val CONFIGURATION = 2
    private const val INTERFACE = 4
    private const val ENDPOINT = 5
    private const val ASSOCIATION = 0x0b
    private const val CLASS_INTERFACE = 0x24
    private const val SS_COMPANION = 0x30
    private const val SSP_COMPANION = 0x31

    internal fun find(
        raw: ByteArray,
        configuration: Int,
        rate: Int,
        channels: Int,
        encodings: List<Int>,
        sourceValidBits: Int,
        allowFixedVolume: Boolean = false,
        wire: UsbWireFormat = UsbWireFormat.PCM,
        dsdProfile: UsbDsdProfiles.Profile? = null,
        readSelector: (controlInterface: Int, entity: Int) -> Int? = { _, _ -> null }
    ): List<UsbPcmProfile> {
        val maximumRate = if (wire == UsbWireFormat.PCM) 768_000 else 2_822_400
        if (rate !in 8000..maximumRate || sourceValidBits !in 1..32) return emptyList()
        return readProfiles(raw, configuration, channels, allowFixedVolume, wire, dsdProfile, readSelector)
            .filter { it.validBits >= sourceValidBits && it.encoding in encodings && permitsRate(it, rate) }
            .sortedWith(compareBy<UsbPcmProfile>({ encodings.indexOf(it.encoding) }, { it.volumeUnit == 0 },
                { it.validBits }, { it.alternate }))
            .take(16)
    }

    fun permitsRate(profile: UsbPcmProfile, rate: Int): Boolean =
        profile.protocol == 2 || rate in profile.discreteRates || rate in profile.minimumRate..profile.maximumRate

    fun readProfiles(
        raw: ByteArray,
        configuration: Int,
        channels: Int,
        allowFixedVolume: Boolean = false,
        wire: UsbWireFormat = UsbWireFormat.PCM,
        dsdProfile: UsbDsdProfiles.Profile? = null,
        readSelector: (controlInterface: Int, entity: Int) -> Int? = { _, _ -> null }
    ): List<UsbPcmProfile> {
        if (raw.size !in 9..65535 || configuration !in 1..255 || channels !in 1..(if (wire == UsbWireFormat.PCM) 8 else 2) ||
            (dsdProfile == null && wire != UsbWireFormat.PCM)) return emptyList()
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
            .mapNotNull { streamingProfile(it, interfaces, associations, channels, allowFixedVolume, wire, dsdProfile, readSelector) }
            .take(64)
            .toList()
    }

    private fun streamingProfile(
        streaming: UsbAudioInterface,
        interfaces: List<UsbAudioInterface>,
        associations: List<Descriptor>,
        channels: Int,
        allowFixedVolume: Boolean,
        wire: UsbWireFormat,
        dsdProfile: UsbDsdProfiles.Profile?,
        readSelector: (Int, Int) -> Int?
    ): UsbPcmProfile? {
        val classTwo = streaming.protocol == 0x20
        val native = dsdProfile?.isRaw(streaming.alternate, classTwo) == true
        if ((wire == UsbWireFormat.NATIVE_DSD) != native ||
            native && dsdProfile.rawOrder == null ||
            wire == UsbWireFormat.DOP && (!classTwo || dsdProfile == null || streaming.alternate != dsdProfile.dopAlternate ||
                interfaces.none { it.number == streaming.number && it.alternate == dsdProfile.nativeAlternate })) return null
        val descriptors = streaming.descriptors.filter { it.type == CLASS_INTERFACE }
        val general = descriptors.singleOrNull { it[2] == 1 } ?: return null
        val format = descriptors.singleOrNull { it[2] == 2 } ?: return null
        val width: Int
        val depth: Int
        val rates = if (classTwo) Uac1Rates() else uac1Rates(format) ?: return null
        if (classTwo) {
            val formatMask = general.le(6, 4)
            // The documented vendor-specific alternate may be reported as
            // Type-I PCM or Type-I RAW_DATA by different firmware. No other
            // device or alternate is ever accepted for raw DSD.
            if (general.size < 16 || general[5] != 1 || general[10] != channels ||
                !matchesChannels(general.le(11, 4), channels) || format.size < 6 || format[3] != 1) return null
            if (native) {
                if (formatMask !in setOf(1L, 0x80000000L, 0x80000001L) || format[4] != 4 || format[5] != 32) return null
            } else if (formatMask != 1L) return null
            width = format[4]
            depth = format[5]
        } else {
            if (general.size < 7 || general.le(5, 2) != 1L || format.size < 8 || format[3] != 1 ||
                format[4] != channels) return null
            width = format[5]
            depth = format[6]
        }
        if (wire == UsbWireFormat.DOP && (width !in 3..4 || depth < 24)) return null
        val encoding = when (width) {
            2 -> C.ENCODING_PCM_16BIT
            3 -> C.ENCODING_PCM_24BIT
            4 -> C.ENCODING_PCM_32BIT
            else -> return null
        }
        if (depth !in 1..width * 8 || general[3] <= 0) return null
        val control = controlPath(streaming, interfaces, associations, general[3], channels, classTwo, allowFixedVolume, readSelector) ?: return null

        val endpoints = streaming.descriptors.filter { it.type == ENDPOINT }
        if (endpoints.size !in 1..2 || endpoints.size != streaming.interfaceEndpointCount ||
            endpoints.any { it.size < 7 || it[2] and 0x70 != 0 || it[2] and 0x0f == 0 ||
                it[3] and 3 != 1 || it[6] !in 1..16 }) return null
        val companions = streaming.descriptors.filter { it.type == SS_COMPANION }
        val plusDescriptors = streaming.descriptors.count { it.type == SSP_COMPANION }
        val superspeed = companions.isNotEmpty()
        if (superspeed && (!classTwo || companions.size != endpoints.size) ||
            plusDescriptors != companions.count { it[3] and 0x80 != 0 }) return null
        fun capacity(endpoint: Descriptor): Int? {
            val raw = endpoint.le(4, 2).toInt()
            val payload = raw and 0x7ff
            val transactions = (raw shr 11) and 3
            if (raw and 0xe000 != 0 || payload !in 1..1024 || transactions > 2) return null
            if (!superspeed) return payload * (transactions + 1)
            val after = streaming.descriptors.indexOf(endpoint) + 1
            val companion = streaming.descriptors.getOrNull(after) ?: return null
            if (companion.type != SS_COMPANION || companion.size != 6 || transactions != 0) return null
            if (companion[3] and 0x80 != 0) {
                val plus = streaming.descriptors.getOrNull(after + 1) ?: return null
                if (plus.type != SSP_COMPANION || plus.size != 8 || plus.le(2, 2) != 0L) return null
                return superSpeedPlusIntervalBytes(companion[2], companion[3], plus.le(4, 4))
            }
            return superSpeedIntervalBytes(payload, companion[2], companion[3], companion.le(4, 2).toInt())
        }
        val output = endpoints.singleOrNull { it[2] and 0x80 == 0 && (it[3] shr 4) and 3 == 0 } ?: return null
        val maxPacketBytes = capacity(output) ?: return null

        val synchronization = (output[3] shr 2) and 3
        val namedFeedback = output[8].coerceAtLeast(0)
        val feedback = if (synchronization == 1) {
            val candidate = endpoints.singleOrNull {
                it[2] and 0x80 != 0 && ((it[3] shr 4) and 3 == 1 ||
                    !classTwo && namedFeedback != 0 && it[2] == namedFeedback && (it[3] shr 4) and 3 == 0)
            } ?: return null
            val feedbackBytes = capacity(candidate) ?: return null
            if (namedFeedback != 0 && candidate[2] != namedFeedback || feedbackBytes !in (if (superspeed) 4..4 else 3..4)) return null
            candidate
        } else {
            if (synchronization !in 2..3 || endpoints.size != 1 || namedFeedback != 0) return null
            null
        }
        val endpointGeneral = streaming.descriptors.singleOrNull { it.type == 0x25 && it[2] == 1 }
        val fixedClock = !classTwo && rates.discrete.size == 1 &&
            endpointGeneral != null && endpointGeneral.size >= 7 && endpointGeneral[3] and 1 == 0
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
            validBits = depth,
            fixedClock = fixedClock,
            discreteRates = rates.discrete,
            minimumRate = rates.minimum,
            maximumRate = rates.maximum,
            clockSelectors = control.selectors
        )
    }

    internal fun superSpeedIntervalBytes(packet: Int, burst: Int, attributes: Int, intervalBytes: Int): Int? {
        if (packet !in 1..1024 || burst !in 0..15 || attributes !in 0..2) return null
        return intervalBytes.takeIf { it in 1..packet * (burst + 1) * (attributes + 1) }
    }

    private data class Uac1Rates(val discrete: List<Int> = emptyList(), val minimum: Int = 0, val maximum: Int = 0)

    private fun uac1Rates(format: Descriptor): Uac1Rates? {
        val count = format[7]
        if (count < 0) return null
        if (count == 0) {
            if (format.size < 14) return null
            val min = format.le(8, 3).toInt()
            val max = format.le(11, 3).toInt()
            return if (min > 0 && min <= max) Uac1Rates(minimum = min, maximum = max) else null
        }
        if (format.size < 8 + count * 3) return null
        val frequencies = (0 until count).map { format.le(8 + it * 3, 3).toInt() }
        return frequencies.takeIf { it.all { rate -> rate > 0 } && it.distinct().size == count }?.let { Uac1Rates(it) }
    }

    internal fun superSpeedPlusIntervalBytes(burst: Int, attributes: Int, intervalBytes: Long): Int? =
        if (burst in 0..15 && attributes in 0x80..0x83 && intervalBytes in 1..0x00ff_ffff)
            minOf(intervalBytes, 49_152).toInt() else null

    private fun matchesChannels(mask: Long, channels: Int): Boolean = when (channels) {
        1 -> mask == 0L || mask == 4L
        2 -> mask == 0x003L
        3 -> mask == 0x007L
        4 -> mask == 0x033L
        5 -> mask == 0x037L
        6 -> mask == 0x03fL
        7 -> mask == 0x13fL
        8 -> mask == 0x63fL
        else -> false
    }

    private data class ClockPath(val source: Int, val selectors: List<UsbClockSelector>)
    private data class ControlPath(val interfaceNumber: Int, val volumeUnit: Int, val clockId: Int,
        val selectors: List<UsbClockSelector>)

    private fun controlPath(
        streaming: UsbAudioInterface,
        interfaces: List<UsbAudioInterface>,
        associations: List<Descriptor>,
        terminalId: Int,
        channels: Int,
        classTwo: Boolean,
        allowFixedVolume: Boolean,
        readSelector: (Int, Int) -> Int?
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

            // Follow only an unambiguous chain of transparent Feature Units.
            // Mixers, processing units and ambiguous branches require a driver
            // for the complete signal graph before they can be safely used.
            var upstream = terminalId
            val visited = mutableSetOf(terminalId)
            var master = 0
            var terminal: Descriptor? = null
            repeat(12) {
                if (terminal != null) return@repeat
                val downstream = entities.filter { entity ->
                    entity[2] == 6 && entity[4] == upstream || entity[2] == 3 && entity[7] == upstream
                }.singleOrNull() ?: return@mapNotNull null
                if (!visited.add(downstream[3])) return@mapNotNull null
                if (downstream[2] == 3) {
                    terminal = downstream
                } else {
                    if (!validFeature(downstream, channels, classTwo)) return@mapNotNull null
                    if (hasMasterVolume(downstream, classTwo)) master = downstream[3]
                    upstream = downstream[3]
                }
            }
            val target = terminal ?: return@mapNotNull null
            if ((master == 0 && !allowFixedVolume) || target.size < (if (classTwo) 12 else 9) ||
                target.le(4, 2) !in 0x0300L..0x06ffL) return@mapNotNull null
            val clock = if (classTwo) {
                val inputClock = resolveClock(input[7], entities) { readSelector(control.number, it) }
                    ?: return@mapNotNull null
                val outputClock = resolveClock(target[8], entities) { readSelector(control.number, it) }
                    ?: return@mapNotNull null
                val selections = (inputClock.selectors + outputClock.selectors).distinct().sortedBy { it.entity }
                if (inputClock.source != outputClock.source || selections.size > 2 ||
                    selections.distinctBy { it.entity }.size != selections.size) return@mapNotNull null
                ClockPath(inputClock.source, selections)
            } else ClockPath(0, emptyList())
            ControlPath(control.number, master, clock.source, clock.selectors)
        }.singleOrNull()
    }

    private fun validFeature(feature: Descriptor, channels: Int, classTwo: Boolean): Boolean =
        if (classTwo) feature.size >= 6 + (channels + 1) * 4 else
            feature[5] > 0 && feature.size >= 7 + feature[5] * (channels + 1)

    private fun hasMasterVolume(feature: Descriptor, classTwo: Boolean): Boolean =
        if (classTwo) feature.le(5, 4) and 15L == 15L else feature[6] and 3 == 3

    private fun resolveClock(first: Int, entities: List<Descriptor>, readSelector: (Int) -> Int?): ClockPath? {
        if (first <= 0) return null
        var id = first
        val seen = mutableSetOf<Int>()
        val selections = mutableListOf<UsbClockSelector>()
        repeat(8) {
            if (!seen.add(id)) return null
            val clock = entities.singleOrNull { it[3] == id } ?: return null
            when (clock[2]) {
                0x0a -> {
                    if (clock.size < 8 || clock[5] and 3 !in listOf(1, 3)) return null
                    return ClockPath(id, selections)
                }
                0x0b -> {
                    val count = clock[4]
                    if (count !in 1..8 || clock.size < 7 + count) return null
                    val pin = if (count == 1) 1 else {
                        if (clock[5 + count] and 3 !in listOf(1, 3) || selections.size >= 2) return null
                        readSelector(id)?.takeIf { it in 1..count } ?: return null
                    }
                    if (count > 1) selections += UsbClockSelector(id, pin)
                    id = clock[4 + pin]
                    if (id <= 0) return null
                }
                else -> return null
            }
        }
        return null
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
