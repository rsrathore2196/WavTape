#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace wavtape::dsd {
/** Convolve byte-domain DSD lookups, then a symmetric PCM low-pass. */
class Decimator {
public:
    Decimator(int channels, int byteFactor, int pcmFactor, int warmup,
              std::vector<float> bitKernel, std::vector<float> pcmKernel)
        : channels_(channels), firstFactor_(byteFactor), secondFactor_(pcmFactor), delay_(warmup),
          bitKernel_(std::move(bitKernel)), pcmKernel_(std::move(pcmKernel)), bitWindow_(bitKernel_.size() / 256),
          pcmWindow_(pcmKernel_.size()), history_(channels_ * bitWindow_ * 2), pcm_(channels_ * pcmWindow_ * 2) {
        reset();
    }

    void reset() {
        std::fill(history_.begin(), history_.end(), 0x69);
        std::fill(pcm_.begin(), pcm_.end(), 0.0f);
        dsdIndex_ = pcmIndex_ = dsdPhase_ = pcmPhase_ = 0;
        warmup_ = delay_;
    }

    int process(const uint8_t* input, size_t frames, float* output, size_t capacity) {
        const size_t advance = static_cast<size_t>(firstFactor_) * secondFactor_ / 2;
        if (!output || capacity < ((frames + advance - 1) / advance) * channels_) return -1;
        int written = 0;
        for (size_t frame = 0; frame < frames; ++frame) {
            for (int half = 0; half < 2; ++half) {
                for (int ch = 0; ch < channels_; ++ch) {
                    auto* ring = history_.data() + ch * bitWindow_ * 2;
                    ring[dsdIndex_] = ring[dsdIndex_ + bitWindow_] =
                        input ? input[frame * channels_ * 2 + ch * 2 + half] : 0x69;
                }
                if (++dsdIndex_ == bitWindow_) dsdIndex_ = 0;
                if (++dsdPhase_ != firstFactor_) continue;
                dsdPhase_ = 0;
                for (int ch = 0; ch < channels_; ++ch) {
                    const auto* history = history_.data() + ch * bitWindow_ * 2 + dsdIndex_;
                    float sum = 0;
                    for (size_t tap = 0; tap < bitWindow_; ++tap) sum += bitKernel_[(tap << 8) | history[tap]];
                    auto* pcm = pcm_.data() + ch * pcmWindow_ * 2;
                    pcm[pcmIndex_] = pcm[pcmIndex_ + pcmWindow_] = sum;
                }
                if (++pcmIndex_ == pcmWindow_) pcmIndex_ = 0;
                if (++pcmPhase_ != secondFactor_) continue;
                pcmPhase_ = 0;
                if (warmup_ > 0) {
                    --warmup_;
                    continue;
                }
                for (int ch = 0; ch < channels_; ++ch) {
                    const auto* pcm = pcm_.data() + ch * pcmWindow_ * 2 + pcmIndex_;
                    float sum = 0;
                    for (size_t tap = 0; tap < pcmWindow_ / 2; ++tap)
                        sum += pcmKernel_[tap] * (pcm[tap] + pcm[pcmWindow_ - 1 - tap]);
                    output[written++] = std::clamp(sum * 0.5f, -1.0f, 1.0f);
                }
            }
        }
        return written * sizeof(float);
    }

private:
    const int channels_, firstFactor_, secondFactor_, delay_;
    const std::vector<float> bitKernel_, pcmKernel_;
    const size_t bitWindow_, pcmWindow_;
    std::vector<uint8_t> history_;
    std::vector<float> pcm_;
    size_t dsdIndex_ = 0, pcmIndex_ = 0;
    int dsdPhase_ = 0, pcmPhase_ = 0, warmup_ = 0;
};
}
