#pragma once

#include <cstddef>
#include <cstdint>

namespace wavtape::dst {
bool decode(const uint8_t* input, size_t inputBytes, uint8_t* output, size_t outputBytes,
            int channels, int samplesPerChannel);
uint32_t crc(const uint8_t* data, size_t bytes);
}
