#include <jni.h>

#include <cstdint>
#include <cstring>
#include <memory>
#include <new>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>
}

namespace {
constexpr int kMaxFrames = 65535;
constexpr int kMaxPacket = 4 * 1024 * 1024;

struct Decoder {
    AVCodecContext* codec = nullptr;
    AVFrame* frame = nullptr;
    AVPacket* packet = nullptr;
    int bits = 0;
    int channels = 0;
    int rate = 0;
    int maxFrames = 0;

    ~Decoder() {
        av_packet_free(&packet);
        av_frame_free(&frame);
        avcodec_free_context(&codec);
    }
};

Decoder* decoder(jlong token) { return reinterpret_cast<Decoder*>(token); }

// ByteBuffer audio in Media3 uses standard Android channel order. Reject
// layouts the current sink cannot carry without remapping or dropping a channel.
bool supportedLayout(const AVChannelLayout& layout, int channels) {
    constexpr uint64_t masks[] = {
        0, AV_CH_LAYOUT_MONO, AV_CH_LAYOUT_STEREO, AV_CH_LAYOUT_SURROUND,
        AV_CH_LAYOUT_QUAD, AV_CH_LAYOUT_5POINT0_BACK, AV_CH_LAYOUT_5POINT1_BACK,
        AV_CH_LAYOUT_5POINT1_BACK | AV_CH_BACK_CENTER, AV_CH_LAYOUT_7POINT1
    };
    return layout.order == AV_CHANNEL_ORDER_NATIVE && layout.nb_channels == channels &&
        layout.u.mask == masks[channels];
}

bool initialize(Decoder& d, AVCodecID id, const uint8_t* config, int length, int channels, int rate) {
    const bool flac = id == AV_CODEC_ID_FLAC;
    if (length != (flac ? 34 : 24) || channels < 1 || channels > 8 || rate < 8000 || rate > 768000)
        return false;
    if (flac) {
        d.maxFrames = AV_RB16(config + 2);
        d.bits = (((config[12] & 1) << 4) | (config[13] >> 4)) + 1;
        if (static_cast<int>(AV_RB24(config + 10) >> 4) != rate ||
            ((config[12] >> 1) & 7) + 1 != channels || d.bits < 4) return false;
    } else {
        const uint32_t maximum = AV_RB32(config);
        if (maximum > kMaxFrames || config[4] != 0 || config[9] != channels ||
            AV_RB32(config + 20) != static_cast<uint32_t>(rate)) return false;
        d.maxFrames = static_cast<int>(maximum);
        d.bits = config[5];
        if (d.bits != 16 && d.bits != 20 && d.bits != 24 && d.bits != 32) return false;
    }
    if (d.maxFrames <= 0 || d.bits > 32) return false;
    const AVCodec* codec = avcodec_find_decoder(id);
    if (!codec) return false;
    d.codec = avcodec_alloc_context3(codec);
    d.frame = av_frame_alloc();
    d.packet = av_packet_alloc();
    if (!d.codec || !d.frame || !d.packet) return false;
    const int prefix = flac ? 0 : 12;
    d.codec->extradata = static_cast<uint8_t*>(av_mallocz(prefix + length + AV_INPUT_BUFFER_PADDING_SIZE));
    if (!d.codec->extradata) return false;
    if (prefix) {
        AV_WB32(d.codec->extradata, prefix + length);
        std::memcpy(d.codec->extradata + 4, "alac", 4);
    }
    std::memcpy(d.codec->extradata + prefix, config, length);
    d.codec->extradata_size = prefix + length;
    d.codec->thread_count = 1;
    d.codec->max_samples = static_cast<int64_t>(d.maxFrames) * channels;
    d.codec->err_recognition = AV_EF_CRCCHECK | AV_EF_EXPLODE;
    d.channels = channels;
    d.rate = rate;
    return avcodec_open2(d.codec, codec, nullptr) == 0 && d.codec->sample_rate == rate &&
        d.codec->ch_layout.nb_channels == channels && d.codec->bits_per_raw_sample == d.bits;
}

int decode(Decoder& d, uint8_t* input, int size, uint8_t* output, int64_t capacity) {
    // The adapter reserves FFmpeg's required zero padding on its reusable direct input buffer.
    std::memset(input + size, 0, AV_INPUT_BUFFER_PADDING_SIZE);
    d.packet->data = input;
    d.packet->size = size;
    const int submitted = avcodec_send_packet(d.codec, d.packet);
    d.packet->data = nullptr;
    d.packet->size = 0;
    if (submitted < 0 || avcodec_receive_frame(d.codec, d.frame) < 0) return -1;
    const AVFrame& frame = *d.frame;
    const auto encoding = static_cast<AVSampleFormat>(frame.format);
    const bool shortSamples = d.bits <= 16;
    const int width = shortSamples ? 2 : d.bits <= 24 ? 3 : 4;
    if (av_get_packed_sample_fmt(encoding) != (shortSamples ? AV_SAMPLE_FMT_S16 : AV_SAMPLE_FMT_S32) ||
        frame.sample_rate != d.rate || !supportedLayout(frame.ch_layout, d.channels) ||
        d.codec->bits_per_raw_sample != d.bits || frame.nb_samples <= 0 || frame.nb_samples > d.maxFrames ||
        capacity < static_cast<int64_t>(frame.nb_samples) * d.channels * width ||
        (frame.flags & AV_FRAME_FLAG_CORRUPT)) return -1;

    const bool planar = av_sample_fmt_is_planar(encoding);
    uint8_t* next = output;
    if (!planar && width != 3) {
        const auto bytes = frame.nb_samples * d.channels * width;
        std::memcpy(output, frame.data[0], bytes);  // All supported Android ABIs are little-endian.
        return bytes;
    }
    for (int sample = 0; sample < frame.nb_samples; ++sample) {
        for (int channel = 0; channel < d.channels; ++channel) {
            const uint8_t* plane = frame.extended_data[planar ? channel : 0];
            const int index = planar ? sample : sample * d.channels + channel;
            if (shortSamples) {
                AV_WL16(next, AV_RN16A(plane + 2 * index));
            } else {
                const auto value = AV_RN32A(plane + 4 * index);
                if (width == 3) AV_WL24(next, value >> 8);
                else AV_WL32(next, value);
            }
            next += width;
        }
    }
    return static_cast<int>(next - output);
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_playback_LosslessSoftwareCodec_nativeOpen(JNIEnv* env, jobject,
    jboolean flac, jbyteArray configuration, jint channels, jint rate) {
    if (!configuration) return 0;
    const int length = env->GetArrayLength(configuration);
    if (length != (flac ? 34 : 24)) return 0;
    uint8_t config[34]{};
    env->GetByteArrayRegion(configuration, 0, length, reinterpret_cast<jbyte*>(config));
    if (env->ExceptionCheck()) return 0;
    auto instance = std::unique_ptr<Decoder>(new (std::nothrow) Decoder());
    if (!instance || !initialize(*instance, flac ? AV_CODEC_ID_FLAC : AV_CODEC_ID_ALAC,
                                 config, length, channels, rate)) return 0;
    return reinterpret_cast<jlong>(instance.release());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_playback_LosslessSoftwareCodec_nativeDecode(JNIEnv* env, jobject, jlong handle,
    jobject source, jint size, jobject target) {
    auto* d = decoder(handle);
    if (!d || !source || !target || size <= 0 || size > kMaxPacket) return -1;
    const auto inputCapacity = env->GetDirectBufferCapacity(source);
    const auto outputCapacity = env->GetDirectBufferCapacity(target);
    auto* input = static_cast<uint8_t*>(env->GetDirectBufferAddress(source));
    auto* output = static_cast<uint8_t*>(env->GetDirectBufferAddress(target));
    if (!input || !output || input == output || inputCapacity < size + AV_INPUT_BUFFER_PADDING_SIZE ||
        outputCapacity <= 0) return -1;
    const auto result = decode(*d, input, size, output, outputCapacity);
    av_frame_unref(d->frame);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_playback_LosslessSoftwareCodec_nativeFlush(JNIEnv*, jobject, jlong handle) {
    if (auto* d = decoder(handle)) avcodec_flush_buffers(d->codec);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_playback_LosslessSoftwareCodec_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete decoder(handle);
}
