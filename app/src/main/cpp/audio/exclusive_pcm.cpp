#include <jni.h>
#include <oboe/Oboe.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

namespace {

constexpr int64_t kTransitionNanos = 120'000'000;
constexpr int32_t kMaxWriteBytes = 256 * 1024;

// Oboe dispatches routing notifications on a worker thread, with the stream
// kept alive through the callback. Request a pause immediately on reroute.
class RouteGuard final : public oboe::AudioStreamRoutingCallback {
public:
    explicit RouteGuard(int32_t device) : device_(device) {}

    bool revoked() const {
        return revoked_.load(std::memory_order_acquire);
    }

    void revoke(oboe::AudioStream& stream) {
        revoked_.store(true, std::memory_order_release);
        (void)stream.requestPause();
    }

    void onRoutingChanged(oboe::AudioStream* stream, const int32_t* ids, int32_t count) override {
        if (count != 1 || ids == nullptr || ids[0] != device_) {
            moved_.store(true, std::memory_order_release);
            revoke(*stream);
        }
    }

    bool moved() const { return moved_.load(std::memory_order_acquire); }

private:
    const int32_t device_;
    std::atomic<bool> revoked_{false};
    std::atomic<bool> moved_{false};
};

class Playback {
public:
    Playback(std::shared_ptr<oboe::AudioStream> stream, std::shared_ptr<RouteGuard> guard)
        : stream_(std::move(stream)), route_(std::move(guard)), frameBytes_(stream_->getBytesPerFrame()) {
        resetPosition();
    }

    ~Playback() {
        (void)stream_->close();
    }

    bool healthy() {
        if (failed_ || route_->revoked()) return false;
        switch (stream_->getState()) {
            case oboe::StreamState::Open:
            case oboe::StreamState::Starting:
            case oboe::StreamState::Started:
            case oboe::StreamState::Pausing:
            case oboe::StreamState::Paused:
            case oboe::StreamState::Flushing:
            case oboe::StreamState::Flushed:
            case oboe::StreamState::Stopping:
            case oboe::StreamState::Stopped:
                break;
            default:
                failed_ = true;
                return false;
        }
        return !route_->revoked();
    }

    bool routeLost() const { return route_->moved(); }

    void invalidate() {
        route_->revoke(*stream_);
        failed_ = true;
    }

    bool play() {
        if (!healthy()) return false;
        const auto state = stream_->getState();
        if (state == oboe::StreamState::Started || state == oboe::StreamState::Starting) return true;
        if (stream_->requestStart() == oboe::Result::OK) return true;
        invalidate();
        return false;
    }

    void pause() {
        // If the transition times out, stop using the stream. The renderer
        // releases this session before opening its fallback.
        const auto state = stream_->getState();
        if (state != oboe::StreamState::Started && state != oboe::StreamState::Starting) return;
        if (stream_->pause(kTransitionNanos) != oboe::Result::OK) invalidate();
    }

    void flush() {
        if (!healthy()) return;
        pause();
        if (failed_) return;
        const auto state = stream_->getState();
        if (state != oboe::StreamState::Open && state != oboe::StreamState::Flushed &&
            stream_->flush(kTransitionNanos) != oboe::Result::OK) {
            invalidate();
            return;
        }
        resetPosition();
    }

    int32_t write(const void* samples, int32_t bytes) {
        if (bytes % frameBytes_ != 0 || !healthy()) return -1;
        // Android's stream buffer owns accepted frames. No callback inserts
        // silence or copies these samples into a second application queue.
        const auto frames = bytes / frameBytes_;
        if (frames == 0) return 0;
        const auto result = stream_->write(samples, frames, 0);
        if (!result) {
            if (result.error() == oboe::Result::ErrorWouldBlock ||
                result.error() == oboe::Result::ErrorTimeout) return 0;
            invalidate();
            return -1;
        }
        const auto accepted = result.value();
        if (accepted < 0 || accepted > frames) {
            invalidate();
            return -1;
        }
        submitted_ += accepted;
        return accepted * frameBytes_;
    }

    int64_t playedFrames() {
        // The stream's output read counter is the endpoint consumption index.
        // Clamp it to audio written by this session, including across underruns.
        if (!healthy()) return lastPlayed_;
        const int64_t position = stream_->getFramesRead();
        if (position >= readBase_) lastPlayed_ = std::clamp(position - readBase_, lastPlayed_, submitted_);
        return lastPlayed_;
    }

private:
    void resetPosition() {
        readBase_ = std::max<int64_t>(0, stream_->getFramesRead());
        submitted_ = 0;
        lastPlayed_ = 0;
    }

    const std::shared_ptr<oboe::AudioStream> stream_;
    const std::shared_ptr<RouteGuard> route_;
    const int32_t frameBytes_;
    int64_t readBase_ = 0;
    int64_t submitted_ = 0;
    int64_t lastPlayed_ = 0;
    bool failed_ = false;
};

// Native calls, including revoke from AudioDeviceCallback, are serialized.
// Monotonic tokens prevent an old callback from addressing a replacement stream.
std::mutex sessionMutex;
std::unique_ptr<Playback> session;
jlong sessionToken = 0;

Playback* active(jlong token) {
    return token != 0 && token == sessionToken ? session.get() : nullptr;
}

oboe::AudioFormat formatFor(int32_t code) {
    switch (code) {
        case 16: return oboe::AudioFormat::I16;
        case 24: return oboe::AudioFormat::I24;
        case 32: return oboe::AudioFormat::I32;
        case 132: return oboe::AudioFormat::Float;
        default: return oboe::AudioFormat::Unspecified;
    }
}

bool granted(const oboe::AudioStream& stream, int32_t rate, int32_t channels,
             oboe::ChannelMask layout, oboe::AudioFormat format, int32_t device) {
    const auto devices = stream.getDeviceIds();
    const int hardwareRate = stream.getHardwareSampleRate();
    const int hardwareChannels = stream.getHardwareChannelCount();
    const auto hardwareFormat = stream.getHardwareFormat();
    return stream.getAudioApi() == oboe::AudioApi::AAudio &&
           stream.getSharingMode() == oboe::SharingMode::Exclusive &&
           devices.size() == 1 && devices[0] == device &&
           stream.getSampleRate() == rate && stream.getChannelCount() == channels &&
           stream.getFormat() == format && stream.getBytesPerFrame() > 0 &&
           (stream.getChannelMask() == layout || stream.getChannelMask() == oboe::ChannelMask::Unspecified) &&
           (hardwareRate == oboe::kUnspecified || hardwareRate == rate) &&
           (hardwareChannels == oboe::kUnspecified || hardwareChannels == channels) &&
           (hardwareFormat == oboe::AudioFormat::Unspecified || hardwareFormat == format);
}

} // namespace

#define EXCLUSIVE_JNI(method) Java_com_example_playback_nativeaudio_ExclusivePcmTransport_##method

extern "C" JNIEXPORT jlong JNICALL
EXCLUSIVE_JNI(nativeOpen)(JNIEnv*, jclass, jint rate, jint channels, jint code, jint device) {
    const auto format = formatFor(code);
    if (rate < 8'000 || rate > 768'000 || channels < 1 || channels > 2 ||
        device <= 0 || format == oboe::AudioFormat::Unspecified) return 0;
    std::lock_guard<std::mutex> lock(sessionMutex);
    if (session != nullptr) return 0;
    std::shared_ptr<oboe::AudioStream> stream;
    try {
        oboe::AudioStreamBuilder builder;
        const auto layout = channels == 1 ? oboe::ChannelMask::Mono : oboe::ChannelMask::Stereo;
        auto route = std::make_shared<RouteGuard>(device);
        builder.setDirection(oboe::Direction::Output)
            ->setAudioApi(oboe::AudioApi::AAudio)
            ->setSharingMode(oboe::SharingMode::Exclusive)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
            ->setSampleRate(rate)
            ->setChannelCount(channels)
            ->setChannelMask(layout)
            ->setFormat(format)
            ->setDeviceId(device)
            ->setChannelConversionAllowed(false)
            ->setFormatConversionAllowed(false)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::None)
            ->setRoutingCallback(route)
            ->setBufferCapacityInFrames(rate / 10);
        if (builder.openStream(stream) != oboe::Result::OK || !stream) {
            if (stream) (void)stream->close();
            return 0;
        }
        if (route->revoked() || !granted(*stream, rate, channels, layout, format, device) ||
            !oboe::OboeExtensions::isMMapUsed(stream.get())) {
            (void)stream->close();
            return 0;
        }
        // A short platform buffer bounds the amount already accepted if a
        // headphone is removed or application mute is requested mid-buffer.
        const int32_t burst = stream->getFramesPerBurst();
        if (burst > 0) (void)stream->setBufferSizeInFrames(std::min(rate / 10, 4 * burst));
        session = std::make_unique<Playback>(stream, std::move(route));
        if (sessionToken == INT64_MAX) sessionToken = 0;
        return ++sessionToken;
    } catch (...) {
        if (stream) (void)stream->close();
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL
EXCLUSIVE_JNI(nativeWrite)(JNIEnv* env, jobject, jlong token, jobject buffer, jint offset, jint count) {
    if (!buffer || offset < 0 || count < 0 || count > kMaxWriteBytes) return -1;
    const auto size = env->GetDirectBufferCapacity(buffer);
    const auto data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!data || offset > size || count > size - offset) return -1;
    std::lock_guard<std::mutex> lock(sessionMutex);
    auto* output = active(token);
    return output ? output->write(data + offset, count) : -1;
}

extern "C" JNIEXPORT jboolean JNICALL
EXCLUSIVE_JNI(nativePlay)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    auto* output = active(token);
    return output && output->play() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
EXCLUSIVE_JNI(nativePause)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    if (auto* output = active(token)) output->pause();
}

extern "C" JNIEXPORT void JNICALL
EXCLUSIVE_JNI(nativeFlush)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    if (auto* output = active(token)) output->flush();
}

extern "C" JNIEXPORT jboolean JNICALL
EXCLUSIVE_JNI(nativeHealthy)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    auto* output = active(token);
    return output && output->healthy() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
EXCLUSIVE_JNI(nativePlayedFrames)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    auto* output = active(token);
    return output ? output->playedFrames() : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
EXCLUSIVE_JNI(nativeRouteLost)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    const auto* playback = active(token);
    return playback != nullptr && playback->routeLost();
}

extern "C" JNIEXPORT void JNICALL
EXCLUSIVE_JNI(nativeInvalidate)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    if (auto* output = active(token)) output->invalidate();
}

extern "C" JNIEXPORT void JNICALL
EXCLUSIVE_JNI(nativeClose)(JNIEnv*, jobject, jlong token) {
    std::lock_guard<std::mutex> lock(sessionMutex);
    if (active(token)) session.reset();
}
