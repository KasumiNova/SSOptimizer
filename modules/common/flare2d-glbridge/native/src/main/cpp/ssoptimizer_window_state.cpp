#include "github_kasuminova_flare2d_bridge_opengl_state_NativeWindowState.h"

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

extern "C" {

JNIEXPORT jboolean JNICALL
Java_github_kasuminova_flare2d_bridge_opengl_state_NativeWindowState_nativeIsCurrentWindowMinimized(
        JNIEnv*, jclass) {
#if defined(_WIN32)
    HDC hdc = wglGetCurrentDC();
    if (hdc == nullptr) {
        return JNI_FALSE;
    }
    HWND hwnd = WindowFromDC(hdc);
    if (hwnd == nullptr || !IsWindow(hwnd)) {
        return JNI_FALSE;
    }
    if (IsIconic(hwnd) || !IsWindowVisible(hwnd)) {
        return JNI_TRUE;
    }
    RECT rect{};
    if (GetClientRect(hwnd, &rect)) {
        if ((rect.right - rect.left) <= 0 || (rect.bottom - rect.top) <= 0) {
            return JNI_TRUE;
        }
    }
    return JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

}
