package github.kasuminova.ssoptimizer.common.ime.fcitx5;

import github.kasuminova.ssoptimizer.common.ime.core.ImeBackend;
import github.kasuminova.ssoptimizer.common.ime.core.ImeCaretRect;
import github.kasuminova.ssoptimizer.common.ime.core.ImeDiagnostics;
import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Linux Fcitx5 D-Bus（{@code ClientSideInputPanel}）输入法后端。
 *
 * <p>直接通过私有 D-Bus 会话与 {@code org.fcitx.Fcitx5} 交互，请求客户端自绘候选面板能力，
 * 绕开 Wayland 全屏图层对系统输入法弹窗的遮挡，并向游戏内 Starsector 风格候选框提供实时候选词、
 * 辅助栏、翻页状态与点选能力。</p>
 */
public final class Fcitx5DbusImeBackend implements ImeBackend {

    private static final Logger LOGGER = Logger.getLogger(Fcitx5DbusImeBackend.class);

    private final Supplier<@Nullable WindowPlatformBridge> bridgeSupplier;

    private final Object nativeLock = new Object();

    private final AtomicBoolean shutdownHookRegistered = new AtomicBoolean();

    private volatile long    handle;
    private volatile boolean unavailable;
    private volatile boolean focused;

    private volatile ImeCandidateState cachedState = ImeCandidateState.EMPTY;

    public Fcitx5DbusImeBackend() {
        this(WindowPlatformBridges::currentOrNull);
    }

    public Fcitx5DbusImeBackend(final Supplier<@Nullable WindowPlatformBridge> bridgeSupplier) {
        this.bridgeSupplier = Objects.requireNonNull(bridgeSupplier, "bridgeSupplier");
    }

    @Override
    public boolean isAvailable() {
        if (unavailable || !isLinux() || bridgeSupplier.get() == null) {
            return false;
        }
        return ensureConnected();
    }

    @Override
    public void detach() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge != null) {
            bridge.setKeyEventFilter(null);
            bridge.setExternalImeActive(false);
        }
        synchronized (nativeLock) {
            if (handle != 0L) {
                Fcitx5DbusNative.nativeDisconnect(handle);
                handle = 0L;
            }
            focused = false;
            cachedState = ImeCandidateState.EMPTY;
        }
    }

    @Override
    public void focusIn() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge == null || !ensureConnected()) {
            ImeDiagnostics.logLifecycle("fcitx5-focus-in-skipped", this, 0L, "reason=unavailable");
            return;
        }
        bindToBridge(bridge);
        synchronized (nativeLock) {
            if (handle == 0L) {
                return;
            }
            focused = true;
            Fcitx5DbusNative.nativeFocusIn(handle);
            Fcitx5DbusNative.nativePollEvents(handle);
            refreshSnapshotLocked();
        }
        bridge.setTextInputEnabled(true);
        ImeDiagnostics.logLifecycle("fcitx5-enabled", this, handle, "reason=focus-gained");
    }

    @Override
    public void focusOut() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge != null) {
            bridge.setTextInputEnabled(false);
        }
        synchronized (nativeLock) {
            focused = false;
            if (handle != 0L) {
                Fcitx5DbusNative.nativeReset(handle);
                Fcitx5DbusNative.nativeFocusOut(handle);
                Fcitx5DbusNative.nativePollEvents(handle);
            }
            cachedState = ImeCandidateState.EMPTY;
        }
        ImeDiagnostics.logLifecycle("fcitx5-disabled", this, handle, "reason=focus-lost");
    }

    @Override
    public void updateSpot(final ImeCaretRect rect) {
        // 客户端自绘候选框直接使用游戏 UI 坐标系锚定光标，无需向系统发送外部弹窗坐标。
    }

    @Override
    public void pollEvents() {
        synchronized (nativeLock) {
            if (handle == 0L) {
                return;
            }
            Fcitx5DbusNative.nativePollEvents(handle);
            refreshSnapshotLocked();
        }
    }

    @Override
    public @Nullable String pollCommittedText() {
        synchronized (nativeLock) {
            if (handle == 0L) {
                return null;
            }
            Fcitx5DbusNative.nativePollEvents(handle);
            final String committed = Fcitx5DbusNative.nativePollCommittedText(handle);
            refreshSnapshotLocked();
            return committed;
        }
    }

    @Override
    public String currentPreeditText() {
        return cachedState.preedit();
    }

    @Override
    public boolean isComposing() {
        final ImeCandidateState state = cachedState;
        return !state.preedit().isEmpty() || state.hasCandidates();
    }

    @Override
    public ImeCandidateState currentCandidateState() {
        return cachedState;
    }

    @Override
    public void selectCandidate(final int index) {
        if (index < 0) {
            return;
        }
        synchronized (nativeLock) {
            if (handle == 0L || !focused) {
                return;
            }
            Fcitx5DbusNative.nativeSelectCandidate(handle, index);
            Fcitx5DbusNative.nativePollEvents(handle);
            refreshSnapshotLocked();
        }
    }

    @Override
    public void prevPage() {
        synchronized (nativeLock) {
            if (handle == 0L || !focused) {
                return;
            }
            Fcitx5DbusNative.nativePrevPage(handle);
            Fcitx5DbusNative.nativePollEvents(handle);
            refreshSnapshotLocked();
        }
    }

    @Override
    public void nextPage() {
        synchronized (nativeLock) {
            if (handle == 0L || !focused) {
                return;
            }
            Fcitx5DbusNative.nativeNextPage(handle);
            Fcitx5DbusNative.nativePollEvents(handle);
            refreshSnapshotLocked();
        }
    }

    private boolean handleSdlKeyEvent(final int sdlScancode, final int sdlKeycode, final int sdlMods,
                                      final boolean pressed, final boolean repeat, final long timestampMs) {
        if (!focused) {
            return false;
        }
        final int keySym = SdlToX11KeySym.toKeySym(sdlKeycode, sdlMods);
        if (keySym == 0) {
            return false;
        }
        final int fcitxState = SdlToX11KeySym.toFcitxKeyState(sdlMods, repeat);
        synchronized (nativeLock) {
            if (handle == 0L || !focused) {
                return false;
            }
            final boolean handled = Fcitx5DbusNative.nativeProcessKeyEvent(
                    handle,
                    keySym,
                    sdlScancode,
                    fcitxState,
                    !pressed,
                    (int) timestampMs
            );
            refreshSnapshotLocked();
            return handled;
        }
    }

    private boolean ensureConnected() {
        if (handle != 0L) {
            return true;
        }
        if (unavailable) {
            return false;
        }
        synchronized (nativeLock) {
            if (handle != 0L) {
                return true;
            }
            if (unavailable) {
                return false;
            }
            if (!NativeRuntime.loadModule("ime")) {
                LOGGER.warn("[SSOptimizer] 无法加载 native ime 模块，跳过 Fcitx5 D-Bus 输入法后端");
                unavailable = true;
                return false;
            }
            try {
                if (!Fcitx5DbusNative.nativeIsSupported()) {
                    LOGGER.info("[SSOptimizer] 当前环境未检测到 libdbus-1.so.3，跳过 Fcitx5 D-Bus 后端: "
                            + Fcitx5DbusNative.nativeLastError());
                    unavailable = true;
                    return false;
                }
                final long created = Fcitx5DbusNative.nativeConnect();
                if (created == 0L) {
                    LOGGER.info("[SSOptimizer] 未连接到 Fcitx5 D-Bus 会话，回退 SDL3 原生输入法: "
                            + Fcitx5DbusNative.nativeLastError());
                    unavailable = true;
                    return false;
                }
                handle = created;
                final WindowPlatformBridge bridge = bridgeSupplier.get();
                if (bridge != null) {
                    bindToBridge(bridge);
                }
                registerShutdownHook();
                LOGGER.info("[SSOptimizer] 已启用 Fcitx5 D-Bus 客户端自绘输入法后端（ClientSideInputPanel）");
                return true;
            } catch (UnsatisfiedLinkError e) {
                LOGGER.warn("[SSOptimizer] Fcitx5 D-Bus JNI 符号不可用，回退 SDL3 原生输入法", e);
                unavailable = true;
                return false;
            }
        }
    }

    private void bindToBridge(final WindowPlatformBridge bridge) {
        bridge.setExternalImeActive(true);
        bridge.setKeyEventFilter(this::handleSdlKeyEvent);
    }

    private void registerShutdownHook() {
        if (shutdownHookRegistered.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(this::detach, "SSOptimizer-Fcitx5-Shutdown"));
        }
    }

    private void refreshSnapshotLocked() {
        if (handle == 0L) {
            cachedState = ImeCandidateState.EMPTY;
            return;
        }
        final @Nullable String[] raw = Fcitx5DbusNative.nativeSnapshotState(handle);
        try {
            cachedState = Fcitx5SnapshotCodec.decode(raw);
        } catch (NumberFormatException e) {
            LOGGER.warn("[SSOptimizer] 解码 Fcitx5 候选框快照失败", e);
            cachedState = ImeCandidateState.EMPTY;
        }
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

}
