#include "dsd_decimator.h"
#include <jni.h>
#include <memory>
#include <utility>

using wavtape::dsd::Decimator;

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_playback_dsd_DsdPcmDecimator_nativeOpen(
    JNIEnv* env, jobject, jint channels, jint byteFactor, jint pcmFactor, jint warmup,
    jfloatArray bits, jfloatArray pcm) {
    if (channels < 1 || channels > 8 || byteFactor < 1 || byteFactor > 16 ||
        (pcmFactor != 1 && pcmFactor != 2 && pcmFactor != 4) || byteFactor * pcmFactor % 2 != 0 ||
        warmup < 0 || warmup > 64 || !bits || !pcm ||
        env->GetArrayLength(bits) != 12 * byteFactor * 256 || env->GetArrayLength(pcm) != 100) return 0;
    try {
        std::vector<float> bitKernel(env->GetArrayLength(bits)), pcmKernel(env->GetArrayLength(pcm));
        env->GetFloatArrayRegion(bits, 0, bitKernel.size(), bitKernel.data());
        env->GetFloatArrayRegion(pcm, 0, pcmKernel.size(), pcmKernel.data());
        if (env->ExceptionCheck()) return 0;
        return reinterpret_cast<jlong>(new Decimator(channels, byteFactor, pcmFactor, warmup,
            std::move(bitKernel), std::move(pcmKernel)));
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_playback_dsd_DsdPcmDecimator_nativeProcess(
    JNIEnv* env, jobject, jlong handle, jobject input, jint offset, jint frames, jint channels,
    jobject output, jint destination, jint remaining) {
    if (!handle || frames < 0 || frames > 65536 || offset < 0 || destination < 0 ||
        destination % alignof(float) != 0 || remaining < 0 || channels < 1 || channels > 8) return -1;
    const auto* source = input ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(input)) : nullptr;
    auto* target = static_cast<uint8_t*>(env->GetDirectBufferAddress(output));
    if ((input && (!source || env->GetDirectBufferCapacity(input) - offset < static_cast<int64_t>(frames) * channels * 2)) ||
        !target || env->GetDirectBufferCapacity(output) - destination < remaining ||
        reinterpret_cast<uintptr_t>(target) % alignof(float) != 0) return -1;
    return reinterpret_cast<Decimator*>(handle)->process(source ? source + offset : nullptr, frames,
        reinterpret_cast<float*>(target + destination), remaining / sizeof(float));
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_playback_dsd_DsdPcmDecimator_nativeReset(JNIEnv*, jobject, jlong handle) {
    if (handle) reinterpret_cast<Decimator*>(handle)->reset();
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_playback_dsd_DsdPcmDecimator_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Decimator*>(handle);
}
