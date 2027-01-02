package github.kasuminova.ssoptimizer.common.ime.fcitx5;

import org.jspecify.annotations.Nullable;

/**
 * Linux Fcitx5 D-Bus {@code ClientSideInputPanel} 原生 JNI 绑定入口，由 {@code libssoptimizer_ime.so} 实现。
 */
final class Fcitx5DbusNative {

    private Fcitx5DbusNative() {
    }

    static native boolean nativeIsSupported();

    static native long nativeConnect();

    static native void nativeDisconnect(long handle);

    static native void nativeFocusIn(long handle);

    static native void nativeFocusOut(long handle);

    static native void nativeReset(long handle);

    static native boolean nativeProcessKeyEvent(long handle, int keyval, int keycode, int state,
                                                boolean isRelease, int timeMs);

    static native void nativePollEvents(long handle);

    static native void nativeSelectCandidate(long handle, int index);

    static native void nativePrevPage(long handle);

    static native void nativeNextPage(long handle);

    static native @Nullable String nativePollCommittedText(long handle);

    /**
     * 读取当前最新的输入法面板快照数组。
     *
     * <p>编码格式固定为：
     * {@code [0]=preedit, [1]=preeditCursor, [2]=auxUp, [3]=auxDown, [4]=selectedIndex,
     * [5]=vertical("1"/"0"), [6]=hasPrev("1"/"0"), [7]=hasNext("1"/"0"), [8+2*i]=label, [9+2*i]=text}。</p>
     */
    static native @Nullable String @Nullable [] nativeSnapshotState(long handle);

    static native @Nullable String nativeLastError();

}
