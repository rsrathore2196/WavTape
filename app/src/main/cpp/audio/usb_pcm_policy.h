#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <optional>
#include <stdexcept>
#include <vector>

namespace wavtape::usb {

class PacketCadence {
public:
    PacketCadence(int rate, int periodMicros)
        : periodMicros_(periodMicros),
          nominal_(static_cast<uint64_t>(rate) * periodMicros * 65536),
          step_(nominal_) {}

    int nextFrames() {
        phase_ += step_;
        const auto frames = phase_ / kFrameUnit;
        phase_ %= kFrameUnit;
        return static_cast<int>(frames);
    }

    bool acceptFeedback(const uint8_t* bytes, size_t size, bool highSpeed) {
        if (!bytes || size != (highSpeed ? 4u : 3u)) return false;
        uint64_t value = 0;
        for (size_t i = 0; i < size; ++i) value |= static_cast<uint64_t>(bytes[i]) << (8 * i);
        if (!highSpeed) value <<= 2;  // Full-speed 10.14 to the 16.16 scale.
        const auto step = value * (periodMicros_ / (highSpeed ? 125 : 1000)) * 1000000;
        // This narrow window permits clock drift without accepting a wrong
        // clock, byte order or feedback unit from a nonconforming endpoint.
        if (step < nominal_ - nominal_ / 50 || step > nominal_ + nominal_ / 50) return false;
        step_ = step;
        return true;
    }

private:
    static constexpr uint64_t kFrameUnit = 65536ULL * 1000000;
    int periodMicros_;
    uint64_t nominal_;
    uint64_t step_;
    uint64_t phase_ = 0;
};

inline std::optional<int> safeCeiling(int minimum, int maximum, int step, int prior) {
    if (step <= 0 || minimum < -32768 || maximum > 32767 || minimum > maximum ||
        prior < minimum || prior > maximum || (prior - minimum) % step != 0) return {};
    const auto ceiling = std::min(prior, -40 * 256);  // UAC volume steps are 1/256 dB.
    if (ceiling < minimum) return {};
    return minimum + ((ceiling - minimum) / step) * step;
}

inline std::optional<int> boundedVolume(float gain, int minimum, int ceiling, int step) {
    if (!std::isfinite(gain) || gain < 0 || gain > 1 || step <= 0 || ceiling < minimum) return {};
    const int quantized = static_cast<int>((ceiling - minimum) * static_cast<double>(gain)) / step;
    return minimum + quantized * step;
}

/** Honor the DAC's lattice while raising no more than 3 dB or one coarse hardware step. */
inline int nextVolumeStep(int current, int target, int step) {
    if (current >= target) return target;
    return std::min(target, current + std::max(1, 3 * 256 / step) * step);
}

inline bool uac1FixedRate(const uint8_t* formatExtra, int formatLength, const uint8_t* endpointExtra,
                         int endpointLength, uint32_t rate) {
    bool found = false;
    while (formatLength > 0) {
        if (!formatExtra || formatLength < 3 || formatExtra[0] < 3 || formatExtra[0] > formatLength) return false;
        const int size = formatExtra[0];
        if (formatExtra[1] == 0x24 && formatExtra[2] == 2) {
            if (found || size != 11 || formatExtra[3] != 1 || formatExtra[7] != 1) return false;
            const uint32_t fixed = formatExtra[8] | (formatExtra[9] << 8) | (formatExtra[10] << 16);
            if (fixed != rate) return false;
            found = true;
        }
        formatExtra += size;
        formatLength -= size;
    }
    bool endpointFound = false;
    while (endpointLength > 0) {
        if (!endpointExtra || endpointLength < 3 || endpointExtra[0] < 3 || endpointExtra[0] > endpointLength)
            return false;
        const int size = endpointExtra[0];
        if (endpointExtra[1] == 0x25 && endpointExtra[2] == 1) {
            if (endpointFound || size < 7 || (endpointExtra[3] & 1) != 0) return false;
            endpointFound = true;
        }
        endpointExtra += size;
        endpointLength -= size;
    }
    return found && endpointFound;
}

class DopFraming {
public:
    static constexpr uint8_t kSilence = 0x69;

    DopFraming(int slot, int channels) : slot_(slot), channels_(channels) {}

    void reset() {
        inputMarker_ = 0;
        wireMarker_ = 0x05;
    }

    // Commit input marker phase only if the entire accepted fragment is valid.
    bool validateInput(const uint8_t* data, size_t frames) {
        uint8_t expected = inputMarker_;
        for (size_t frame = 0; frame < frames; ++frame) {
            if (expected == 0) {
                expected = data[slot_ - 1];
                if (expected != 0x05 && expected != 0xfa) return false;
            }
            for (int channel = 0; channel < channels_; ++channel) {
                if ((slot_ == 4 && data[0] != 0) || data[slot_ - 1] != expected) return false;
                data += slot_;
            }
            expected = invert(expected);
        }
        inputMarker_ = expected;
        return true;
    }

    // Regenerate carrier framing after any inserted DSD silence. The two
    // payload bytes of each input slot are never touched.
    void encodeWire(uint8_t* data, size_t musicFrames, size_t packetFrames) {
        for (size_t frame = 0; frame < packetFrames; ++frame) {
            for (int channel = 0; channel < channels_; ++channel) {
                if (slot_ == 4) data[0] = 0;
                if (frame >= musicFrames) data[slot_ - 3] = data[slot_ - 2] = kSilence;
                data[slot_ - 1] = wireMarker_;
                data += slot_;
            }
            wireMarker_ = invert(wireMarker_);
        }
    }

private:
    static uint8_t invert(uint8_t marker) { return static_cast<uint8_t>(~marker); }
    int slot_;
    int channels_;
    uint8_t inputMarker_ = 0;
    uint8_t wireMarker_ = 0x05;
};

struct PacketCompletion {
    bool exact;
    unsigned confirmedFrames;
};

inline PacketCompletion validateCompletion(bool completed, unsigned expected, unsigned actual,
                                           unsigned musicBytes, unsigned frameBytes) {
    if (!completed || !frameBytes || actual > expected || musicBytes > expected ||
        expected % frameBytes || musicBytes % frameBytes) return {false, 0};
    return {actual == expected, std::min(actual, musicBytes) / frameBytes};
}

// Single worker/producer, serialized by the owning session mutex. No
// allocations on either the producer or transfer-completion path.
// USB 3 Standard Endpoint Companion, excluding the SSP isochronous extension.
inline constexpr int superSpeedIntervalBytes(int packet, int burst, int attributes, int intervalBytes) {
    return packet >= 1 && packet <= 1024 && burst >= 0 && burst <= 15 && attributes >= 0 && attributes <= 2 &&
        intervalBytes >= 1 && intervalBytes <= packet * (burst + 1) * (attributes + 1) ? intervalBytes : 0;
}

inline constexpr int superSpeedPlusIntervalBytes(int burst, int attributes, uint32_t intervalBytes) {
    return burst >= 0 && burst <= 15 && attributes >= 0x80 && attributes <= 0x83 &&
        intervalBytes > 0 && intervalBytes <= 0x00ffffffu ? static_cast<int>(std::min(intervalBytes, 49152u)) : 0;
}

// bNrChannels and the channel mask must describe Media3's Android order.
inline bool verifyMultichannelPcm(const uint8_t* bytes, int length, bool uac2, int channels, int frameBytes) {
    if (channels < 3 || channels > 8 || frameBytes % channels) return false;
    constexpr unsigned masks[] = {0, 0, 0, 0x007, 0x033, 0x037, 0x03f, 0x13f, 0x63f};
    const int width = frameBytes / channels;
    bool general = false, format = false;
    for (int offset = 0; offset < length;) {
        if (!bytes || length - offset < 3) return false;
        const uint8_t* p = bytes + offset;
        const int size = p[0];
        if (size < 3 || size > length - offset) return false;
        if (p[1] == 0x24 && p[2] == 1) {
            if (general) return false;
            if (uac2) {
                if (size < 16 || p[5] != 1 || p[6] != 1 || p[7] || p[8] || p[9] ||
                    p[10] != channels || (static_cast<unsigned>(p[11]) | (static_cast<unsigned>(p[12]) << 8)) != masks[channels] ||
                    p[13] || p[14]) return false;
            } else if (size < 7 || p[5] != 1 || p[6]) return false;
            general = true;
        } else if (p[1] == 0x24 && p[2] == 2) {
            if (format || size < (uac2 ? 6 : 8) || p[3] != 1 ||
                (uac2 ? p[4] != width : p[4] != channels || p[5] != width)) return false;
            format = true;
        }
        offset += size;
    }
    return general && format;
}

class PcmRing {
public:
    explicit PcmRing(size_t bytes) : bytes_(bytes) {
        if (!bytes) throw std::invalid_argument("Empty USB audio queue");
    }

    size_t size() const { return used_; }
    size_t available() const { return bytes_.size() - used_; }
    void clear() { head_ = used_ = 0; }

    size_t write(const uint8_t* data, size_t length) {
        const auto accepted = std::min(length, bytes_.size() - used_);
        if (!accepted) return 0;
        const auto tail = (head_ + used_) % bytes_.size();
        const auto first = std::min(accepted, bytes_.size() - tail);
        std::memcpy(bytes_.data() + tail, data, first);
        if (accepted > first) std::memcpy(bytes_.data(), data + first, accepted - first);
        used_ += accepted;
        return accepted;
    }

    size_t read(uint8_t* data, size_t length) {
        const auto read = std::min(length, used_);
        if (!read) return 0;
        const auto first = std::min(read, bytes_.size() - head_);
        std::memcpy(data, bytes_.data() + head_, first);
        if (read > first) std::memcpy(data + first, bytes_.data(), read - first);
        head_ = (head_ + read) % bytes_.size();
        used_ -= read;
        return read;
    }

private:
    std::vector<uint8_t> bytes_;
    size_t head_ = 0;
    size_t used_ = 0;
};

}  // namespace wavtape::usb
