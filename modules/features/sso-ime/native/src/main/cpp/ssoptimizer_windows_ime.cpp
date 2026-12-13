#include "github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative.h"
#include "github_kasuminova_ssoptimizer_common_runtime_NativeRuntime.h"

#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <imm.h>
#define SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE 1
#else
#define SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE 0
#endif

namespace {

constexpr const char* WINDOWS_IME_UNAVAILABLE = "Windows IMM32 backend is unavailable on non-Windows hosts";

#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
thread_local std::string g_last_error;
thread_local bool g_in_spot_update = false;
constexpr wchar_t WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY[] = L"SSOptimizer.WindowsImmOriginalWndProc";
constexpr int MAX_SYNC_DRAIN_PASSES = 4;

struct ScopedSpotUpdateGuard {
    bool active = false;

    ScopedSpotUpdateGuard() {
        if (!g_in_spot_update) {
            g_in_spot_update = true;
            active = true;
        }
    }

    ~ScopedSpotUpdateGuard() {
        if (active) {
            g_in_spot_update = false;
        }
    }
};

struct WindowsImmContext {
    jlong                   handle = 0;
    HWND                    hwnd = nullptr;
    DWORD                   ownerThreadId = 0;
    bool                    focused = false;
    bool                    composing = false;
    bool                    hasSpot = false;
    int                     spotX = 0;
    int                     spotY = 0;
    int                     spotHeight = 0;
    bool                    pendingOpenStatus = false;
    bool                    desiredOpenStatus = false;
    bool                    pendingSpotUpdate = false;
    bool                    syncMessagePosted = false;
    std::deque<std::string> committedTexts;
    std::string             preeditText;
    std::string             lastError;
    mutable std::mutex      mutex;
};

std::mutex g_registry_mutex;
jlong g_next_handle = 1;
std::unordered_map<jlong, std::shared_ptr<WindowsImmContext>> g_handle_contexts;
std::unordered_map<HWND, std::shared_ptr<WindowsImmContext>> g_hwnd_contexts;

UINT syncMessageId() {
    static const UINT id = RegisterWindowMessageW(L"SSOptimizer.WindowsImmSync");
    return id;
}

UINT detachMessageId() {
    static const UINT id = RegisterWindowMessageW(L"SSOptimizer.WindowsImmDetach");
    return id;
}

void setLastError(const std::string& value) {
    g_last_error = value;
}

void clearLastError() {
    g_last_error.clear();
}

void setContextError(WindowsImmContext* context,
                     const std::string& value) {
    if (context != nullptr) {
        std::lock_guard<std::mutex> lock(context->mutex);
        context->lastError = value;
    }
    setLastError(value);
}

void clearContextError(WindowsImmContext* context) {
    if (context != nullptr) {
        std::lock_guard<std::mutex> lock(context->mutex);
        context->lastError.clear();
    }
    clearLastError();
}

std::shared_ptr<WindowsImmContext> findContextByHandle(const jlong handle) {
    if (handle <= 0) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    const auto it = g_handle_contexts.find(handle);
    return it != g_handle_contexts.end() ? it->second : nullptr;
}

std::shared_ptr<WindowsImmContext> findContextByHwnd(HWND hwnd) {
    if (hwnd == nullptr) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_registry_mutex);
    const auto it = g_hwnd_contexts.find(hwnd);
    return it != g_hwnd_contexts.end() ? it->second : nullptr;
}

std::string utf8FromWide(const std::wstring& text) {
    if (text.empty()) {
        return "";
    }

    const int required = WideCharToMultiByte(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), nullptr, 0, nullptr, nullptr);
    if (required <= 0) {
        return "";
    }

    std::string result(static_cast<size_t>(required), '\0');
    WideCharToMultiByte(CP_UTF8, 0, text.data(), static_cast<int>(text.size()), result.data(), required, nullptr, nullptr);
    return result;
}

std::string readCompositionStringUtf8(HWND hwnd,
                                      const DWORD index,
                                      WindowsImmContext* context) {
    HIMC himc = ImmGetContext(hwnd);
    if (himc == nullptr) {
        setContextError(context, "ImmGetContext returned null");
        return "";
    }

    const LONG byteCount = ImmGetCompositionStringW(himc, index, nullptr, 0);
    if (byteCount == IMM_ERROR_NODATA || byteCount == 0) {
        ImmReleaseContext(hwnd, himc);
        return "";
    }
    if (byteCount < 0) {
        ImmReleaseContext(hwnd, himc);
        setContextError(context, "ImmGetCompositionStringW failed");
        return "";
    }

    std::vector<wchar_t> buffer(static_cast<size_t>(byteCount / sizeof(wchar_t)) + 1, L'\0');
    const LONG copied = ImmGetCompositionStringW(himc, index, buffer.data(), byteCount);
    ImmReleaseContext(hwnd, himc);
    if (copied < 0) {
        setContextError(context, "ImmGetCompositionStringW failed");
        return "";
    }

    return utf8FromWide(std::wstring(buffer.data(), static_cast<size_t>(copied / sizeof(wchar_t))));
}

void setImmOpenStatusOnOwnerThread(WindowsImmContext* context,
                                   const bool open) {
    if (context == nullptr || context->hwnd == nullptr || !IsWindow(context->hwnd)) {
        return;
    }

    HIMC himc = ImmGetContext(context->hwnd);
    if (himc == nullptr) {
        setContextError(context, "ImmGetContext returned null");
        return;
    }

    ImmSetOpenStatus(himc, open ? TRUE : FALSE);
    ImmReleaseContext(context->hwnd, himc);
}

void updateImmSpotOnOwnerThread(WindowsImmContext* context) {
    if (context == nullptr || context->hwnd == nullptr || !IsWindow(context->hwnd)) {
        return;
    }

    ScopedSpotUpdateGuard guard;
    if (!guard.active) {
        return;
    }

    bool focused = false;
    bool hasSpot = false;
    int spotX = 0;
    int spotY = 0;
    int spotHeight = 0;
    {
        std::lock_guard<std::mutex> lock(context->mutex);
        focused = context->focused;
        hasSpot = context->hasSpot;
        spotX = context->spotX;
        spotY = context->spotY;
        spotHeight = context->spotHeight;
    }
    if (!focused || !hasSpot) {
        return;
    }

    RECT clientRect = {};
    if (GetClientRect(context->hwnd, &clientRect)) {
        const int clientWidth = static_cast<int>(clientRect.right - clientRect.left);
        const int clientHeight = static_cast<int>(clientRect.bottom - clientRect.top);
        if (clientWidth > 0 && clientHeight > 0) {
            spotHeight = std::clamp(spotHeight > 0 ? spotHeight : 1, 1, clientHeight);
            spotX = std::clamp(spotX, 0, std::max(0, clientWidth - 1));
            spotY = std::clamp(spotY, 0, std::max(0, clientHeight - spotHeight));
        }
    }

    HIMC himc = ImmGetContext(context->hwnd);
    if (himc == nullptr) {
        setContextError(context, "ImmGetContext returned null");
        return;
    }

    COMPOSITIONFORM composition = {};
    composition.dwStyle = CFS_POINT;
    composition.ptCurrentPos.x = spotX;
    composition.ptCurrentPos.y = spotY;
    ImmSetCompositionWindow(himc, &composition);

    const int excludeHeight = spotHeight > 0 ? spotHeight : 1;
    CANDIDATEFORM candidate = {};
    candidate.dwIndex = 0;
    candidate.dwStyle = CFS_EXCLUDE;
    candidate.ptCurrentPos.x = spotX;
    candidate.ptCurrentPos.y = spotY;
    candidate.rcArea.left = spotX;
    candidate.rcArea.top = spotY;
    candidate.rcArea.right = spotX + 1;
    candidate.rcArea.bottom = spotY + excludeHeight;
    if (!ImmSetCandidateWindow(himc, &candidate)) {
        CANDIDATEFORM fallbackCandidate = {};
        fallbackCandidate.dwIndex = 0;
        fallbackCandidate.dwStyle = CFS_CANDIDATEPOS;
        fallbackCandidate.ptCurrentPos.x = spotX;
        fallbackCandidate.ptCurrentPos.y = spotY + excludeHeight;
        ImmSetCandidateWindow(himc, &fallbackCandidate);
    }

    ImmReleaseContext(context->hwnd, himc);
    clearContextError(context);
}

void applyPendingImmStateOnOwnerThread(WindowsImmContext* context,
                                       const bool forceSpot = false) {
    if (context == nullptr || context->hwnd == nullptr || !IsWindow(context->hwnd)) {
        return;
    }

    // 处于 IMM spot 更新重入期时保留 pendingSpotUpdate，避免吞掉并发到达的新坐标。
    if (g_in_spot_update) {
        bool applyOpen = false;
        bool openStatus = false;
        {
            std::lock_guard<std::mutex> lock(context->mutex);
            if (context->pendingOpenStatus) {
                applyOpen = true;
                openStatus = context->desiredOpenStatus;
                context->pendingOpenStatus = false;
            }
        }
        if (applyOpen) {
            setImmOpenStatusOnOwnerThread(context, openStatus);
        }
        return;
    }

    bool remainingForceSpot = forceSpot;
    for (int pass = 0; pass < MAX_SYNC_DRAIN_PASSES; pass++) {
        bool applyOpen = false;
        bool openStatus = false;
        bool applySpot = false;
        {
            std::lock_guard<std::mutex> lock(context->mutex);
            if (context->pendingOpenStatus) {
                applyOpen = true;
                openStatus = context->desiredOpenStatus;
                context->pendingOpenStatus = false;
            }
            if (context->pendingSpotUpdate || remainingForceSpot) {
                applySpot = context->focused && context->hasSpot;
                context->pendingSpotUpdate = false;
            }
            if (!applyOpen && !applySpot) {
                context->syncMessagePosted = false;
                break;
            }
            if (!context->pendingOpenStatus && !context->pendingSpotUpdate) {
                context->syncMessagePosted = false;
            }
        }
        remainingForceSpot = false;

        if (applyOpen) {
            setImmOpenStatusOnOwnerThread(context, openStatus);
        }
        if (applySpot) {
            updateImmSpotOnOwnerThread(context);
        }
    }

    // 若达到单次排空上限时仍有新到达的待处理状态，补发一条同步消息继续收敛。
    std::lock_guard<std::mutex> lock(context->mutex);
    if ((context->pendingOpenStatus || (context->pendingSpotUpdate && context->focused && context->hasSpot))
            && !context->syncMessagePosted) {
        const UINT syncMsg = syncMessageId();
        if (syncMsg != 0 && PostMessageW(context->hwnd, syncMsg, 0, 0)) {
            context->syncMessagePosted = true;
        }
    }
}

void requestImmSync(WindowsImmContext* context) {
    if (context == nullptr || context->hwnd == nullptr || !IsWindow(context->hwnd)) {
        return;
    }

    if (GetCurrentThreadId() == context->ownerThreadId) {
        applyPendingImmStateOnOwnerThread(context);
        return;
    }

    // IMM32/TSF 要求在 HWND 所属线程操作 HIMC，跨线程时封送到窗口消息循环执行。
    std::lock_guard<std::mutex> lock(context->mutex);
    if (context->syncMessagePosted) {
        return;
    }
    const UINT syncMsg = syncMessageId();
    if (syncMsg != 0 && PostMessageW(context->hwnd, syncMsg, 0, 0)) {
        context->syncMessagePosted = true;
    } else {
        context->lastError = "PostMessageW for IME sync failed";
        setLastError(context->lastError);
    }
}

void handleImmComposition(WindowsImmContext* context,
                          const LPARAM lParam) {
    if (context == nullptr || context->hwnd == nullptr) {
        return;
    }

    std::string resultText;
    std::string preeditText;
    const bool hasResult = (lParam & GCS_RESULTSTR) != 0;
    const bool hasPreedit = (lParam & GCS_COMPSTR) != 0;

    if (hasResult) {
        resultText = readCompositionStringUtf8(context->hwnd, GCS_RESULTSTR, context);
    }
    if (hasPreedit) {
        preeditText = readCompositionStringUtf8(context->hwnd, GCS_COMPSTR, context);
    }

    std::lock_guard<std::mutex> lock(context->mutex);
    if (!resultText.empty()) {
        context->committedTexts.push_back(resultText);
    }
    if (hasPreedit) {
        context->preeditText = preeditText;
        context->composing = !preeditText.empty();
    } else if (hasResult) {
        context->preeditText.clear();
        context->composing = false;
    }
    context->lastError.clear();
    clearLastError();
}

LRESULT CALLBACK imeWindowProc(HWND hwnd,
                               UINT message,
                               WPARAM wParam,
                               LPARAM lParam);

void tryRemoveSubclassOnOwnerThread(HWND hwnd) {
    if (hwnd == nullptr || !IsWindow(hwnd)) {
        return;
    }
    const auto originalWndProc = reinterpret_cast<WNDPROC>(GetPropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY));
    if (originalWndProc == nullptr) {
        return;
    }
    // 仅当自身仍位于子类链顶部时才恢复原 WndProc，避免覆盖第三方覆盖层钩子。
    const LONG_PTR currentProc = GetWindowLongPtrW(hwnd, GWLP_WNDPROC);
    if (currentProc == reinterpret_cast<LONG_PTR>(&imeWindowProc)) {
        SetWindowLongPtrW(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(originalWndProc));
        RemovePropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY);
    }
}

LRESULT CALLBACK imeWindowProc(HWND hwnd,
                               UINT message,
                               WPARAM wParam,
                               LPARAM lParam) {
    auto originalWndProc = reinterpret_cast<WNDPROC>(GetPropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY));
    const std::shared_ptr<WindowsImmContext> context = findContextByHwnd(hwnd);

    const UINT detachMsg = detachMessageId();
    if (detachMsg != 0 && message == detachMsg) {
        if (findContextByHwnd(hwnd) == nullptr) {
            tryRemoveSubclassOnOwnerThread(hwnd);
        }
        return 0;
    }

    const UINT syncMsg = syncMessageId();
    if (syncMsg != 0 && message == syncMsg) {
        if (context != nullptr) {
            applyPendingImmStateOnOwnerThread(context.get());
        }
        return 0;
    }

    switch (message) {
        case WM_IME_SETCONTEXT:
            if (context != nullptr && wParam != 0) {
                applyPendingImmStateOnOwnerThread(context.get(), true);
            }
            break;
        case WM_IME_STARTCOMPOSITION:
            if (context != nullptr) {
                {
                    std::lock_guard<std::mutex> lock(context->mutex);
                    context->composing = true;
                    context->preeditText.clear();
                }
                applyPendingImmStateOnOwnerThread(context.get(), true);
            }
            break;
        case WM_IME_COMPOSITION:
            if (context != nullptr) {
                handleImmComposition(context.get(), lParam);
                applyPendingImmStateOnOwnerThread(context.get(), true);
            }
            break;
        case WM_IME_NOTIFY:
            if (context != nullptr && (wParam == IMN_OPENCANDIDATE || wParam == IMN_CHANGECANDIDATE)) {
                applyPendingImmStateOnOwnerThread(context.get(), true);
            }
            break;
        case WM_IME_ENDCOMPOSITION:
            if (context != nullptr) {
                std::lock_guard<std::mutex> lock(context->mutex);
                context->composing = false;
                context->preeditText.clear();
            }
            break;
        case WM_NCDESTROY:
            {
                std::lock_guard<std::mutex> lock(g_registry_mutex);
                const auto it = g_hwnd_contexts.find(hwnd);
                if (it != g_hwnd_contexts.end()) {
                    g_handle_contexts.erase(it->second->handle);
                    g_hwnd_contexts.erase(it);
                }
            }
            tryRemoveSubclassOnOwnerThread(hwnd);
            break;
        default:
            break;
    }

    if (originalWndProc != nullptr && originalWndProc != &imeWindowProc) {
        return CallWindowProcW(originalWndProc, hwnd, message, wParam, lParam);
    }
    return DefWindowProcW(hwnd, message, wParam, lParam);
}

bool ensureSubclassInstalledOnOwnerThread(HWND hwnd,
                                          std::string& errorOut) {
    if (hwnd == nullptr || !IsWindow(hwnd)) {
        errorOut = "Invalid HWND";
        return false;
    }
    if (GetPropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY) != nullptr) {
        return true;
    }

    ::SetLastError(0);
    const LONG_PTR currentProc = GetWindowLongPtrW(hwnd, GWLP_WNDPROC);
    const DWORD queryError = ::GetLastError();
    if (currentProc == 0 && queryError != 0) {
        errorOut = "GetWindowLongPtrW failed";
        return false;
    }
    if (currentProc == reinterpret_cast<LONG_PTR>(&imeWindowProc)) {
        errorOut = "Window already subclassed without original WndProc";
        return false;
    }
    if (!SetPropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY, reinterpret_cast<HANDLE>(currentProc))) {
        errorOut = "SetPropW failed";
        return false;
    }

    ::SetLastError(0);
    const LONG_PTR previous = SetWindowLongPtrW(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(&imeWindowProc));
    const DWORD setError = ::GetLastError();
    if (previous == 0 && setError != 0) {
        RemovePropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY);
        errorOut = "SetWindowLongPtrW failed";
        return false;
    }
    if (previous != currentProc) {
        SetPropW(hwnd, WINDOWS_IME_ORIGINAL_WNDPROC_PROPERTY, reinterpret_cast<HANDLE>(previous));
    }
    return true;
}

std::string describeContext(const WindowsImmContext* context) {
    if (context == nullptr) {
        return "imm32:null-context";
    }
    std::lock_guard<std::mutex> lock(context->mutex);
    return "hwnd=0x" + std::to_string(static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(context->hwnd)))
            + " ownerThread=" + std::to_string(static_cast<unsigned long>(context->ownerThreadId))
            + " focused=" + (context->focused ? "true" : "false")
            + " composing=" + (context->composing ? "true" : "false")
            + " hasSpot=" + (context->hasSpot ? "true" : "false")
            + " pendingCommits=" + std::to_string(context->committedTexts.size())
            + " spot=" + std::to_string(context->spotX) + "," + std::to_string(context->spotY)
            + "," + std::to_string(context->spotHeight);
}
#endif

jstring newString(JNIEnv* env,
                  const char* value) {
    return env->NewStringUTF(value != nullptr ? value : "");
}

} // namespace

#if defined(_WIN32)
extern "C" JNIEXPORT jint JNICALL
Java_github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_nativeImeAbiVersion(JNIEnv*, jclass) {
    return static_cast<jint>(github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_NATIVE_ABI_VERSION);
}
#endif

extern "C" JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeIsSupported(JNIEnv* env,
                                                                                       jclass clazz) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeLastErrorMessage(JNIEnv* env,
                                                                                            jclass clazz) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    return newString(env, g_last_error.empty() ? "" : g_last_error.c_str());
#else
    return newString(env, WINDOWS_IME_UNAVAILABLE);
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeDebugSummary(JNIEnv* env,
                                                                                         jclass clazz,
                                                                                         jlong handle) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    const std::string summary = describeContext(context.get());
    return newString(env, summary.c_str());
#else
    (void) handle;
    return newString(env, "imm32:unavailable");
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeCreateContext(JNIEnv* env,
                                                                                          jclass clazz,
                                                                                          jlong display,
                                                                                          jlong window) {
    (void) env;
    (void) clazz;
    (void) display;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const auto hwnd = reinterpret_cast<HWND>(static_cast<std::uintptr_t>(window));
    clearLastError();
    if (hwnd == nullptr || !IsWindow(hwnd)) {
        setLastError("Invalid HWND");
        return 0;
    }
    const DWORD ownerThreadId = GetWindowThreadProcessId(hwnd, nullptr);
    if (ownerThreadId == 0) {
        setLastError("GetWindowThreadProcessId returned 0");
        return 0;
    }
    if (GetCurrentThreadId() != ownerThreadId) {
        setLastError("nativeCreateContext must run on HWND owner thread");
        return 0;
    }
    (void) syncMessageId();
    (void) detachMessageId();

    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        if (g_hwnd_contexts.find(hwnd) != g_hwnd_contexts.end()) {
            setLastError("Windows IMM context already attached");
            return 0;
        }
    }

    std::string subclassError;
    if (!ensureSubclassInstalledOnOwnerThread(hwnd, subclassError)) {
        setLastError(subclassError);
        return 0;
    }

    auto context = std::make_shared<WindowsImmContext>();
    context->hwnd = hwnd;
    context->ownerThreadId = ownerThreadId;

    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        if (g_hwnd_contexts.find(hwnd) != g_hwnd_contexts.end()) {
            setLastError("Windows IMM context already attached");
            return 0;
        }
        const jlong handle = g_next_handle++;
        context->handle = handle;
        g_handle_contexts.emplace(handle, context);
        g_hwnd_contexts.emplace(hwnd, context);
    }

    clearContextError(context.get());
    return context->handle;
#else
    (void) window;
    return 0;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeDestroyContext(JNIEnv* env,
                                                                                           jclass clazz,
                                                                                           jlong handle) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    std::shared_ptr<WindowsImmContext> removed;
    {
        std::lock_guard<std::mutex> lock(g_registry_mutex);
        const auto it = g_handle_contexts.find(handle);
        if (it == g_handle_contexts.end()) {
            return;
        }
        removed = it->second;
        g_handle_contexts.erase(it);
        const auto hwndIt = g_hwnd_contexts.find(removed->hwnd);
        if (hwndIt != g_hwnd_contexts.end() && hwndIt->second == removed) {
            g_hwnd_contexts.erase(hwndIt);
        }
    }

    if (removed->hwnd != nullptr && IsWindow(removed->hwnd)) {
        if (GetCurrentThreadId() == removed->ownerThreadId) {
            tryRemoveSubclassOnOwnerThread(removed->hwnd);
        } else {
            const UINT detachMsg = detachMessageId();
            if (detachMsg != 0) {
                DWORD_PTR result = 0;
                SendMessageTimeoutW(removed->hwnd, detachMsg, 0, 0, SMTO_ABORTIFHUNG, 500, &result);
            }
        }
    }
#else
    (void) handle;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeFocusIn(JNIEnv* env,
                                                                                    jclass clazz,
                                                                                    jlong handle) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    if (context != nullptr) {
        {
            std::lock_guard<std::mutex> lock(context->mutex);
            context->focused = true;
            context->desiredOpenStatus = true;
            context->pendingOpenStatus = true;
            if (context->hasSpot) {
                context->pendingSpotUpdate = true;
            }
        }
        requestImmSync(context.get());
    }
#else
    (void) handle;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeFocusOut(JNIEnv* env,
                                                                                     jclass clazz,
                                                                                     jlong handle) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    if (context != nullptr) {
        {
            std::lock_guard<std::mutex> lock(context->mutex);
            context->focused = false;
            context->composing = false;
            context->preeditText.clear();
            context->lastError.clear();
            context->desiredOpenStatus = false;
            context->pendingOpenStatus = true;
            context->pendingSpotUpdate = false;
        }
        clearLastError();
        requestImmSync(context.get());
    }
#else
    (void) handle;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeUpdateSpot(JNIEnv* env,
                                                                                       jclass clazz,
                                                                                       jlong handle,
                                                                                       jint x,
                                                                                       jint y,
                                                                                       jint height) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    if (context != nullptr) {
        bool shouldSync = false;
        {
            std::lock_guard<std::mutex> lock(context->mutex);
            context->spotX = x;
            context->spotY = y;
            context->spotHeight = height;
            context->hasSpot = true;
            if (context->focused) {
                context->pendingSpotUpdate = true;
                shouldSync = true;
            }
        }
        if (shouldSync) {
            requestImmSync(context.get());
        }
    }
#else
    (void) handle;
    (void) x;
    (void) y;
    (void) height;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativePollCommittedText(JNIEnv* env,
                                                                                              jclass clazz,
                                                                                              jlong handle) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    if (context == nullptr) {
        return nullptr;
    }

    std::string value;
    {
        std::lock_guard<std::mutex> lock(context->mutex);
        if (context->committedTexts.empty()) {
            return nullptr;
        }
        value = context->committedTexts.front();
        context->committedTexts.pop_front();
    }
    return newString(env, value.c_str());
#else
    (void) env;
    (void) handle;
    return nullptr;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeCurrentPreeditText(JNIEnv* env,
                                                                                               jclass clazz,
                                                                                               jlong handle) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    if (context == nullptr) {
        return newString(env, "");
    }

    std::string value;
    {
        std::lock_guard<std::mutex> lock(context->mutex);
        value = context->preeditText;
    }
    return newString(env, value.c_str());
#else
    (void) handle;
    return newString(env, "");
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_ime_windows_WindowsImmNative_nativeIsComposing(JNIEnv* env,
                                                                                        jclass clazz,
                                                                                        jlong handle) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_WINDOWS_IME_AVAILABLE
    const std::shared_ptr<WindowsImmContext> context = findContextByHandle(handle);
    if (context == nullptr) {
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(context->mutex);
    return context->composing ? JNI_TRUE : JNI_FALSE;
#else
    (void) handle;
    return JNI_FALSE;
#endif
}
