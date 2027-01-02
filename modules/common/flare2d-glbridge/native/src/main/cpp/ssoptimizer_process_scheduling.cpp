#include "github_kasuminova_flare2d_bridge_opengl_state_NativeProcessScheduling.h"

#include <cstdint>
#include <cstdio>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

namespace {

constexpr DWORD kProcessPowerThrottlingInfoClass = 4;
constexpr ULONG kPowerThrottlingCurrentVersion = 1;
constexpr ULONG kPowerThrottlingExecutionSpeed = 0x1;

struct SsoPowerThrottlingState {
    ULONG version;
    ULONG controlMask;
    ULONG stateMask;
};

using GetProcessInformationFn = BOOL(WINAPI*)(HANDLE, DWORD, LPVOID, DWORD);

int countMaskBits(unsigned long long mask) {
    int count = 0;
    while (mask != 0ULL) {
        mask &= (mask - 1ULL);
        ++count;
    }
    return count;
}

const char* formatPriorityClass(DWORD priorityClass) {
    switch (priorityClass) {
        case IDLE_PRIORITY_CLASS:
            return "IDLE";
        case BELOW_NORMAL_PRIORITY_CLASS:
            return "BELOW_NORMAL";
        case NORMAL_PRIORITY_CLASS:
            return "NORMAL";
        case ABOVE_NORMAL_PRIORITY_CLASS:
            return "ABOVE_NORMAL";
        case HIGH_PRIORITY_CLASS:
            return "HIGH";
        case REALTIME_PRIORITY_CLASS:
            return "REALTIME";
        default:
            return "";
    }
}

const char* queryEcoQosStatus(HANDLE process) {
    HMODULE kernel32 = GetModuleHandleW(L"kernel32.dll");
    if (kernel32 == nullptr) {
        return "UNSUPPORTED";
    }
    auto fn = reinterpret_cast<GetProcessInformationFn>(
            GetProcAddress(kernel32, "GetProcessInformation"));
    if (fn == nullptr) {
        return "UNSUPPORTED";
    }
    SsoPowerThrottlingState state{};
    state.version = kPowerThrottlingCurrentVersion;
    if (!fn(process, kProcessPowerThrottlingInfoClass, &state, sizeof(state))) {
        return "UNSUPPORTED";
    }
    if ((state.controlMask & kPowerThrottlingExecutionSpeed) == 0UL) {
        return "DEFAULT";
    }
    return (state.stateMask & kPowerThrottlingExecutionSpeed) != 0UL ? "ENABLED" : "DISABLED";
}

bool setStringElement(JNIEnv* env, jobjectArray array, jsize index, const char* value) {
    jstring str = env->NewStringUTF(value != nullptr ? value : "");
    if (str == nullptr || env->ExceptionCheck()) {
        return false;
    }
    env->SetObjectArrayElement(array, index, str);
    env->DeleteLocalRef(str);
    return !env->ExceptionCheck();
}

}  // namespace
#endif

extern "C" {

JNIEXPORT jobjectArray JNICALL
Java_github_kasuminova_flare2d_bridge_opengl_state_NativeProcessScheduling_nativeQueryProcessScheduling(
        JNIEnv* env, jclass) {
#if defined(_WIN32)
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr || env->ExceptionCheck()) {
        return nullptr;
    }
    jobjectArray result = env->NewObjectArray(4, stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (result == nullptr || env->ExceptionCheck()) {
        return nullptr;
    }

    HANDLE process = GetCurrentProcess();
    char maskBuf[32] = "";
    char coresBuf[16] = "";
    DWORD_PTR procMask = 0;
    DWORD_PTR sysMask = 0;
    if (GetProcessAffinityMask(process, &procMask, &sysMask)) {
        unsigned long long rawMask = static_cast<unsigned long long>(procMask);
        std::snprintf(maskBuf, sizeof(maskBuf), "0x%llX", rawMask);
        std::snprintf(coresBuf, sizeof(coresBuf), "%d", countMaskBits(rawMask));
    }

    DWORD priorityClass = GetPriorityClass(process);
    const char* priorityStr = formatPriorityClass(priorityClass);
    const char* ecoQosStr = queryEcoQosStatus(process);

    if (!setStringElement(env, result, 0, maskBuf)
            || !setStringElement(env, result, 1, coresBuf)
            || !setStringElement(env, result, 2, priorityStr)
            || !setStringElement(env, result, 3, ecoQosStr)) {
        env->DeleteLocalRef(result);
        return nullptr;
    }
    return result;
#else
    (void)env;
    return nullptr;
#endif
}

JNIEXPORT jint JNICALL
Java_github_kasuminova_flare2d_bridge_opengl_state_NativeProcessScheduling_nativeQueryCurrentThreadPriority(
        JNIEnv*, jclass) {
#if defined(_WIN32)
    int priority = GetThreadPriority(GetCurrentThread());
    if (priority == THREAD_PRIORITY_ERROR_RETURN) {
        return INT32_MIN;
    }
    return static_cast<jint>(priority);
#else
    return INT32_MIN;
#endif
}

}
