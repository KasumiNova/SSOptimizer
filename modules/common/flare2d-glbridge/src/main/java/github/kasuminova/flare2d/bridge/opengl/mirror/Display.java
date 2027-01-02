package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.draw.GluSphereMeshCache;
import github.kasuminova.flare2d.bridge.opengl.queue.GlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueueImpl;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.DisplayDrawable;
import github.kasuminova.flare2d.bridge.opengl.state.DisplayPresentationGuard;
import github.kasuminova.flare2d.bridge.opengl.state.NativeWindowState;
import github.kasuminova.flare2d.bridge.opengl.state.UniformLookup;
import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents;
import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.LWJGLException;
import org.lwjgl.opengl.DisplayMode;
import org.lwjgl.opengl.OpenGLException;
import org.lwjgl.opengl.PixelFormat;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * LWJGL 窗口由渲染线程创建。
 */
public final class Display {

    private static final Logger  LOGGER     = Logger.getLogger(Display.class);
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static final DisplayPresentationGuard PRESENTATION_GUARD = new DisplayPresentationGuard();

    private static @Nullable Object presentationContext;

    private static long    frameSequence;
    private static long    normalPresentationSequence;
    private static long    backBufferFrameSequence;
    private static boolean backBufferHasNormalFrame;
    private static boolean overlayPending;
    private static boolean overlayPresented;

    private Display() {
    }

    public static void install(RenderQueue renderQueue) {
        PRESENTATION_GUARD.reset();
        BridgeSupport.install(renderQueue);
    }

    public static void uninstall() {
        PRESENTATION_GUARD.reset();
        BridgeSupport.uninstall();
    }

    public static void create() throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            PRESENTATION_GUARD.reset();
            org.lwjgl.opengl.Display.create();
            BridgeSupport.onRenderThreadGlContextReady();
            BridgeSupport.probeDriverProfileOnRenderThread();
        });
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    public static void create(PixelFormat pixelFormat) throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            PRESENTATION_GUARD.reset();
            org.lwjgl.opengl.Display.create(pixelFormat);
            BridgeSupport.onRenderThreadGlContextReady();
            BridgeSupport.probeDriverProfileOnRenderThread();
        });
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    private static void fireFrameCaptureHook() {
        GlBridgeRuntime.fireFrameCapture();
    }

    public static void update() {
        update(true);
    }

    public static void update(boolean processMessages) {
        RenderQueue q = BridgeSupport.queue();
        BridgeSupport.closeLeakedOpenPrimitive("Display.update");
        BridgeSupport.flushVertexStream();
        final boolean syncBeforeSwap = PRESENTATION_GUARD.shouldSyncCurrentFrame();
        q.submit(new GlCommand() {

            @Override
            public void execute() {
                BridgeSupport.refillIdStashesIfLow();
                fireFrameCaptureHook();
                presentOnRenderThread(processMessages);
            }

            @Override
            public boolean subsumesPrecedingFlush() {
                return true;
            }

        });
        BridgeSupport.swapFramesAndSync();
        if ((syncBeforeSwap || PRESENTATION_GUARD.shouldSyncCurrentFrame()) && !q.isRenderThread()) {
            // 窗口从最小化恢复后的过渡期内等待本帧呈递完成再录制下一帧，防止 DWM 多缓冲表面竞态。
            q.awaitWindowRestoreSync();
        }
    }

    private static final FlareJfrEvents.FlarePresentEvent PRESENT_JFR_PROBE = new FlareJfrEvents.FlarePresentEvent();

    private static void presentOnRenderThread(final boolean processMessages) {
        resetPresentationIfContextChanged();
        final boolean recordPresent = PRESENT_JFR_PROBE.isEnabled();
        final FlareJfrEvents.FlarePresentEvent presentEvent = recordPresent ? new FlareJfrEvents.FlarePresentEvent() : null;
        final WindowPlatformBridge timingBridge = recordPresent ? WindowPlatformBridges.currentOrNull() : null;
        if (presentEvent != null) {
            if (timingBridge != null) {
                timingBridge.resetPresentTimingCounters();
            }
            presentEvent.submissionId = FlareTelemetryContext.activeReplaySubmissionId();
            presentEvent.begin();
        }
        String actionName = "UNCREATED";
        String outcomeName = "OK";
        try {
            if (!org.lwjgl.opengl.Display.isCreated()) {
                org.lwjgl.opengl.Display.update(processMessages);
                onPresentation(false);
                return;
            }

            final DisplayPresentationGuard.PresentAction action = PRESENTATION_GUARD.beforePresent(isWindowPresentableOnRenderThread());
            actionName = action.name();
            switch (action) {
                case SKIP_MINIMIZED -> {
                    // 消费可能因 WM_PAINT 置起的脏标志，避免最小化期间触发 SwapBuffers。
                    org.lwjgl.opengl.Display.isDirty();
                    flushIfCurrent();
                    if (processMessages) {
                        org.lwjgl.opengl.Display.processMessages();
                        if (PRESENTATION_GUARD.onMessagesProcessed(isWindowPresentableOnRenderThread())) {
                            rebindRestoredSurface();
                        }
                    }
                    onPresentation(false);
                }
                case SKIP_AND_REBIND -> {
                    // 本帧在表面恢复重绑之前绘制，跳过该过渡帧呈递并立即重绑上下文表面。
                    org.lwjgl.opengl.Display.isDirty();
                    rebindRestoredSurface();
                    if (processMessages) {
                        org.lwjgl.opengl.Display.processMessages();
                        PRESENTATION_GUARD.onMessagesProcessed(isWindowPresentableOnRenderThread());
                    }
                    onPresentation(false);
                }
                case PRESENT_SYNC -> {
                    updateDisplayAccountingVsyncIdle(processMessages);
                    finishIfCurrent();
                    if (processMessages
                            && PRESENTATION_GUARD.onMessagesProcessed(isWindowPresentableOnRenderThread())) {
                        rebindRestoredSurface();
                    }
                    onPresentation(true);
                }
                case PRESENT_NORMAL -> {
                    updateDisplayAccountingVsyncIdle(processMessages);
                    if (processMessages
                            && PRESENTATION_GUARD.onMessagesProcessed(isWindowPresentableOnRenderThread())) {
                        rebindRestoredSurface();
                    }
                    onPresentation(true);
                }
            }
        } catch (final RuntimeException | Error failure) {
            outcomeName = "FAILED";
            throw failure;
        } finally {
            if (presentEvent != null) {
                presentEvent.action = actionName;
                presentEvent.outcome = outcomeName;
                presentEvent.swapBuffersNs = timingBridge != null ? timingBridge.lastSwapBuffersNanos() : -1L;
                presentEvent.pumpEventsNs = timingBridge != null ? timingBridge.lastPumpEventsNanos() : -1L;
                presentEvent.end();
                if (presentEvent.shouldCommit()) {
                    presentEvent.commit();
                }
            }
        }
    }

    private static void updateDisplayAccountingVsyncIdle(final boolean processMessages) {
        if (!GlBridgeRuntime.isHardwareVsyncActive()) {
            org.lwjgl.opengl.Display.update(processMessages);
            return;
        }
        final RenderQueue queue = BridgeSupport.queue();
        if (!(queue instanceof RenderQueueImpl impl)) {
            org.lwjgl.opengl.Display.update(processMessages);
            return;
        }
        impl.beginPresentIdleOnRenderThread();
        try {
            org.lwjgl.opengl.Display.update(processMessages);
        } finally {
            impl.endPresentIdleOnRenderThread();
        }
    }

    private static boolean isWindowPresentableOnRenderThread() {
        return org.lwjgl.opengl.Display.isVisible() && !NativeWindowState.isCurrentWindowMinimized();
    }

    private static boolean isDisplayContextCurrent() {
        try {
            return org.lwjgl.opengl.Display.isCreated() && org.lwjgl.opengl.Display.isCurrent();
        } catch (LWJGLException e) {
            LOGGER.warn("[SSOptimizer] 查询 Display 上下文绑定状态失败", e);
            return false;
        }
    }

    private static void flushIfCurrent() {
        if (isDisplayContextCurrent()) {
            org.lwjgl.opengl.GL11.glFlush();
        }
    }

    private static void finishIfCurrent() {
        if (isDisplayContextCurrent()) {
            org.lwjgl.opengl.GL11.glFinish();
        }
    }

    private static void rebindRestoredSurface() {
        if (!isDisplayContextCurrent()) {
            return;
        }
        org.lwjgl.opengl.GL11.glFinish();
        if (!IS_WINDOWS) {
            return;
        }
        try {
            org.lwjgl.opengl.Display.makeCurrent();
        } catch (LWJGLException e) {
            LOGGER.warn("[SSOptimizer] 窗口从最小化恢复后重绑 OpenGL 上下文失败", e);
        }
    }

    public record SaveOverlayCapture(
            long sequence,
            boolean readFromBackBuffer
    ) {

        public static final SaveOverlayCapture NONE = new SaveOverlayCapture(0L, false);

    }

    public static void onDefaultColorBufferCleared() {
        resetPresentationIfContextChanged();
        if (!overlayPending) {
            backBufferFrameSequence = ++frameSequence;
            backBufferHasNormalFrame = true;
            overlayPresented = false;
        }
    }

    public static SaveOverlayCapture markSaveOverlayFrame() {
        resetPresentationIfContextChanged();
        overlayPending = true;
        if (overlayPresented) {
            return SaveOverlayCapture.NONE;
        }
        if (backBufferHasNormalFrame && backBufferFrameSequence != 0L) {
            return new SaveOverlayCapture(backBufferFrameSequence, true);
        }
        if (normalPresentationSequence != 0L) {
            return new SaveOverlayCapture(normalPresentationSequence, false);
        }
        return SaveOverlayCapture.NONE;
    }

    private static void onPresentation(final boolean swapped) {
        resetPresentationIfContextChanged();
        if (swapped) {
            overlayPresented = overlayPending;
            backBufferHasNormalFrame = false;
            if (!overlayPresented) {
                normalPresentationSequence = ++frameSequence;
            }
            overlayPending = false;
        } else if (overlayPending) {
            // 隐藏窗口仍可能因 dirty 标志交换缓冲，禁止将该前缓冲标记为普通帧。
            overlayPresented = true;
            backBufferHasNormalFrame = false;
        }
    }

    private static void resetPresentationIfContextChanged() {
        final Object token = BridgeSupport.mainGlContextToken();
        if (presentationContext != token) {
            presentationContext = token;
            frameSequence = 0L;
            normalPresentationSequence = 0L;
            backBufferFrameSequence = 0L;
            backBufferHasNormalFrame = false;
            overlayPending = false;
            overlayPresented = false;
            PRESENTATION_GUARD.reset();
        }
    }

    /**
     * Win32 只派发调用线程的窗口消息，失焦时游戏循环可能只调用此方法。
     */
    public static void processMessages() {
        BridgeSupport.blockingWaitResource(() -> {
            resetPresentationIfContextChanged();
            org.lwjgl.opengl.Display.processMessages();
            if (org.lwjgl.opengl.Display.isCreated()
                    && PRESENTATION_GUARD.onMessagesProcessed(isWindowPresentableOnRenderThread())) {
                rebindRestoredSurface();
            }
        });
    }

    public static boolean isCloseRequested() {
        return org.lwjgl.opengl.Display.isCloseRequested();
    }

    public static boolean isActive() {
        return org.lwjgl.opengl.Display.isActive();
    }

    public static boolean isVisible() {
        return org.lwjgl.opengl.Display.isVisible();
    }

    public static boolean isCreated() {
        return org.lwjgl.opengl.Display.isCreated();
    }

    public static boolean isDirty() {
        return org.lwjgl.opengl.Display.isDirty();
    }

    public static float getPixelScaleFactor() {
        return org.lwjgl.opengl.Display.getPixelScaleFactor();
    }

    public static Drawable getDrawable() {
        return DisplayDrawable.INSTANCE;
    }

    public static boolean isFullscreen() {
        return org.lwjgl.opengl.Display.isFullscreen();
    }

    public static DisplayMode getDisplayMode() {
        return org.lwjgl.opengl.Display.getDisplayMode();
    }

    public static int getWidth() {
        return org.lwjgl.opengl.Display.getWidth();
    }

    public static int getHeight() {
        return org.lwjgl.opengl.Display.getHeight();
    }

    /**
     * 帧率限制只暂停调用线程。
     */
    public static void sync(int fps) {
        org.lwjgl.opengl.Display.sync(fps);
    }

    public static DisplayMode[] getAvailableDisplayModes() throws LWJGLException {
        return BridgeSupport.blockingGetLwjgl(org.lwjgl.opengl.Display::getAvailableDisplayModes);
    }

    public static @Nullable DisplayMode getDesktopDisplayMode() {
        return BridgeSupport.blockingGet(() -> {
            final DisplayMode desktop = org.lwjgl.opengl.Display.getDesktopDisplayMode();
            if (desktop == null || desktop.getFrequency() > 0) {
                return desktop;
            }
            try {
                final DisplayMode[] available = org.lwjgl.opengl.Display.getAvailableDisplayModes();
                final WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
                final double targetRefreshHz = bridge != null ? bridge.displayRefreshRateHz() : 0.0;
                return selectMatchingDesktopMode(desktop, available, targetRefreshHz);
            } catch (LWJGLException e) {
                LOGGER.warn("[SSOptimizer] 查询可用显示模式以补全桌面刷新率失败，继续使用原始桌面模式", e);
                return desktop;
            }
        });
    }

    static @Nullable DisplayMode selectMatchingDesktopMode(final @Nullable DisplayMode desktop,
                                                           final @Nullable DisplayMode @Nullable [] available,
                                                           final double targetRefreshRateHz) {
        if (desktop == null || desktop.getFrequency() > 0 || available == null || available.length == 0) {
            return desktop;
        }
        final int targetWidth = desktop.getWidth();
        final int targetHeight = desktop.getHeight();
        final boolean hasTargetHz = targetRefreshRateHz > 0.0 && Double.isFinite(targetRefreshRateHz);
        DisplayMode best = null;
        double bestHzDiff = Double.POSITIVE_INFINITY;
        int bestFreq = -1;
        int bestBpp = -1;
        for (DisplayMode candidate : available) {
            if (candidate == null
                    || candidate.getWidth() != targetWidth
                    || candidate.getHeight() != targetHeight
                    || candidate.getFrequency() <= 0) {
                continue;
            }
            final int freq = candidate.getFrequency();
            final int bpp = candidate.getBitsPerPixel();
            if (hasTargetHz) {
                final double diff = Math.abs(freq - targetRefreshRateHz);
                if (best == null || diff < bestHzDiff - 1e-6
                        || (Math.abs(diff - bestHzDiff) <= 1e-6 && bpp > bestBpp)) {
                    best = candidate;
                    bestHzDiff = diff;
                    bestFreq = freq;
                    bestBpp = bpp;
                }
            } else if (best == null || freq > bestFreq || (freq == bestFreq && bpp > bestBpp)) {
                best = candidate;
                bestFreq = freq;
                bestBpp = bpp;
            }
        }
        return best != null ? best : desktop;
    }

    public static void setDisplayMode(DisplayMode mode) throws LWJGLException {
        changeWindow(() -> org.lwjgl.opengl.Display.setDisplayMode(mode));
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    public static void setFullscreen(boolean fullscreen) throws LWJGLException {
        changeWindow(() -> org.lwjgl.opengl.Display.setFullscreen(fullscreen));
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    public static void setTitle(String title) {
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.Display.setTitle(title));
    }

    public static void setLocation(int x, int y) {
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.Display.setLocation(x, y));
    }

    public static void setVSyncEnabled(boolean vsync) {
        // 存读档和新建战役在调用处捕获异常，必须在返回前报告 LWJGL 的检查结果。
        OpenGLException failure = BridgeSupport.blockingGetResource(() -> {
            try {
                org.lwjgl.opengl.Display.setVSyncEnabled(vsync);
                return null;
            } catch (OpenGLException e) {
                return e;
            }
        });
        if (failure != null) {
            LOGGER.warn("[SSOptimizer] 设置垂直同步时检测到 OpenGL 错误（vsync=" + vsync + "）", failure);
            throw failure;
        }
    }

    public static void makeCurrent() throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            clearIfDisplayNotCurrent();
            org.lwjgl.opengl.Display.makeCurrent();
        });
    }

    public static void destroy() {
        BridgeSupport.blockingWait(() -> {
            PRESENTATION_GUARD.reset();
            UniformLookup.clear();
            GluSphereMeshCache.releaseAllOnRenderThread();
            org.lwjgl.opengl.Display.destroy();
            WindowPlatformBridge platformBridge = WindowPlatformBridges.currentOrNull();
            if (platformBridge != null) {
                platformBridge.destroyWindow();
            }
        });
    }

    public static int setIcon(ByteBuffer[] icons) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.Display.setIcon(icons));
    }

    /**
     * 此重载只接受 {@link #getDrawable()} 返回的实例。
     */
    public static void create(PixelFormat pixelFormat, Drawable drawable) throws LWJGLException {
        requireDisplayDrawable(drawable);
        create(pixelFormat);
    }

    @SuppressWarnings("NullAway") // LWJGL 2 允许传 null ContextAttribs 表示默认上下文属性，底层兼容层签名未标注 @Nullable。
    public static void create(PixelFormat pixelFormat,
                              org.lwjgl.opengl.@Nullable ContextAttribs attribs)
            throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            PRESENTATION_GUARD.reset();
            org.lwjgl.opengl.Display.create(pixelFormat, attribs);
            BridgeSupport.onRenderThreadGlContextReady();
            BridgeSupport.probeDriverProfileOnRenderThread();
        });
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    public static void create(PixelFormat pixelFormat, Drawable drawable,
                              org.lwjgl.opengl.@Nullable ContextAttribs attribs)
            throws LWJGLException {
        requireDisplayDrawable(drawable);
        create(pixelFormat, attribs);
    }

    public static void create(org.lwjgl.opengl.PixelFormatLWJGL pixelFormat) throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            PRESENTATION_GUARD.reset();
            org.lwjgl.opengl.Display.create(pixelFormat);
            BridgeSupport.onRenderThreadGlContextReady();
            BridgeSupport.probeDriverProfileOnRenderThread();
        });
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    public static void create(org.lwjgl.opengl.PixelFormatLWJGL pixelFormat,
                              org.lwjgl.opengles.ContextAttribs attribs)
            throws LWJGLException {
        LOGGER.warn("[SSOptimizer] 拒绝调用 OpenGL ES Display.create(PixelFormatLWJGL, ContextAttribs)：LWJGL 3 不支持 OpenGL ES 上下文");
        throw new LWJGLException("OpenGL ES Display.create is not supported under LWJGL 3");
    }

    public static void create(org.lwjgl.opengl.PixelFormatLWJGL pixelFormat,
                              Drawable drawable)
            throws LWJGLException {
        requireDisplayDrawable(drawable);
        create(pixelFormat);
    }

    public static void create(org.lwjgl.opengl.PixelFormatLWJGL pixelFormat, Drawable drawable,
                              org.lwjgl.opengles.ContextAttribs attribs)
            throws LWJGLException {
        LOGGER.warn("[SSOptimizer] 拒绝调用 OpenGL ES Display.create(PixelFormatLWJGL, Drawable, ContextAttribs)：LWJGL 3 不支持 OpenGL ES 上下文");
        throw new LWJGLException("OpenGL ES Display.create is not supported under LWJGL 3");
    }

    private static void requireDisplayDrawable(Drawable drawable) {
        if (drawable != DisplayDrawable.INSTANCE) {
            throw new IllegalArgumentException(
                    "[SSOptimizer] Display.create 的 drawable 参数只支持 Display.getDrawable()"
                            + " 的本体单例（折叠模型下不存在可创建 Display 的自定义 drawable），实际: "
                            + drawable);
        }
    }

    public static void setDisplayModeAndFullscreen(DisplayMode mode) throws LWJGLException {
        changeWindow(() -> org.lwjgl.opengl.Display.setDisplayModeAndFullscreen(mode));
        BridgeSupport.onContextRecreated();
        GLContext.invalidateCapabilities();
    }

    public static void setDisplayConfiguration(float gamma, float brightness,
                                               float contrast)
            throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(
                () -> org.lwjgl.opengl.Display.setDisplayConfiguration(gamma, brightness, contrast));
    }

    public static void swapBuffers() throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            org.lwjgl.opengl.Display.swapBuffers();
            onPresentation(true);
        });
    }

    public static void releaseContext() throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            UniformLookup.clear();
            org.lwjgl.opengl.Display.releaseContext();
        });
    }

    public static boolean isCurrent() throws LWJGLException {
        return BridgeSupport.blockingGetLwjgl(org.lwjgl.opengl.Display::isCurrent);
    }

    @SuppressWarnings("NullAway") // LWJGL 2 允许传 null 解除 AWT Canvas 挂载，底层兼容层签名未标注 @Nullable。
    public static void setParent(java.awt.@Nullable Canvas parent) throws LWJGLException {
        changeWindow(() -> org.lwjgl.opengl.Display.setParent(parent));
    }

    private static void clearIfDisplayNotCurrent() {
        try {
            if (org.lwjgl.opengl.Display.isCreated() && org.lwjgl.opengl.Display.isCurrent()) {
                return;
            }
        } catch (LWJGLException | RuntimeException failure) {
            LOGGER.warn("[SSOptimizer] 查询当前 Display 上下文失败，清除 uniform 位置缓存", failure);
        }
        UniformLookup.clear();
    }

    private static void changeWindow(BridgeSupport.ThrowingTask change) throws LWJGLException {
        BridgeSupport.blockingWaitLwjgl(() -> {
            PRESENTATION_GUARD.reset();
            if (org.lwjgl.opengl.Display.isCreated()) {
                clearIfDisplayNotCurrent();
                GluSphereMeshCache.releaseAllOnRenderThread();
            }
            try {
                change.run();
            } catch (LWJGLException | RuntimeException | Error failure) {
                // LWJGL 复用原上下文创建窗口，失败时可能已经销毁 drawable。
                UniformLookup.clear();
                throw failure;
            }
        });
    }

    public static String getTitle() {
        return org.lwjgl.opengl.Display.getTitle();
    }

    public static java.awt.@Nullable Canvas getParent() {
        return org.lwjgl.opengl.Display.getParent();
    }

    public static void setInitialBackground(float red, float green, float blue) {
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.Display.setInitialBackground(red, green, blue));
    }

    public static void setSwapInterval(int interval) {
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.Display.setSwapInterval(interval));
    }

    public static void setResizable(boolean resizable) {
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.Display.setResizable(resizable));
    }

    public static boolean isResizable() {
        return org.lwjgl.opengl.Display.isResizable();
    }

    public static boolean wasResized() {
        return org.lwjgl.opengl.Display.wasResized();
    }

    public static int getX() {
        return org.lwjgl.opengl.Display.getX();
    }

    public static int getY() {
        return org.lwjgl.opengl.Display.getY();
    }

    public static @Nullable String getAdapter() {
        return org.lwjgl.opengl.Display.getAdapter();
    }

    public static @Nullable String getVersion() {
        return org.lwjgl.opengl.Display.getVersion();
    }

}
