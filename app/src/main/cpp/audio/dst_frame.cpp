/*
 * Direct Stream Transfer (DST) decoder
 * Copyright (c) 2014 Peter Ross <pross@xvid.org>
 *
 * Adapted from FFmpeg 8.0 libavcodec/dstdec.c for WavTape. This derivative
 * removes the DSD-to-PCM stage, uses bounded bit reads, and emits original,
 * interleaved DSD bytes. The FFmpeg decoder supports the common single
 * segmentation per channel coding mode.
 *
 * This file is free software; you can redistribute it and/or modify it under
 * the terms of the GNU Lesser General Public License as published by the Free
 * Software Foundation; either version 2.1, or (at your option) any later version.
 * It is distributed WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser
 * General Public License for more details.
 */

#include "dst_frame.h"
#include <algorithm>
#include <array>
#include <cstring>

namespace wavtape::dst {
namespace {
constexpr unsigned kChannels = 2;
constexpr unsigned kFrameSamples = 44100 / 75;
constexpr unsigned kMaxSamples = kFrameSamples * 256;
constexpr unsigned kMaxBytes = kMaxSamples / 8 * kChannels;
constexpr int kFilterPrediction[3][3]{{-8}, {-16, 8}, {-9, -5, 6}};
constexpr int kProbabilityPrediction[3][3]{{-8}, {-16, 8}, {-24, 24, -8}};

class Bits {
public:
    Bits(const uint8_t* bytes, size_t size) : bytes_(bytes), limit_(size * 8) {}
    unsigned read(unsigned width, unsigned padding = 0) {
        if (width > 16 || position_ + width > limit_ + padding) {
            valid_ = false;
            return 0;
        }
        unsigned value = 0;
        for (unsigned i = 0; i < width; ++i, ++position_) {
            const unsigned bit = position_ < limit_ ? (bytes_[position_ / 8] >> (7 - position_ % 8)) & 1u : 0;
            value = 2 * value + bit;
        }
        return value;
    }
    bool valid() const { return valid_; }
private:
    const uint8_t* bytes_;
    const size_t limit_;
    size_t position_ = 0;
    bool valid_ = true;
};

struct Table {
    unsigned elements = 1;
    std::array<unsigned, kChannels> length{};
    std::array<std::array<int, 128>, kChannels> coefficients{};
};

using Mapping = std::array<unsigned, kChannels>;
bool readMap(Bits& bits, Table& table, Mapping& mapping, unsigned channels) {
    if (bits.read(1) == 0) {
        for (unsigned channel = 1; channel < channels; ++channel) {
            const unsigned index = bits.read(table.elements == 1 ? 1 : 2);
            if (index > table.elements || index >= kChannels) return false;
            mapping[channel] = index;
            if (index == table.elements) ++table.elements;
        }
    }
    return bits.valid();
}

bool readTable(Bits& bits, Table& table, bool filters) {
    const int coefficientBits = filters ? 9 : 7;
    const int minimum = filters ? -256 : 1;
    const int maximum = filters ? 255 : 128;
    const int (*predictions)[3] = filters ? kFilterPrediction : kProbabilityPrediction;
    for (unsigned element = 0; element < table.elements; ++element) {
        const unsigned length = bits.read(filters ? 7 : 6) + 1;
        table.length[element] = length;
        const bool predicted = bits.read(1) != 0;
        const unsigned method = predicted ? bits.read(2) : 0;
        if (method > 2 || (predicted && length <= method)) return false;
        auto& values = table.coefficients[element];
        const unsigned rawLength = predicted ? method + 1 : length;
        for (unsigned i = 0; i < rawLength; ++i) {
            const int value = static_cast<int>(bits.read(coefficientBits));
            values[i] = filters ? (value >= 256 ? value - 512 : value) : value + 1;
        }
        if (!predicted) continue;
        const unsigned riceBits = bits.read(3);
        for (unsigned i = rawLength; i < length; ++i) {
            int prediction = 0;
            for (unsigned j = 0; j <= method; ++j) prediction += predictions[method][j] * values[i - j - 1];
            int unary = 0;
            while (bits.read(1) == 0) {
                if (!bits.valid() || ++unary > 2048) return false;
            }
            int value = (unary << riceBits) + static_cast<int>(bits.read(riceBits));
            if (value && bits.read(1)) value = -value;
            value -= prediction >= 0 ? (prediction + 4) / 8 : -((-prediction + 3) / 8);
            if (value < minimum || value > maximum) return false;
            values[i] = value;
        }
    }
    return bits.valid();
}

class Arithmetic {
public:
    explicit Arithmetic(Bits& bits) : bits_(bits), code_(bits.read(12)) {}

    unsigned bit(unsigned probability) {
        const unsigned count = ((width_ >> 8) | ((width_ >> 7) & 1)) * probability;
        const unsigned boundary = width_ - count;
        const bool low = code_ < boundary;
        width_ = low ? boundary : count;
        if (!low) code_ -= boundary;
        unsigned shift = 0;
        while (width_ < 2048) {
            width_ *= 2;
            ++shift;
        }
        code_ = (code_ << shift) | bits_.read(shift, 16);
        return low;
    }
private:
    Bits& bits_;
    unsigned width_ = 4095;
    unsigned code_;
};

using Filter = std::array<std::array<std::array<int16_t, 256>, 16>, kChannels>;
void buildFilter(Filter& filter, const Table& table) {
    for (unsigned element = 0; element < table.elements; ++element) {
        for (int part = 0; part < 16; ++part) {
            const int taps = std::clamp(static_cast<int>(table.length[element]) - part * 8, 0, 8);
            for (int pattern = 0; pattern < 256; ++pattern) {
                int sum = 0;
                for (int i = 0; i < taps; ++i) {
                    sum += (((pattern >> i) & 1) != 0 ? 1 : -1) * table.coefficients[element][8 * part + i];
                }
                filter[element][part][pattern] = static_cast<int16_t>(sum);
            }
        }
    }
}

unsigned firstProbability(int value) {
    unsigned reversed = 0;
    for (unsigned bit = 0; bit < 7; ++bit) reversed = (reversed << 1) | ((value >> bit) & 1u);
    return reversed + 1;
}

constexpr auto crcTable() {
    std::array<uint32_t, 256> values{};
    for (uint32_t i = 0; i < 256; ++i) {
        uint32_t remainder = i << 24;
        for (unsigned bit = 0; bit < 8; ++bit)
            remainder = (remainder << 1) ^ ((remainder & 0x80000000u) != 0 ? 0x80000011u : 0);
        values[i] = remainder;
    }
    return values;
}
}

uint32_t crc(const uint8_t* data, size_t bytes) {
    static constexpr auto table = crcTable();
    uint32_t value = 0;
    for (size_t i = 0; i < bytes; ++i) value = (value << 8) ^ table[(value >> 24) ^ data[i]];
    return value;
}

bool decode(const uint8_t* input, size_t inputBytes, uint8_t* output, size_t outputBytes,
            int channels, int samplesPerChannel) {
    if (!input || !output || inputBytes < 2 || inputBytes > kMaxBytes + 1 ||
        channels < 1 || channels > static_cast<int>(kChannels) ||
        (samplesPerChannel != 64 * kFrameSamples && samplesPerChannel != 128 * kFrameSamples &&
         samplesPerChannel != 256 * kFrameSamples)) return false;
    const size_t exactSize = static_cast<size_t>(samplesPerChannel / 8) * channels;
    if (outputBytes < exactSize) return false;
    Bits bits(input, inputBytes);
    if (bits.read(1) == 0) {
        bits.read(1);
        if (bits.read(6) != 0 || inputBytes != exactSize + 1) return false;
        std::memcpy(output, input + 1, exactSize);
        return true;
    }

    // Common single-segment coding. Complex segment maps require the
    // extended decoder syntax. Fail before accepting any bytes for them.
    if (bits.read(3) != 7) return false;
    const bool sharedMap = bits.read(1) != 0;
    Table filters;
    Table probabilities;
    Mapping filterMap{};
    Mapping probabilityMap{};
    if (!readMap(bits, filters, filterMap, channels)) return false;
    if (sharedMap) {
        probabilities.elements = filters.elements;
        probabilityMap = filterMap;
    } else if (!readMap(bits, probabilities, probabilityMap, channels)) return false;

    std::array<bool, kChannels> halfProbability{};
    for (int channel = 0; channel < channels; ++channel) halfProbability[channel] = bits.read(1) != 0;
    if (!readTable(bits, filters, true) || !readTable(bits, probabilities, false) || bits.read(1) != 0) return false;
    Arithmetic arithmetic(bits);
    arithmetic.bit(firstProbability(filters.coefficients[0][0]));
    Filter expanded;
    buildFilter(expanded, filters);
    std::array<std::array<uint8_t, 16>, kChannels> history{};
    for (auto& channel : history) channel.fill(0xaa);
    std::memset(output, 0, exactSize);
    for (unsigned sample = 0; sample < static_cast<unsigned>(samplesPerChannel); ++sample) {
        for (int channel = 0; channel < channels; ++channel) {
            auto& status = history[channel];
            const auto& lookup = expanded[filterMap[channel]];
            int prediction = 0;
            for (unsigned i = 0; i < status.size(); ++i) prediction += lookup[i][status[i]];
            prediction &= 0xffff;
            if (prediction >= 0x8000) prediction -= 0x10000;
            unsigned probability = 128;
            if (!halfProbability[channel] || sample >= filters.length[filterMap[channel]]) {
                const unsigned table = probabilityMap[channel];
                const unsigned index = std::min(static_cast<unsigned>(std::abs(prediction)) >> 3,
                                                probabilities.length[table] - 1);
                probability = probabilities.coefficients[table][index];
            }
            unsigned value = (prediction < 0) ^ arithmetic.bit(probability);
            output[(sample / 8) * channels + channel] |= static_cast<uint8_t>(value << (7 - sample % 8));
            for (auto& byte : status) {
                const unsigned carry = byte >> 7;
                byte = static_cast<uint8_t>((byte << 1) | value);
                value = carry;
            }
        }
        if (!bits.valid()) return false;
    }
    return true;
}
}
