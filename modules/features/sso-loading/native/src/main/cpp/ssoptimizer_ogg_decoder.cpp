#include <bit>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <string>

#include <jni.h>

#include "github_kasuminova_ssoptimizer_common_loading_sound_NativeOggDecoder.h"

#define STB_VORBIS_NO_STDIO
#define STB_VORBIS_NO_PUSHDATA_API

#if defined(__GNUC__) || defined(__clang__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function"
#pragma GCC diagnostic ignored "-Wunused-parameter"
#pragma GCC diagnostic ignored "-Wunused-variable"
#pragma GCC diagnostic ignored "-Wsign-compare"
#pragma GCC diagnostic ignored "-Wshadow"
#pragma GCC diagnostic ignored "-Wmaybe-uninitialized"
#endif

#include "vendor/stb_vorbis.c"

#if defined(__GNUC__) || defined(__clang__)
#pragma GCC diagnostic pop
#endif

namespace {

constexpr const char* DECODED_OGG_CLASS =
        "github/kasuminova/ssoptimizer/common/loading/sound/NativeDecodedOgg";

void throwJavaException(JNIEnv* env, const char* className, const std::string& message) {
    jclass exceptionClass = env->FindClass(className);
    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message.c_str());
    }
}

jobject allocateDirectPcmBuffer(JNIEnv* env, const jint byteLength) {
    jclass byteBufferClass = env->FindClass("java/nio/ByteBuffer");
    if (byteBufferClass == nullptr) {
        return nullptr;
    }

    jmethodID allocateDirect = env->GetStaticMethodID(
            byteBufferClass,
            "allocateDirect",
            "(I)Ljava/nio/ByteBuffer;"
    );
    if (allocateDirect == nullptr) {
        return nullptr;
    }

    return env->CallStaticObjectMethod(byteBufferClass, allocateDirect, byteLength);
}

jobject createDecodedOgg(JNIEnv* env,
                         const jint channels,
                         const jint sampleRate,
                         const jobject directBuffer) {
    jclass decodedOggClass = env->FindClass(DECODED_OGG_CLASS);
    if (decodedOggClass == nullptr) {
        return nullptr;
    }

    jmethodID constructor = env->GetMethodID(
            decodedOggClass,
            "<init>",
            "(IILjava/nio/ByteBuffer;)V"
    );
    if (constructor == nullptr) {
        return nullptr;
    }

    return env->NewObject(decodedOggClass, constructor, channels, sampleRate, directBuffer);
}

void copyPcmLittleEndian(std::uint8_t* dst, const short* src, const size_t totalSamples) {
    if constexpr (std::endian::native == std::endian::little) {
        std::memcpy(dst, src, totalSamples * sizeof(std::int16_t));
    } else {
        for (size_t i = 0; i < totalSamples; ++i) {
            const auto sample = static_cast<std::uint16_t>(src[i]);
            dst[i * 2] = static_cast<std::uint8_t>(sample & 0xFFu);
            dst[i * 2 + 1] = static_cast<std::uint8_t>((sample >> 8u) & 0xFFu);
        }
    }
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_loading_sound_NativeOggDecoder_nativeIsSupported(
        JNIEnv* env,
        jclass clazz) {
    (void) env;
    (void) clazz;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_github_kasuminova_ssoptimizer_common_loading_sound_NativeOggDecoder_decodeOgg0(
        JNIEnv* env,
        jclass clazz,
        jbyteArray oggBytes) {
    (void) clazz;
    if (oggBytes == nullptr) {
        throwJavaException(env, "java/lang/NullPointerException", "oggBytes");
        return nullptr;
    }

    const jsize oggLength = env->GetArrayLength(oggBytes);
    if (oggLength <= 0) {
        throwJavaException(env, "java/io/IOException", "OGG byte array is empty");
        return nullptr;
    }

    jboolean isCopy = JNI_FALSE;
    jbyte* rawBytes = env->GetByteArrayElements(oggBytes, &isCopy);
    if (rawBytes == nullptr) {
        throwJavaException(env, "java/lang/OutOfMemoryError", "Failed to access OGG byte array");
        return nullptr;
    }

    int channels = 0;
    int sampleRate = 0;
    short* pcmOutput = nullptr;
    const int samplesPerChannel = stb_vorbis_decode_memory(
            reinterpret_cast<const unsigned char*>(rawBytes),
            static_cast<int>(oggLength),
            &channels,
            &sampleRate,
            &pcmOutput
    );
    env->ReleaseByteArrayElements(oggBytes, rawBytes, JNI_ABORT);

    if (samplesPerChannel <= 0 || pcmOutput == nullptr || channels <= 0 || sampleRate <= 0) {
        if (pcmOutput != nullptr) {
            std::free(pcmOutput);
        }
        throwJavaException(
                env,
                "java/io/IOException",
                "stb_vorbis_decode_memory failed (samples=" + std::to_string(samplesPerChannel)
                        + ", channels=" + std::to_string(channels)
                        + ", sampleRate=" + std::to_string(sampleRate) + ")"
        );
        return nullptr;
    }

    const std::uint64_t totalSamples64 =
            static_cast<std::uint64_t>(samplesPerChannel) * static_cast<std::uint64_t>(channels);
    const std::uint64_t byteLength64 = totalSamples64 * sizeof(std::int16_t);
    if (byteLength64 == 0 || byteLength64 > static_cast<std::uint64_t>(std::numeric_limits<jint>::max())) {
        std::free(pcmOutput);
        throwJavaException(env, "java/io/IOException", "Decoded OGG PCM size exceeds Java ByteBuffer limit");
        return nullptr;
    }

    const auto byteLength = static_cast<jint>(byteLength64);
    jobject directBuffer = allocateDirectPcmBuffer(env, byteLength);
    if (directBuffer == nullptr || env->ExceptionCheck()) {
        std::free(pcmOutput);
        return nullptr;
    }

    void* directAddress = env->GetDirectBufferAddress(directBuffer);
    const jlong directCapacity = env->GetDirectBufferCapacity(directBuffer);
    if (directAddress == nullptr || directCapacity < byteLength) {
        std::free(pcmOutput);
        throwJavaException(env, "java/io/IOException", "Allocated direct ByteBuffer is unavailable");
        return nullptr;
    }

    copyPcmLittleEndian(
            static_cast<std::uint8_t*>(directAddress),
            pcmOutput,
            static_cast<size_t>(totalSamples64)
    );
    std::free(pcmOutput);

    return createDecodedOgg(env, static_cast<jint>(channels), static_cast<jint>(sampleRate), directBuffer);
}
