#pragma once

#include <cstdint>
#include <cstddef>

namespace wavtape::usb {

// Native alternates and word order are documented in the Linux USB audio
// quirk table. DoP is enabled only for explicitly documented carrier support.
struct DsdProfile {
    int nativeAlternate;
    int nativeMode;
    int nativeRateLevel;
    int dopAlternate;
    int dopRateLevel;

    constexpr uint32_t encoded() const {
        return nativeAlternate | (nativeMode << 4) | (nativeRateLevel << 8) |
            (dopAlternate << 12) | (dopRateLevel << 16);
    }

    constexpr bool permits(int alternate, int mode, int rate) const {
        if (mode == 0) return alternate != nativeAlternate;
        if (mode == nativeMode && alternate == nativeAlternate) {
            return rate >= 88200 && rate <= (88200 << nativeRateLevel) &&
                (rate == 88200 || rate == 176400 || rate == 352800 || rate == 705600 || rate == 1411200);
        }
        if (mode == 3 || mode == 4) {
            return dopAlternate != 0 && alternate == dopAlternate &&
                rate >= 176400 && rate <= (176400 << dopRateLevel) &&
                (rate == 176400 || rate == 352800 || rate == 705600 || rate == 1411200 || rate == 2822400);
        }
        return false;
    }
};

constexpr DsdProfile dsdProfile(uint16_t vendor, uint16_t product, int revision) {
    if (vendor == 0x2772 && product == 0x0230) return {2, 8, 3, 1, 2};  // Pro-Ject Pre Box S2 Digital
    if (vendor == 0x20b1 && product == 0x3089) return {2, 8, 2, 1, 2};  // Mola Mola Tambaqui
    if (vendor == 0x139f && product == 0x5504) return {2, 8, 1, 0, 0};  // Nagra HD DAC
    if (vendor == 0x1db5 && product == 0x0003) return {3, 8, 2, 0, 0};  // Bryston BDA-3
    if (vendor == 0x16d0 && product == 0x09db) return {3, 8, 2, 1, 1};  // NuPrime DAC-9, USB DoP through 352.8 kHz
    if (vendor == 0x2622 && product == 0x0041) return {3, 8, 2, 0, 0};  // Audiolab M-DAC+
    if (vendor == 0x16d0 && product == 0x071a) {                         // Amanero Combo384
        if (revision == 0x199) return {2, 9, 1, 0, 0};
        if (revision == 0x19b || revision == 0x203) return {2, 8, 1, 0, 0};
        // Keep unrecognized firmware away from the potentially raw alternate.
        return {2, 0, 0, 0, 0};
    }
    return {};
}
// Reconfirm the wire mode and slot widths using descriptors read from the
// authorized libusb file descriptor rather than trusting JNI parameters.
inline bool verifyDsdWire(const uint8_t* bytes, int length, int mode, int frameBytes) {
    if (mode == 0) return true;
    int channels = 0;
    int width = 0;
    bool general = false, format = false;
    for (int offset = 0; offset < length;) {
        if (!bytes || length - offset < 3) return false;
        const auto* descriptor = bytes + offset;
        const int size = descriptor[0];
        if (size < 3 || size > length - offset) return false;
        if (descriptor[1] == 0x24 && descriptor[2] == 1) {
            if (general || size < 16 || descriptor[5] != 1) return false;
            const uint32_t mask = descriptor[6] | (descriptor[7] << 8) | (descriptor[8] << 16) |
                (static_cast<uint32_t>(descriptor[9]) << 24);
            if (mode >= 8 ? mask != 1u && mask != 0x80000000u && mask != 0x80000001u : mask != 1u) return false;
            channels = descriptor[10];
            general = true;
        }
        if (descriptor[1] == 0x24 && descriptor[2] == 2) {
            if (format || size < 6 || descriptor[3] != 1) return false;
            width = descriptor[4];
            const int depth = descriptor[5];
            if (mode >= 8 ? width != 4 || depth != 32 : width != mode || depth < 24 || depth > width * 8) return false;
            format = true;
        }
        offset += size;
    }
    return general && format && channels >= 1 && channels <= 2 && channels * width == frameBytes;
}

}
