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
class PcmRing {
public:
    explicit PcmRing(size_t bytes) : bytes_(bytes) {
        if (!bytes) throw std::invalid_argument("Empty USB audio queue");
    }

    size_t size() const { return used_; }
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
