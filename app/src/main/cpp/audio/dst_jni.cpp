#include "dst_frame.h"
#include <jni.h>

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_playback_dsd_DstDecoder_nativeDecode(
    JNIEnv* env, jobject, jobject input, jint size, jobject output, jint channels, jint samples,
    jlong expectedCrc) {
    if (size < 0 || env->GetDirectBufferCapacity(input) < size ||
        channels < 1 || channels > 2 || samples <= 0 || samples % 8 != 0) return JNI_FALSE;
    const auto capacity = env->GetDirectBufferCapacity(output);
    const auto bytes = static_cast<jlong>(samples / 8) * channels;
    if (capacity < bytes || expectedCrc < -1 || expectedCrc > 0xffffffffLL) return JNI_FALSE;
    auto* source = static_cast<uint8_t*>(env->GetDirectBufferAddress(input));
    auto* target = static_cast<uint8_t*>(env->GetDirectBufferAddress(output));
    if (!wavtape::dst::decode(source, size, target, static_cast<size_t>(bytes), channels, samples)) return JNI_FALSE;
    return (expectedCrc == -1 || wavtape::dst::crc(target, bytes) == expectedCrc) ? JNI_TRUE : JNI_FALSE;
}
