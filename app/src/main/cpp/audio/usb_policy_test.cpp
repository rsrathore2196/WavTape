#include "usb_pcm_policy.h"
#include "usb_dsd_profiles.h"
#include <array>
#include <cassert>
#include <cstdint>
#include <numeric>

using namespace wavtape::usb;

int main() {
    constexpr auto project = wavtape::usb::dsdProfile(0x2772, 0x0230, 1);
    constexpr auto mola = wavtape::usb::dsdProfile(0x20b1, 0x3089, 1);
    constexpr auto amanero = wavtape::usb::dsdProfile(0x16d0, 0x071a, 0x199);
    static_assert(project.permits(2, 8, 705600) && project.permits(1, 3, 705600));
    static_assert(mola.permits(1, 4, 705600) && !mola.permits(2, 8, 705600));
    static_assert(amanero.permits(2, 9, 176400) && !amanero.permits(2, 8, 176400));
    static_assert(!wavtape::usb::dsdProfile(0x16d0, 0x071a, 0x198).permits(2, 0, 176400));
    static_assert(!wavtape::usb::dsdProfile(0x1000, 0x1000, 0).permits(1, 4, 176400));
    constexpr auto nagra = wavtape::usb::dsdProfile(0x139f, 0x5504, 1);
    constexpr auto bryston = wavtape::usb::dsdProfile(0x1db5, 0x0003, 1);
    static_assert(nagra.permits(2, 8, 176400) && !nagra.permits(2, 8, 352800));
    static_assert(bryston.permits(3, 8, 352800) && !bryston.permits(2, 8, 352800));
    static_assert(!nagra.permits(1, 3, 176400) && !bryston.permits(1, 4, 176400));
    constexpr auto nuprime = wavtape::usb::dsdProfile(0x16d0, 0x09db, 1);
    constexpr auto audiolab = wavtape::usb::dsdProfile(0x2622, 0x0041, 1);
    static_assert(nuprime.permits(3, 8, 352800) && nuprime.permits(1, 4, 352800));
    static_assert(!nuprime.permits(2, 4, 352800) && !nuprime.permits(1, 4, 705600));
    static_assert(audiolab.permits(3, 8, 352800) && !audiolab.permits(1, 3, 176400));
    static_assert(superSpeedPlusIntervalBytes(2, 0x80, 65536) == 49152);
    static_assert(superSpeedPlusIntervalBytes(2, 0x80, 8000) == 8000);
    static_assert(superSpeedPlusIntervalBytes(2, 0x40, 65536) == 0);
    const uint8_t pcmEight[]{16,0x24,1,1,0,1,1,0,0,0,8,0x3f,6,0,0,0, 6,0x24,2,1,4,24};
    assert(verifyMultichannelPcm(pcmEight, sizeof pcmEight, true, 8, 32));
    assert(!verifyMultichannelPcm(pcmEight, sizeof pcmEight - 1, true, 8, 32));
    assert(!verifyMultichannelPcm(pcmEight, sizeof pcmEight, true, 8, 24));
    const uint8_t wireDescriptors[]{16,0x24,1,1,0,1,1,0,0,0,2,3,0,0,0,0, 6,0x24,2,1,4,32};
    assert(wavtape::usb::verifyDsdWire(wireDescriptors, sizeof wireDescriptors, 9, 8));
    assert(!wavtape::usb::verifyDsdWire(wireDescriptors, sizeof wireDescriptors, 3, 8));
    assert(!wavtape::usb::verifyDsdWire(wireDescriptors, sizeof wireDescriptors - 1, 9, 8));

    for (const auto rate : {44100, 48000, 96000, 192000, 384000, 768000}) {
        PacketCadence hs(rate, 125);
        int frames = 0;
        for (int i = 0; i < 8000; ++i) frames += hs.nextFrames();
        assert(frames == rate);
    }
    PacketCadence fs(48000, 1000);
    const std::array<uint8_t, 3> fsFeedback{0, 0, 12}; // 48 frames/ms, 10.14
    assert(fs.acceptFeedback(fsFeedback.data(), fsFeedback.size(), false));
    assert(fs.nextFrames() == 48);
    const std::array<uint8_t, 4> hsFeedback{0, 0, 6, 0}; // 6 frames/microframe, 16.16
    PacketCadence hs(48000, 500);
    assert(hs.acceptFeedback(hsFeedback.data(), hsFeedback.size(), true));
    assert(hs.nextFrames() == 24);
    assert(!hs.acceptFeedback(fsFeedback.data(), fsFeedback.size(), true));
    const std::array<uint8_t, 4> invalidFeedback{0xff, 0xff, 0xff, 0xff};
    assert(!hs.acceptFeedback(invalidFeedback.data(), invalidFeedback.size(), true));
    assert(!hs.acceptFeedback(nullptr, 4, true));

    assert(safeCeiling(-90 * 256, 0, 128, -20 * 256) == -40 * 256);
    assert(safeCeiling(-90 * 256, 0, 256, -48 * 256) == -48 * 256);
    assert(!safeCeiling(-24 * 256, 0, 256, 0));
    assert(!safeCeiling(-90 * 256, 0, 0, -60 * 256));
    assert(!safeCeiling(-90 * 256, 0, 256, 1));
    assert(boundedVolume(0.5f, -60 * 256, -40 * 256, 256) == -50 * 256);
    assert(!boundedVolume(1.1f, -60 * 256, -40 * 256, 256));
    assert(!boundedVolume(-0.1f, -60 * 256, -40 * 256, 256));

    assert(nextVolumeStep(-40 * 256, 0, 256) == -37 * 256);
    assert(nextVolumeStep(-40 * 256, -80 * 256, 256) == -80 * 256);
    assert(nextVolumeStep(-40 * 256, 0, 5 * 256) == -35 * 256);
    const uint8_t fixedFormat[]{11, 0x24, 2, 1, 2, 3, 24, 1, 0x44, 0xac, 0};
    const uint8_t fixedEndpoint[]{7, 0x25, 1, 0, 0, 0, 0};
    const uint8_t programmableEndpoint[]{7, 0x25, 1, 1, 0, 0, 0};
    assert(uac1FixedRate(fixedFormat, sizeof(fixedFormat), fixedEndpoint, sizeof(fixedEndpoint), 44100));
    assert(!uac1FixedRate(fixedFormat, sizeof(fixedFormat), fixedEndpoint, sizeof(fixedEndpoint), 48000));
    assert(!uac1FixedRate(fixedFormat, sizeof(fixedFormat), programmableEndpoint, sizeof(programmableEndpoint), 44100));
    assert(!uac1FixedRate(fixedFormat, 7, fixedEndpoint, sizeof(fixedEndpoint), 44100));

    DopFraming dop(3, 2);
    std::array<uint8_t, 12> payload{1, 2, 0x05, 3, 4, 0x05, 5, 6, 0xfa, 7, 8, 0xfa};
    assert(dop.validateInput(payload.data(), 1));
    assert(!dop.validateInput(payload.data(), 1));
    assert(dop.validateInput(payload.data() + 6, 1));
    std::array<uint8_t, 6> silence{};
    dop.encodeWire(silence.data(), 0, 1);
    const std::array<uint8_t, 6> expectedSilence{0x69, 0x69, 0x05, 0x69, 0x69, 0x05};
    assert(silence == expectedSilence);
    dop.encodeWire(payload.data(), 2, 2);
    const std::array<uint8_t, 12> remapped{1, 2, 0xfa, 3, 4, 0xfa, 5, 6, 0x05, 7, 8, 0x05};
    assert(payload == remapped);

    DopFraming dop32(4, 1);
    std::array<uint8_t, 4> pcm{1, 2, 3, 0x05};
    assert(!dop32.validateInput(pcm.data(), 1));
    pcm[0] = 0;
    assert(dop32.validateInput(pcm.data(), 1));
    dop32.encodeWire(pcm.data(), 0, 1);
    const std::array<uint8_t, 4> expectedSilence32{0, 0x69, 0x69, 0x05};
    assert(pcm == expectedSilence32);

    auto full = validateCompletion(true, 480, 480, 400, 4);
    assert(full.exact && full.confirmedFrames == 100);
    auto shortPacket = validateCompletion(true, 480, 399, 400, 4);
    assert(!shortPacket.exact && shortPacket.confirmedFrames == 99);
    assert(!validateCompletion(false, 480, 480, 480, 4).exact);
    assert(!validateCompletion(true, 480, 484, 480, 4).exact);
    assert(!validateCompletion(true, 481, 481, 480, 4).exact);
    assert(!validateCompletion(true, 480, 480, 480, 0).exact);

    PcmRing ring(12);
    const std::array<uint8_t, 8> first{1, 2, 3, 4, 5, 6, 7, 8};
    std::array<uint8_t, 8> playback{};
    assert(ring.write(first.data(), first.size()) == 8);
    assert(ring.read(playback.data(), 4) == 4);
    assert(playback[0] == 1 && playback[3] == 4);
    assert(ring.write(first.data(), first.size()) == 8);
    assert(ring.write(first.data(), first.size()) == 0);
    assert(ring.read(playback.data(), 8) == 8);
    assert(playback[0] == 5 && playback[3] == 8 && playback[4] == 1 && playback[7] == 4);
    ring.clear();
    assert(ring.size() == 0);
}
