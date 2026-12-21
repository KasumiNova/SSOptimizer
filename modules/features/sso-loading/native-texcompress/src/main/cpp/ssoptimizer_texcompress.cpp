#include <cstdint>
#include <cstdio>
#include <vector>

#include <jni.h>

#include "github_kasuminova_ssoptimizer_common_loading_texture_compress_NativeTextureCompressor.h"
#include "github_kasuminova_ssoptimizer_common_runtime_NativeRuntime.h"
#include "texcompress_core.h"
#include "vendor/bc7enc.h"
#include "vendor/rgbcx.h"

namespace {

// 覆盖三种编码路径和 vendor 全局表初始化，避免初始化遗漏延迟到实际压缩时暴露。
bool selfTest() {
    uint8_t pixels[64];
    for (int i = 0; i < 16; i++) {
        pixels[i * 4 + 0] = static_cast<uint8_t>(i * 16);
        pixels[i * 4 + 1] = static_cast<uint8_t>(255 - i * 16);
        pixels[i * 4 + 2] = static_cast<uint8_t>(i * 8);
        pixels[i * 4 + 3] = 255;
    }
    std::vector<uint8_t> out;
    for (int format : {ssotex::FORMAT_BC1, ssotex::FORMAT_BC3, ssotex::FORMAT_BC7}) {
        if (!ssotex::compressContainer(format, pixels, 4, 4, 1, ssotex::QUALITY_FAST, false, out)) {
            fprintf(stderr, "[SSOptimizer] texcompress: 自测失败 format=%d\n", format);
            return false;
        }
    }
    for (int i = 8; i < 16; i++) {
        pixels[i * 4 + 3] = 0;
    }
    if (!ssotex::compressContainer(ssotex::FORMAT_BC1, pixels, 4, 4, 1, ssotex::QUALITY_FAST, true, out)) {
        fprintf(stderr, "[SSOptimizer] texcompress: 自测失败 format=BC1 useAlpha\n");
        return false;
    }
    return true;
}

jbyteArray compressInternal(JNIEnv* env, jint format, jobject rgbaPixels,
                            jint width, jint height, jint mipLevels, jint quality,
                            jboolean useAlpha, jint threadCount) {
    if (rgbaPixels == nullptr) {
        fprintf(stderr, "[SSOptimizer] texcompress: rgbaPixels 为 null\n");
        return nullptr;
    }
    const auto* pixels = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgbaPixels));
    if (pixels == nullptr) {
        fprintf(stderr, "[SSOptimizer] texcompress: rgbaPixels 非 direct buffer\n");
        return nullptr;
    }
    const jlong capacity = env->GetDirectBufferCapacity(rgbaPixels);
    if (width < 1 || height < 1
            || capacity < static_cast<jlong>(width) * height * 4) {
        fprintf(stderr, "[SSOptimizer] texcompress: 缓冲容量不足 capacity=%lld w=%d h=%d\n",
                static_cast<long long>(capacity), width, height);
        return nullptr;
    }

    std::vector<uint8_t> container;
    try {
        if (!ssotex::compressContainer(format, pixels, width, height, mipLevels, quality,
                                       useAlpha == JNI_TRUE, container, threadCount)) {
            return nullptr; // core 内已记日志
        }
    } catch (...) {
        // C++ 异常不得越过 JNI 边界。
        fprintf(stderr, "[SSOptimizer] texcompress: 未捕获的 C++ 异常 format=%d %dx%d\n",
                format, width, height);
        return nullptr;
    }

    if (container.size() > static_cast<size_t>(INT32_MAX)) {
        fprintf(stderr, "[SSOptimizer] texcompress: 容器过大 %zu 字节\n", container.size());
        return nullptr;
    }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(container.size()));
    if (result == nullptr) {
        fprintf(stderr, "[SSOptimizer] texcompress: NewByteArray 失败（%zu 字节，JVM 已挂 OOM）\n",
                container.size());
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(container.size()),
                            reinterpret_cast<const jbyte*>(container.data()));
    return result;
}

}

extern "C" {

JNIEXPORT jint JNICALL
Java_github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_nativeTexcompressAbiVersion(
        JNIEnv*, jclass) {
    return static_cast<jint>(github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_NATIVE_ABI_VERSION);
}

JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_loading_texture_compress_NativeTextureCompressor_nativeIsSupported(
        JNIEnv*, jclass) {
    ssotex::initEncoders();
    return selfTest() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_github_kasuminova_ssoptimizer_common_loading_texture_compress_NativeTextureCompressor_nativeCompress(
        JNIEnv* env, jclass, jint format, jobject rgbaPixels,
        jint width, jint height, jint mipLevels, jint quality, jboolean useAlpha) {
    return compressInternal(env, format, rgbaPixels, width, height, mipLevels, quality, useAlpha, 1);
}

JNIEXPORT jbyteArray JNICALL
Java_github_kasuminova_ssoptimizer_common_loading_texture_compress_NativeTextureCompressor_nativeCompressParallel(
        JNIEnv* env, jclass, jint format, jobject rgbaPixels,
        jint width, jint height, jint mipLevels, jint quality, jboolean useAlpha, jint threadCount) {
    return compressInternal(env, format, rgbaPixels, width, height, mipLevels, quality, useAlpha, threadCount);
}

}
