package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.spi.WindowBridge;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import github.kasuminova.ssoptimizer.util.window.WindowKeyEventFilter;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLHints;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLPixels;
import org.lwjgl.sdl.SDLStdinc;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLTimer;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_KeyboardEvent;
import org.lwjgl.sdl.SDL_MouseButtonEvent;
import org.lwjgl.sdl.SDL_MouseMotionEvent;
import org.lwjgl.sdl.SDL_MouseWheelEvent;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.sdl.SDL_TextEditingCandidatesEvent;
import org.lwjgl.sdl.SDL_TextEditingEvent;
import org.lwjgl.sdl.SDL_WindowEvent;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 基于 LWJGL 3 SDL3 的宿主窗口桥接实现，同时向 LWJGLY 与功能模块提供窗口、OpenGL 上下文与输入法能力。
 *
 * <p>实例在宿主启动早期构造但不初始化 SDL；首次由视频线程调用 {@link #handle()} 时在当前线程初始化 SDL 视频子系统、
 * 创建窗口与 OpenGL 兼容上下文，并在后续通过 {@link #pump()} 统一消费事件与跨线程窗口操作队列。</p>
 */
public final class SdlWindowBridge implements WindowBridge, WindowPlatformBridge {

    private static final Logger LOG = LogManager.getLogger(SdlWindowBridge.class);

    private static final int     EVENT_BATCH_SIZE   = 64;
    private static final String  RENDER_THREAD_NAME = "SSOptimizer-Render";
    private static final boolean IS_WINDOWS         = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private final SdlWindowSpec   spec;
    private final SdlInputState   inputState     = new SdlInputState();
    private final Object          lifecycleLock  = new Object();
    private final Queue<Runnable> pendingActions = new ConcurrentLinkedQueue<>();

    private final AtomicBoolean resized   = new AtomicBoolean();
    private final AtomicBoolean exposed   = new AtomicBoolean();
    private final AtomicBoolean destroyed = new AtomicBoolean();

    private volatile boolean sdlInitialized;
    private volatile boolean waylandDriver;
    private volatile long    windowHandle;
    private volatile long    glContextHandle;
    private volatile int     windowId;

    private volatile @Nullable Thread sdlInitThread;
    private volatile @Nullable Thread videoThread;

    private volatile @Nullable GLCapabilities glCapabilities;

    private SDL_Event.@Nullable Buffer eventBuffer;

    private volatile String  title        = "";
    private volatile int     pendingWidth;
    private volatile int     pendingHeight;
    private volatile int     pixelWidth;
    private volatile int     pixelHeight;
    private volatile float   pixelDensity = 1.0f;
    private volatile float   desktopAspectRatio;
    private volatile int     windowX;
    private volatile int     windowY;
    private volatile int     pendingX;
    private volatile int     pendingY;
    private volatile boolean hasPendingPosition;

    private volatile boolean fullscreen;
    private volatile boolean actualFullscreen;
    private volatile boolean vsync;
    private volatile boolean effectiveVsync;
    private volatile double  displayRefreshRateHz;

    private volatile @Nullable VideoMode pendingFullscreenMode;

    private volatile boolean resizable;
    private volatile boolean mouseGrabbed;
    private volatile boolean closeRequested;
    private volatile boolean focused;
    private volatile boolean minimized;
    private volatile boolean visible = true;

    private volatile @Nullable IconPixels    pendingIcon;
    private volatile @Nullable TextInputArea pendingTextInputArea;

    private volatile @Nullable WindowKeyEventFilter keyEventFilter;

    private final AtomicInteger presentationEpoch       = new AtomicInteger();
    private volatile long       presentSwapBuffersNanos = -1L;
    private volatile long       presentPumpEventsNanos  = -1L;

    public SdlWindowBridge() {
        this.spec = SdlWindowSpec.fromSystemProperties();
        this.pendingWidth = spec.width();
        this.pendingHeight = spec.height();
        this.pixelWidth = spec.width();
        this.pixelHeight = spec.height();
        this.fullscreen = spec.fullscreen();
        this.resizable = false;
        Runtime.getRuntime().addShutdownHook(new Thread(this::destroyOnShutdown, "SdlWindowBridge-Shutdown"));
    }

    @Override
    public long handle() {
        long existing = windowHandle;
        if (existing != 0L) {
            return existing;
        }
        createWindowAndContextOnCurrentThread(null);
        return windowHandle;
    }

    @Override
    public int width() {
        return pixelWidth;
    }

    @Override
    public int height() {
        return pixelHeight;
    }

    float desktopAspectRatio() {
        return desktopAspectRatio;
    }

    @Override
    public String title() {
        return title;
    }

    @Override
    public void title(@Nullable String title) {
        String safe = title == null ? "" : title;
        this.title = safe;
        runOnVideoThread(() -> {
            if (!SDLVideo.SDL_SetWindowTitle(windowHandle, safe)) {
                LOG.warn("设置 SDL 窗口标题失败: {}", SDLError.SDL_GetError());
            }
        });
    }

    @Override
    public boolean closeRequested() {
        return closeRequested;
    }

    @Override
    public boolean focused() {
        return focused;
    }

    @Override
    public boolean consumeResized() {
        return resized.getAndSet(false);
    }

    @Override
    public boolean fullscreen() {
        return fullscreen;
    }

    @Override
    public void fullscreen(boolean fullscreen) {
        this.fullscreen = fullscreen;
        if (!fullscreen) {
            this.pendingFullscreenMode = null;
        }
        runOnVideoThread(() -> applyFullscreenNow(fullscreen, pendingFullscreenMode));
    }

    @Override
    public void fullscreen(@Nullable VideoMode mode) {
        this.pendingFullscreenMode = mode;
        this.fullscreen = true;
        if (mode != null && mode.width() > 0 && mode.height() > 0) {
            this.pendingWidth = mode.width();
            this.pendingHeight = mode.height();
        }
        runOnVideoThread(() -> applyFullscreenNow(true, mode));
    }

    @Override
    public void vsync(boolean enabled) {
        this.vsync = enabled;
        if (windowHandle == 0L) {
            this.effectiveVsync = enabled;
            presentationEpoch.incrementAndGet();
            return;
        }
        runOnVideoThread(() -> applySwapIntervalNow(enabled));
    }

    @Override
    public double displayRefreshRateHz() {
        double cached = displayRefreshRateHz;
        if (cached > 0.0) {
            return cached;
        }
        if (sdlInitialized) {
            Thread current = Thread.currentThread();
            long win = windowHandle;
            if ((win != 0L && current == videoThread) || (win == 0L && current == sdlInitThread)) {
                refreshDisplayMetrics(win);
                return displayRefreshRateHz;
            }
        }
        return cached;
    }

    @Override
    public boolean isVSyncEnabled() {
        return windowHandle != 0L ? effectiveVsync : vsync;
    }

    @Override
    public int displayPresentationEpoch() {
        return presentationEpoch.get();
    }

    @Override
    public boolean sleepNanos(long nanos) {
        if (nanos > 0L) {
            SDLTimer.SDL_DelayNS(nanos);
        }
        return true;
    }

    @Override
    public void resetPresentTimingCounters() {
        presentSwapBuffersNanos = -1L;
        presentPumpEventsNanos = -1L;
    }

    @Override
    public long lastSwapBuffersNanos() {
        return presentSwapBuffersNanos;
    }

    @Override
    public long lastPumpEventsNanos() {
        return presentPumpEventsNanos;
    }

    @Override
    public ContextResult adoptContext(@Nullable ContextRequest request) {
        createWindowAndContextOnCurrentThread(request);
        makeCurrent();
        long win = windowHandle;
        long ctx = glContextHandle;
        String rejection = validateCurrentContext(request);
        if (rejection != null) {
            LOG.warn("拒绝 adoptContext 请求: {}", rejection);
            return ContextResult.rejected(rejection, win, ctx);
        }
        return ContextResult.accepted(win, ctx);
    }

    @Override
    public void makeCurrent() {
        long win = windowHandle;
        long ctx = glContextHandle;
        if (win == 0L || ctx == 0L) {
            return;
        }
        if (!SDLVideo.SDL_GL_MakeCurrent(win, ctx)) {
            String error = SDLError.SDL_GetError();
            LOG.error("绑定 SDL 主 OpenGL 上下文失败: {}", error);
            throw new IllegalStateException("SDL_GL_MakeCurrent failed: " + error);
        }
        GLCapabilities caps = glCapabilities;
        if (caps == null) {
            caps = GL.createCapabilities();
            glCapabilities = caps;
        } else {
            GL.setCapabilities(caps);
        }
    }

    @Override
    public void releaseContext() {
        long win = windowHandle;
        if (win != 0L) {
            if (!SDLVideo.SDL_GL_MakeCurrent(win, 0L)) {
                LOG.warn("解绑 SDL 主 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
            }
        }
        GL.setCapabilities(null);
    }

    @Override
    public void swapBuffers() {
        synchronized (lifecycleLock) {
            long win = windowHandle;
            if (win == 0L || destroyed.get()) {
                return;
            }
            long startNs = System.nanoTime();
            try {
                if (waylandDriver) {
                    forceOpaqueDefaultFramebufferAlpha();
                }
                if (!SDLVideo.SDL_GL_SwapWindow(win)) {
                    LOG.warn("SDL_GL_SwapWindow 失败: {}", SDLError.SDL_GetError());
                }
            } finally {
                long elapsedNs = Math.max(0L, System.nanoTime() - startNs);
                long prev = presentSwapBuffersNanos;
                presentSwapBuffersNanos = prev < 0L ? elapsedNs : prev + elapsedNs;
            }
        }
    }

    @Override
    public void pump() {
        synchronized (lifecycleLock) {
            long win = windowHandle;
            if (win == 0L || destroyed.get()) {
                return;
            }
            long startNs = System.nanoTime();
            try {
                drainPendingActions();
                SDLEvents.SDL_PumpEvents();
                SDL_Event.Buffer batch = eventBuffer;
                if (batch == null) {
                    return;
                }
                while (true) {
                    int count = SDLEvents.SDL_PeepEvents(batch, SDLEvents.SDL_GETEVENT, 0, 0xFFFFFFFF);
                    if (count < 0) {
                        LOG.warn("SDL_PeepEvents 失败: {}", SDLError.SDL_GetError());
                        break;
                    }
                    if (count == 0) {
                        break;
                    }
                    for (int i = 0; i < count; i++) {
                        dispatchEvent(batch.get(i));
                    }
                }
                if (focused) {
                    ByteBuffer keyboardState = SDLKeyboard.SDL_GetKeyboardState();
                    int sdlMods = Short.toUnsignedInt(SDLKeyboard.SDL_GetModState());
                    inputState.reconcileModifierStates(keyboardState, sdlMods, System.nanoTime());
                }
            } finally {
                long elapsedNs = Math.max(0L, System.nanoTime() - startNs);
                long prev = presentPumpEventsNanos;
                presentPumpEventsNanos = prev < 0L ? elapsedNs : prev + elapsedNs;
            }
        }
    }

    @Override
    public KeyEvent nextKeyEvent() {
        return inputState.nextKeyEvent();
    }

    @Override
    public int queuedKeyEvents() {
        return inputState.queuedKeyEvents();
    }

    @Override
    public boolean keyDown(int scancode) {
        return inputState.isKeyDown(scancode);
    }

    @Override
    public void textInput(boolean enabled) {
        setTextInputEnabled(enabled);
    }

    @Override
    public MouseEvent nextMouseEvent() {
        return inputState.nextMouseEvent();
    }

    @Override
    public int queuedMouseEvents() {
        return inputState.queuedMouseEvents();
    }

    @Override
    public boolean mouseButtonDown(int button) {
        return inputState.isMouseButtonDown(button);
    }

    @Override
    public float mouseX() {
        return inputState.mouseX();
    }

    @Override
    public float mouseY() {
        return inputState.mouseY();
    }

    @Override
    public float takeMouseDeltaX() {
        return inputState.takeMouseDeltaX();
    }

    @Override
    public float takeMouseDeltaY() {
        return inputState.takeMouseDeltaY();
    }

    @Override
    public float takeMouseWheel() {
        return inputState.takeMouseWheel();
    }

    @Override
    public void mousePosition(float x, float y) {
        inputState.setMousePosition(x, y);
        runOnVideoThread(() -> {
            float density = pixelDensity;
            SDLMouse.SDL_WarpMouseInWindow(
                    windowHandle,
                    SdlInputState.toLogical(x, density),
                    SdlInputState.toLogical(y, density)
            );
        });
    }

    @Override
    public void grabMouse(boolean grabbed) {
        this.mouseGrabbed = grabbed;
        runOnVideoThread(() -> {
            if (!SDLMouse.SDL_SetWindowRelativeMouseMode(windowHandle, grabbed)) {
                LOG.warn("设置 SDL 相对鼠标模式 {} 失败: {}", grabbed, SDLError.SDL_GetError());
            }
        });
    }

    @Override
    public boolean mouseGrabbed() {
        return mouseGrabbed;
    }

    @Override
    public boolean mouseInside() {
        return inputState.isMouseInside();
    }

    @Override
    public int x() {
        return windowX;
    }

    @Override
    public int y() {
        return windowY;
    }

    @Override
    public void position(int x, int y) {
        this.pendingX = x;
        this.pendingY = y;
        this.hasPendingPosition = true;
        if (x != SDLVideo.SDL_WINDOWPOS_CENTERED && x != SDLVideo.SDL_WINDOWPOS_UNDEFINED) {
            this.windowX = x;
        }
        if (y != SDLVideo.SDL_WINDOWPOS_CENTERED && y != SDLVideo.SDL_WINDOWPOS_UNDEFINED) {
            this.windowY = y;
        }
        runOnVideoThread(() -> {
            if (!SDLVideo.SDL_SetWindowPosition(windowHandle, x, y)) {
                LOG.warn("设置 SDL 窗口位置 ({}, {}) 失败: {}", x, y, SDLError.SDL_GetError());
            }
            refreshWindowPosition();
        });
    }

    @Override
    public void size(int width, int height) {
        if (width <= 0 || height <= 0) {
            LOG.warn("忽略非法窗口尺寸: {}x{}", width, height);
            return;
        }
        this.pendingWidth = width;
        this.pendingHeight = height;
        if (windowHandle == 0L) {
            this.pixelWidth = width;
            this.pixelHeight = height;
            return;
        }
        runOnVideoThread(() -> {
            float density = pixelDensity;
            int logicalW = SdlInputState.toLogicalSize(width, density);
            int logicalH = SdlInputState.toLogicalSize(height, density);
            if (!SDLVideo.SDL_SetWindowSize(windowHandle, logicalW, logicalH)) {
                LOG.warn("设置 SDL 窗口尺寸 {}x{} (逻辑 {}x{}) 失败: {}",
                        width, height, logicalW, logicalH, SDLError.SDL_GetError());
            }
            refreshWindowMetrics();
        });
    }

    @Override
    public boolean resizable() {
        return resizable;
    }

    @Override
    public void resizable(boolean resizable) {
        this.resizable = resizable;
        runOnVideoThread(() -> {
            if (!SDLVideo.SDL_SetWindowResizable(windowHandle, resizable)) {
                LOG.warn("设置 SDL 窗口可调整大小 {} 失败: {}", resizable, SDLError.SDL_GetError());
            }
        });
    }

    @Override
    public boolean visible() {
        return visible;
    }

    @Override
    public boolean consumeExposed() {
        return exposed.getAndSet(false);
    }

    @Override
    public int icon(@Nullable ByteBuffer @Nullable... icons) {
        IconPixels selected = selectBestIcon(icons);
        if (selected == null) {
            return 0;
        }
        this.pendingIcon = selected;
        runOnVideoThread(() -> applyIconNow(windowHandle, selected));
        return 1;
    }

    @Override
    public List<VideoMode> videoModes() {
        ensureVideoInitialized();
        int displayId = SDLVideo.SDL_GetPrimaryDisplay();
        if (displayId == 0) {
            LOG.warn("SDL_GetPrimaryDisplay 返回 0: {}", SDLError.SDL_GetError());
            return List.of();
        }
        var modes = new LinkedHashSet<VideoMode>();
        forEachFullscreenMode(displayId, mode -> modes.add(toVideoMode(mode)));
        SDL_DisplayMode desktop = SDLVideo.SDL_GetDesktopDisplayMode(displayId);
        if (desktop != null) {
            modes.add(toVideoMode(desktop));
            double hz = resolveRefreshRateHz(desktop);
            if (hz > 0.0 && displayRefreshRateHz <= 0.0) {
                displayRefreshRateHz = hz;
            }
        }
        return List.copyOf(modes);
    }

    @Override
    public SharedContext createSharedContext() {
        long mainWin = windowHandle;
        long mainCtx = glContextHandle;
        if (mainWin == 0L || mainCtx == 0L) {
            throw new IllegalStateException("Cannot create shared context before main SDL window is created");
        }
        long prevWin = SDLVideo.SDL_GL_GetCurrentWindow();
        long prevCtx = SDLVideo.SDL_GL_GetCurrentContext();
        boolean switchedToMain = false;
        if (prevCtx == 0L) {
            makeCurrent();
            switchedToMain = true;
        }
        long hiddenWin = 0L;
        long sharedCtx = 0L;
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 1);
        try {
            hiddenWin = SDLVideo.SDL_CreateWindow(
                    "",
                    1,
                    1,
                    SDLVideo.SDL_WINDOW_OPENGL | SDLVideo.SDL_WINDOW_HIDDEN
            );
            if (hiddenWin == 0L) {
                String error = SDLError.SDL_GetError();
                LOG.error("创建共享上下文隐藏窗口失败: {}", error);
                throw new IllegalStateException("SDL_CreateWindow failed for shared context: " + error);
            }
            sharedCtx = SDLVideo.SDL_GL_CreateContext(hiddenWin);
            if (sharedCtx == 0L) {
                String error = SDLError.SDL_GetError();
                SDLVideo.SDL_DestroyWindow(hiddenWin);
                hiddenWin = 0L;
                LOG.error("创建 SDL 共享 OpenGL 上下文失败: {}", error);
                throw new IllegalStateException("SDL_GL_CreateContext failed for shared context: " + error);
            }
        } finally {
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 0);
            restorePreviousContext(prevWin, prevCtx, switchedToMain);
        }
        return new SdlSharedContext(hiddenWin, sharedCtx);
    }

    @Override
    public boolean isWindowMinimized() {
        return minimized;
    }

    @Override
    public void setTextInputEnabled(boolean enabled) {
        inputState.setTextInputEnabled(enabled);
        runOnVideoThread(() -> applyTextInputEnabledNow(windowHandle, enabled));
    }

    @Override
    public void setTextInputArea(int pixelX, int pixelY, int pixelWidth, int pixelHeight, int cursorOffset) {
        TextInputArea area = new TextInputArea(pixelX, pixelY, pixelWidth, pixelHeight, cursorOffset);
        this.pendingTextInputArea = area;
        runOnVideoThread(() -> applyTextInputAreaNow(windowHandle, area));
    }

    @Override
    public String pollCommittedText() {
        return inputState.pollCommittedText();
    }

    @Override
    public String currentPreeditText() {
        return inputState.currentPreeditText();
    }

    @Override
    public boolean isComposing() {
        return inputState.isComposing();
    }

    @Override
    public ImeCandidateState currentCandidateState() {
        return inputState.currentCandidateState();
    }

    @Override
    public void setExternalImeActive(boolean active) {
        inputState.setExternalImeActive(active);
        runOnVideoThread(() -> {
            long win = windowHandle;
            if (win == 0L) {
                return;
            }
            if (active) {
                ensureTextInputDisabledNow(win, false);
            } else if (inputState.isTextInputEnabled()) {
                applyTextInputEnabledNow(win, true);
            }
        });
    }

    @Override
    public void setKeyEventFilter(@Nullable WindowKeyEventFilter filter) {
        this.keyEventFilter = filter;
    }

    @Override
    public Boolean pollWindowFocusChange() {
        return inputState.pollWindowFocusChange();
    }

    @Override
    public void destroyWindow() {
        boolean notified;
        synchronized (lifecycleLock) {
            if (destroyed.get()) {
                return;
            }
            notified = windowHandle != 0L || glContextHandle != 0L;
            // 不使用渲染线程分离时，启动器阶段（含 main 线程查询显示模式）与游戏本体在不同线程操作窗口，
            // 销毁窗口时统一退出 SDL，以便后续游戏线程重新初始化视频子系统。
            boolean quitSdl = sdlInitialized && !isRenderThread(sdlInitThread);
            destroyWindowResourcesLocked(quitSdl);
        }
        if (notified) {
            WindowPlatformBridges.notifyWindowDestroyed();
        }
    }

    public void destroy() {
        synchronized (lifecycleLock) {
            if (!destroyed.compareAndSet(false, true)) {
                return;
            }
            destroyWindowResourcesLocked(true);
        }
    }

    private void destroyWindowResourcesLocked(boolean quitSdl) {
        pendingActions.clear();
        long win = windowHandle;
        long ctx = glContextHandle;
        windowHandle = 0L;
        glContextHandle = 0L;
        windowId = 0;
        videoThread = null;
        glCapabilities = null;

        if (eventBuffer != null) {
            eventBuffer.free();
            eventBuffer = null;
        }
        if (ctx != 0L) {
            if (SDLVideo.SDL_GL_GetCurrentContext() == ctx && win != 0L) {
                if (!SDLVideo.SDL_GL_MakeCurrent(win, 0L)) {
                    LOG.warn("销毁前释放主 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
                }
                GL.setCapabilities(null);
            }
            if (!SDLVideo.SDL_GL_DestroyContext(ctx)) {
                LOG.warn("销毁 SDL 主 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
            }
        }
        if (win != 0L) {
            if (inputState.isTextInputEnabled()) {
                SDLKeyboard.SDL_StopTextInput(win);
            }
            SDLVideo.SDL_DestroyWindow(win);
        }

        title = "";
        resizable = false;
        fullscreen = false;
        actualFullscreen = false;
        pendingFullscreenMode = null;
        vsync = false;
        effectiveVsync = false;
        displayRefreshRateHz = 0.0;
        presentationEpoch.incrementAndGet();
        mouseGrabbed = false;
        closeRequested = false;
        focused = false;
        minimized = false;
        visible = true;
        hasPendingPosition = false;
        pendingIcon = null;
        pendingTextInputArea = null;
        resized.set(false);
        exposed.set(false);
        inputState.resetForNewWindow();

        if (quitSdl && sdlInitialized) {
            SDLInit.SDL_Quit();
            sdlInitialized = false;
            sdlInitThread = null;
            waylandDriver = false;
        }
    }

    private static String resolveImeImplementedUiHint() {
        // SDL3 Windows 后端仅经 IMM32 获取候选词；声明 candidates 会隐藏 Windows 11 新版微软拼音的原生候选框且无法收到候选词事件。
        return IS_WINDOWS ? "composition" : "composition,candidates";
    }

    private static boolean isRenderThread(@Nullable Thread thread) {
        return thread != null && RENDER_THREAD_NAME.equals(thread.getName());
    }

    private static int resolveRequestedSamples(@Nullable ContextRequest request, int fallbackSamples) {
        if (request != null && request.pixelFormat() != null) {
            return Math.max(0, request.pixelFormat().samples());
        }
        return Math.max(0, fallbackSamples);
    }

    static @Nullable String validateContextRequest(@Nullable ContextRequest request, int red, int green, int blue,
                                                   int alpha, int bufferSize, int depth, int stencil, int samples) {
        if (request == null) {
            return null;
        }
        ContextAttributesRequest attrs = request.attributes();
        if (attrs != null && attrs.layerPlane() != 0) {
            return "SDL does not support non-zero layer plane: " + attrs.layerPlane();
        }
        PixelFormatRequest pf = request.pixelFormat();
        if (pf == null) {
            return null;
        }
        if (pf.auxiliaryBuffers() > 0) {
            return "SDL does not support auxiliary buffers: " + pf.auxiliaryBuffers();
        }
        if (pf.stereo()) {
            return "SDL does not support stereo pixel format";
        }
        if (pf.floatingPointPacked()) {
            return "SDL does not support packed floating-point pixel format";
        }
        if (pf.bitsPerPixel() > 0 && red >= 0 && green >= 0 && blue >= 0) {
            int rgbBits = red + green + blue;
            int rgbaBits = rgbBits + Math.max(0, alpha);
            int effectiveColorBits = Math.max(rgbaBits, Math.max(0, bufferSize));
            int requiredColorBits = (pf.bitsPerPixel() >= 32 && pf.alphaBits() <= 0) ? 24 : pf.bitsPerPixel();
            if (effectiveColorBits < requiredColorBits) {
                return "SDL framebuffer color depth " + effectiveColorBits
                        + " is below requested " + pf.bitsPerPixel() + " bpp";
            }
        }
        if (pf.alphaBits() > 0 && alpha >= 0 && alpha < pf.alphaBits()) {
            return "SDL framebuffer alpha bits " + alpha + " is below requested " + pf.alphaBits();
        }
        if (pf.depthBits() > 0 && depth >= 0 && depth < pf.depthBits()) {
            return "SDL framebuffer depth bits " + depth + " is below requested " + pf.depthBits();
        }
        if (pf.stencilBits() > 0 && stencil >= 0 && stencil < pf.stencilBits()) {
            return "SDL framebuffer stencil bits " + stencil + " is below requested " + pf.stencilBits();
        }
        if (pf.samples() > 0 && samples >= 0 && samples < pf.samples()) {
            LOG.warn("请求的 MSAA 采样数为 {}，但当前 SDL OpenGL 上下文为 {}x，继续沿用当前上下文",
                    pf.samples(), samples);
        }
        return null;
    }

    private void ensureVideoInitialized() {
        if (sdlInitialized) {
            return;
        }
        synchronized (lifecycleLock) {
            if (sdlInitialized) {
                return;
            }
            String videoDriver = spec.videoDriver();
            if (videoDriver != null) {
                if (!SDLHints.SDL_SetHint(SDLHints.SDL_HINT_VIDEO_DRIVER, videoDriver)) {
                    LOG.warn("设置 SDL_HINT_VIDEO_DRIVER={} 失败: {}", videoDriver, SDLError.SDL_GetError());
                }
            }
            String imeUiHint = resolveImeImplementedUiHint();
            SDLHints.SDL_SetHint(SDLHints.SDL_HINT_IME_IMPLEMENTED_UI, imeUiHint);
            SDLHints.SDL_SetHint(SDLHints.SDL_HINT_WINDOWS_ENABLE_MENU_MNEMONICS, "0");
            if (!SDLInit.SDL_Init(SDLInit.SDL_INIT_VIDEO | SDLInit.SDL_INIT_EVENTS)) {
                String error = SDLError.SDL_GetError();
                LOG.error("SDL_Init 失败: {}", error);
                throw new IllegalStateException("SDL_Init failed: " + error);
            }
            sdlInitialized = true;
            sdlInitThread = Thread.currentThread();
            String driver = SDLVideo.SDL_GetCurrentVideoDriver();
            waylandDriver = "wayland".equalsIgnoreCase(driver);
            LOG.info("已初始化 SDL3 视频子系统: driver={}, imeUi={}", driver, imeUiHint);
        }
    }

    private void createWindowAndContextOnCurrentThread(@Nullable ContextRequest request) {
        synchronized (lifecycleLock) {
            if (windowHandle != 0L) {
                return;
            }
            if (destroyed.get()) {
                throw new IllegalStateException("SdlWindowBridge has already been destroyed");
            }
            ensureVideoInitialized();

            String initialTitle = this.title;
            boolean initialResizable = this.resizable;
            boolean undecorated = resolveUndecorated();
            long flags = SDLVideo.SDL_WINDOW_OPENGL | SDLVideo.SDL_WINDOW_HIGH_PIXEL_DENSITY;
            if (undecorated) {
                flags |= SDLVideo.SDL_WINDOW_BORDERLESS;
            }
            if (fullscreen) {
                flags |= SDLVideo.SDL_WINDOW_FULLSCREEN;
            }
            if (initialResizable) {
                flags |= SDLVideo.SDL_WINDOW_RESIZABLE;
            }

            int requestedSamples = resolveRequestedSamples(request, spec.aaSamples());
            float initialDensity = estimateInitialPixelDensity();
            int initialLogicalWidth = SdlInputState.toLogicalSize(pendingWidth, initialDensity);
            int initialLogicalHeight = SdlInputState.toLogicalSize(pendingHeight, initialDensity);
            configureGlAttributes(requestedSamples);
            long win = SDLVideo.SDL_CreateWindow(initialTitle, initialLogicalWidth, initialLogicalHeight, flags);
            long ctx = win != 0L ? SDLVideo.SDL_GL_CreateContext(win) : 0L;

            if ((win == 0L || ctx == 0L) && requestedSamples > 0) {
                LOG.warn("带 {}x MSAA 创建 SDL 窗口或 OpenGL 上下文失败 ({})，降级为 0x MSAA 重试",
                        requestedSamples, SDLError.SDL_GetError());
                if (win != 0L) {
                    SDLVideo.SDL_DestroyWindow(win);
                }
                configureGlAttributes(0);
                win = SDLVideo.SDL_CreateWindow(initialTitle, initialLogicalWidth, initialLogicalHeight, flags);
                ctx = win != 0L ? SDLVideo.SDL_GL_CreateContext(win) : 0L;
            }

            if (win == 0L || ctx == 0L) {
                String error = SDLError.SDL_GetError();
                if (win != 0L) {
                    SDLVideo.SDL_DestroyWindow(win);
                }
                LOG.error("创建 SDL 窗口或 OpenGL 上下文失败: {}", error);
                throw new IllegalStateException("Failed to create SDL window or OpenGL context: " + error);
            }

            SDL_Event.Buffer batch = SDL_Event.calloc(EVENT_BATCH_SIZE);
            GLCapabilities caps;
            try {
                if (!SDLVideo.SDL_GL_MakeCurrent(win, ctx)) {
                    String error = SDLError.SDL_GetError();
                    LOG.error("建窗后绑定 OpenGL 上下文失败: {}", error);
                    throw new IllegalStateException("SDL_GL_MakeCurrent failed after window creation: " + error);
                }
                caps = GL.createCapabilities();
            } catch (RuntimeException | Error failure) {
                batch.free();
                SDLVideo.SDL_GL_DestroyContext(ctx);
                SDLVideo.SDL_DestroyWindow(win);
                throw failure;
            }

            videoThread = Thread.currentThread();
            windowId = SDLVideo.SDL_GetWindowID(win);
            eventBuffer = batch;
            glCapabilities = caps;
            glContextHandle = ctx;
            windowHandle = win;

            applySwapIntervalNow(vsync);
            if (!title.equals(initialTitle)) {
                SDLVideo.SDL_SetWindowTitle(win, title);
            }
            if (resizable != initialResizable) {
                SDLVideo.SDL_SetWindowResizable(win, resizable);
            }
            if (hasPendingPosition) {
                if (!SDLVideo.SDL_SetWindowPosition(win, pendingX, pendingY)) {
                    LOG.warn("建窗后应用窗口位置 ({}, {}) 失败: {}", pendingX, pendingY, SDLError.SDL_GetError());
                }
            }
            IconPixels icon = pendingIcon;
            if (icon != null) {
                applyIconNow(win, icon);
            }
            if (fullscreen && pendingFullscreenMode != null) {
                applyFullscreenNow(true, pendingFullscreenMode);
            }
            if (mouseGrabbed) {
                SDLMouse.SDL_SetWindowRelativeMouseMode(win, true);
            }
            refreshWindowMetrics();
            if (!fullscreen && !resizable) {
                syncFixedLogicalSize(win);
            }
            if (isLocalTextInputActive()) {
                applyTextInputEnabledNow(win, true);
            } else {
                ensureTextInputDisabledNow(win, IS_WINDOWS);
            }
            TextInputArea area = pendingTextInputArea;
            if (area != null) {
                applyTextInputAreaNow(win, area);
            }
            long actualFlags = SDLVideo.SDL_GetWindowFlags(win);
            focused = (actualFlags & SDLVideo.SDL_WINDOW_INPUT_FOCUS) != 0L;
            minimized = (actualFlags & SDLVideo.SDL_WINDOW_MINIMIZED) != 0L;
            visible = (actualFlags & (SDLVideo.SDL_WINDOW_HIDDEN | SDLVideo.SDL_WINDOW_MINIMIZED)) == 0L;
            actualFullscreen = (actualFlags & SDLVideo.SDL_WINDOW_FULLSCREEN) != 0L;

            drainPendingActions();
            LOG.info(
                    "已创建 SDL3 窗口: target={}x{}, pixels={}x{}, density={}, fullscreen={}, actualFullscreen={}, resizable={}, undecorated={}, samples={}, driver={}",
                    pendingWidth, pendingHeight, pixelWidth, pixelHeight, pixelDensity,
                    fullscreen, actualFullscreen, resizable, undecorated,
                    queryGlAttribute(SDLVideo.SDL_GL_MULTISAMPLESAMPLES), SDLVideo.SDL_GetCurrentVideoDriver());
        }
    }

    private boolean resolveUndecorated() {
        String lwjglProp = System.getProperty("org.lwjgl.opengl.Window.undecorated");
        if (lwjglProp != null && !lwjglProp.isBlank()) {
            return Boolean.parseBoolean(lwjglProp.trim());
        }
        return spec.undecorated();
    }

    private void forceOpaqueDefaultFramebufferAlpha() {
        long ctx = glContextHandle;
        if (ctx == 0L || SDLVideo.SDL_GL_GetCurrentContext() != ctx) {
            return;
        }
        GLCapabilities caps = glCapabilities;
        boolean supportsFbo = caps != null && caps.OpenGL30;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int prevDrawFbo = 0;
            if (supportsFbo) {
                prevDrawFbo = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
                if (prevDrawFbo != 0) {
                    GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, 0);
                }
            }
            boolean prevScissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
            ByteBuffer prevMask = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, prevMask);
            FloatBuffer prevClear = stack.mallocFloat(4);
            GL11C.glGetFloatv(GL11C.GL_COLOR_CLEAR_VALUE, prevClear);

            if (prevScissor) {
                GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            }
            GL11C.glColorMask(false, false, false, true);
            GL11C.glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
            GL11C.glClear(GL11C.GL_COLOR_BUFFER_BIT);

            GL11C.glClearColor(prevClear.get(0), prevClear.get(1), prevClear.get(2), prevClear.get(3));
            GL11C.glColorMask(prevMask.get(0) != 0, prevMask.get(1) != 0, prevMask.get(2) != 0, prevMask.get(3) != 0);
            if (prevScissor) {
                GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
            }
            if (supportsFbo && prevDrawFbo != 0) {
                GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            }
        }
    }

    private void configureGlAttributes(int samples) {
        SDLVideo.SDL_GL_ResetAttributes();
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, SDLVideo.SDL_GL_CONTEXT_PROFILE_COMPATIBILITY);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DOUBLEBUFFER, 1);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_RED_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_GREEN_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_BLUE_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_ALPHA_SIZE, 8);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DEPTH_SIZE, 24);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_STENCIL_SIZE, 8);
        if (samples > 0) {
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_MULTISAMPLEBUFFERS, 1);
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_MULTISAMPLESAMPLES, samples);
        } else {
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_MULTISAMPLEBUFFERS, 0);
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_MULTISAMPLESAMPLES, 0);
        }
    }

    private @Nullable String validateCurrentContext(@Nullable ContextRequest request) {
        int red = queryGlAttribute(SDLVideo.SDL_GL_RED_SIZE);
        int green = queryGlAttribute(SDLVideo.SDL_GL_GREEN_SIZE);
        int blue = queryGlAttribute(SDLVideo.SDL_GL_BLUE_SIZE);
        int alpha = queryGlAttribute(SDLVideo.SDL_GL_ALPHA_SIZE);
        int bufferSize = queryGlAttribute(SDLVideo.SDL_GL_BUFFER_SIZE);
        int depth = queryGlAttribute(SDLVideo.SDL_GL_DEPTH_SIZE);
        int stencil = queryGlAttribute(SDLVideo.SDL_GL_STENCIL_SIZE);
        int samples = queryGlAttribute(SDLVideo.SDL_GL_MULTISAMPLESAMPLES);
        return validateContextRequest(request, red, green, blue, alpha, bufferSize, depth, stencil, samples);
    }

    private int queryGlAttribute(int attribute) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer out = stack.mallocInt(1);
            if (!SDLVideo.SDL_GL_GetAttribute(attribute, out)) {
                LOG.warn("查询 SDL GL 属性 {} 失败: {}", attribute, SDLError.SDL_GetError());
                return -1;
            }
            return out.get(0);
        }
    }

    private void applyFullscreenNow(boolean enable, @Nullable VideoMode mode) {
        long win = windowHandle;
        if (win == 0L) {
            return;
        }
        if (!enable) {
            SDLVideo.SDL_SetWindowFullscreenMode(win, null);
            if (!SDLVideo.SDL_SetWindowFullscreen(win, false)) {
                LOG.warn("退出 SDL 全屏失败: {}", SDLError.SDL_GetError());
            }
            refreshWindowMetrics();
            applySwapIntervalNow(vsync);
            return;
        }
        if (mode != null && !matchesDesktopResolution(mode)) {
            applyFullscreenModeNow(win, mode);
        } else {
            SDLVideo.SDL_SetWindowFullscreenMode(win, null);
        }
        if (!SDLVideo.SDL_SetWindowFullscreen(win, true)) {
            LOG.warn("进入 SDL 全屏失败: {}", SDLError.SDL_GetError());
        }
        refreshWindowMetrics();
        applySwapIntervalNow(vsync);
        reapplyTextInputAreaIfActive(win);
    }

    private boolean matchesDesktopResolution(VideoMode requested) {
        int displayId = SDLVideo.SDL_GetPrimaryDisplay();
        if (displayId == 0) {
            return false;
        }
        SDL_DisplayMode desktop = SDLVideo.SDL_GetDesktopDisplayMode(displayId);
        if (desktop == null) {
            return false;
        }
        VideoMode desktopPhysical = toVideoMode(desktop);
        return desktopPhysical.width() == requested.width() && desktopPhysical.height() == requested.height();
    }

    private void applyFullscreenModeNow(long win, VideoMode requested) {
        int displayId = SDLVideo.SDL_GetPrimaryDisplay();
        if (displayId == 0) {
            SDLVideo.SDL_SetWindowFullscreenMode(win, null);
            return;
        }
        boolean[] applied = {false};
        SDL_DisplayMode[] best = {null};
        long[] bestScore = {Long.MAX_VALUE};
        forEachFullscreenMode(displayId, candidate -> {
            VideoMode physical = toVideoMode(candidate);
            long sizeDiff = Math.abs((long) physical.width() - requested.width())
                    + Math.abs((long) physical.height() - requested.height());
            long hzDiff = requested.refreshRate() > 0
                    ? Math.abs((long) physical.refreshRate() - requested.refreshRate())
                    : 0L;
            long score = sizeDiff * 1000L + hzDiff;
            if (score < bestScore[0]) {
                bestScore[0] = score;
                best[0] = candidate;
            }
        }, () -> {
            if (best[0] != null && SDLVideo.SDL_SetWindowFullscreenMode(win, best[0])) {
                applied[0] = true;
            }
        });
        if (applied[0]) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_DisplayMode closest = SDL_DisplayMode.calloc(stack);
            float hz = Math.max(0.0f, requested.refreshRate());
            float density = Math.max(1.0f, pixelDensity);
            int logicalWidth = Math.max(1, Math.round(requested.width() / density));
            int logicalHeight = Math.max(1, Math.round(requested.height() / density));
            if (SDLVideo.SDL_GetClosestFullscreenDisplayMode(displayId, logicalWidth, logicalHeight, hz, true, closest)) {
                if (SDLVideo.SDL_SetWindowFullscreenMode(win, closest)) {
                    return;
                }
            }
        }
        LOG.warn("无法匹配全屏显示模式 {}x{}@{}Hz，回退桌面全屏: {}",
                requested.width(), requested.height(), requested.refreshRate(), SDLError.SDL_GetError());
        SDLVideo.SDL_SetWindowFullscreenMode(win, null);
    }

    private void applyTextInputEnabledNow(long win, boolean enabled) {
        if (win == 0L) {
            return;
        }
        if (!enabled || inputState.isExternalImeActive()) {
            ensureTextInputDisabledNow(win, false);
            return;
        }
        if (!SDLKeyboard.SDL_StartTextInput(win)) {
            LOG.warn("启用 SDL 文本输入失败: {}", SDLError.SDL_GetError());
        }
    }

    private void ensureTextInputDisabledNow(long win, boolean forceWindowsFlush) {
        if (win == 0L) {
            return;
        }
        if (SDLKeyboard.SDL_TextInputActive(win)) {
            SDLKeyboard.SDL_ClearComposition(win);
            if (!SDLKeyboard.SDL_StopTextInput(win)) {
                LOG.warn("关闭 SDL 文本输入失败: {}", SDLError.SDL_GetError());
            }
            return;
        }
        // Windows 新窗或切回焦点时系统可能仍保持默认 IME 关联；SDL_StopTextInput 在非激活态会直接返回，需先启再停强制解绑。
        if (forceWindowsFlush && IS_WINDOWS) {
            SDLKeyboard.SDL_StartTextInput(win);
            SDLKeyboard.SDL_ClearComposition(win);
            if (!SDLKeyboard.SDL_StopTextInput(win)) {
                LOG.warn("刷新关闭 Windows SDL 文本输入失败: {}", SDLError.SDL_GetError());
            }
        }
    }

    private void applyTextInputAreaNow(long win, TextInputArea area) {
        if (win == 0L || area == null) {
            return;
        }
        float density = pixelDensity;
        int logicalWinW = SdlInputState.toLogicalSize(pixelWidth, density);
        int logicalWinH = SdlInputState.toLogicalSize(pixelHeight, density);
        int logicalW = Math.min(SdlInputState.toLogicalSize(area.pixelWidth(), density), Math.max(1, logicalWinW));
        int logicalH = Math.min(SdlInputState.toLogicalSize(area.pixelHeight(), density), Math.max(1, logicalWinH));
        int logicalX = Math.max(0, Math.min(SdlInputState.toLogicalFloor(area.pixelX(), density), Math.max(0, logicalWinW - logicalW)));
        int logicalY = Math.max(0, Math.min(SdlInputState.toLogicalFloor(area.pixelY(), density), Math.max(0, logicalWinH - logicalH)));
        int logicalOffset = Math.round(area.cursorOffset() / SdlInputState.sanitizePixelDensity(density));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_Rect.Buffer rect = SDL_Rect.malloc(1, stack);
            rect.get(0).x(logicalX).y(logicalY).w(logicalW).h(logicalH);
            if (!SDLKeyboard.SDL_SetTextInputArea(win, rect, logicalOffset)) {
                LOG.warn("更新 SDL 输入法候选区域失败: {}", SDLError.SDL_GetError());
            }
        }
    }

    private void reapplyTextInputAreaIfActive(long win) {
        if (win == 0L || !inputState.isTextInputEnabled()) {
            return;
        }
        TextInputArea area = pendingTextInputArea;
        if (area != null) {
            applyTextInputAreaNow(win, area);
        }
    }

    private void applyIconNow(long win, IconPixels icon) {
        if (win == 0L || icon == null || waylandDriver) {
            return;
        }
        SDL_Surface surface = SDLSurface.SDL_CreateSurface(icon.side(), icon.side(), SDLPixels.SDL_PIXELFORMAT_RGBA32);
        if (surface == null) {
            LOG.warn("创建 SDL 图标表面失败: {}", SDLError.SDL_GetError());
            return;
        }
        try {
            boolean locked = SDLSurface.SDL_LockSurface(surface);
            try {
                ByteBuffer dst = surface.pixels();
                if (dst == null) {
                    LOG.warn("SDL 图标表面像素缓冲为空");
                    return;
                }
                int rowBytes = icon.side() * 4;
                int pitch = surface.pitch();
                byte[] src = icon.rgba();
                for (int y = 0; y < icon.side(); y++) {
                    dst.position(y * pitch);
                    dst.put(src, y * rowBytes, rowBytes);
                }
                dst.rewind();
            } finally {
                if (locked) {
                    SDLSurface.SDL_UnlockSurface(surface);
                }
            }
            if (!SDLVideo.SDL_SetWindowIcon(win, surface)) {
                LOG.warn("设置 SDL 窗口图标失败: {}", SDLError.SDL_GetError());
            }
        } finally {
            SDLSurface.SDL_DestroySurface(surface);
        }
    }

    private float estimateInitialPixelDensity() {
        int displayId = SDLVideo.SDL_GetPrimaryDisplay();
        if (displayId == 0) {
            return 1.0f;
        }
        SDL_DisplayMode desktop = SDLVideo.SDL_GetDesktopDisplayMode(displayId);
        if (desktop == null) {
            return 1.0f;
        }
        return SdlInputState.sanitizePixelDensity(desktop.pixel_density());
    }

    private void syncFixedLogicalSize(long win) {
        if (win == 0L || pendingWidth <= 0 || pendingHeight <= 0) {
            return;
        }
        float density = pixelDensity;
        int targetLogicalW = SdlInputState.toLogicalSize(pendingWidth, density);
        int targetLogicalH = SdlInputState.toLogicalSize(pendingHeight, density);
        boolean[] alreadyMatches = {false};
        queryIntPair((w, h) -> SDLVideo.SDL_GetWindowSize(win, w, h),
                (curW, curH) -> alreadyMatches[0] = (curW == targetLogicalW && curH == targetLogicalH));
        if (alreadyMatches[0]) {
            return;
        }
        if (!SDLVideo.SDL_SetWindowSize(win, targetLogicalW, targetLogicalH)) {
            LOG.warn("按当前像素密度 {} 同步固定窗口逻辑尺寸 {}x{} 失败: {}",
                    density, targetLogicalW, targetLogicalH, SDLError.SDL_GetError());
            return;
        }
        refreshWindowMetrics();
    }

    private void refreshWindowMetrics() {
        long win = windowHandle;
        if (win == 0L) {
            return;
        }
        queryIntPair((w, h) -> SDLVideo.SDL_GetWindowSizeInPixels(win, w, h), (pw, ph) -> {
            if (pw > 0 && ph > 0) {
                pixelWidth = pw;
                pixelHeight = ph;
            }
        });
        pixelDensity = SdlInputState.sanitizePixelDensity(SDLVideo.SDL_GetWindowPixelDensity(win));
        refreshDisplayMetrics(win);
        refreshWindowPosition();
    }

    private void refreshDisplayMetrics(long win) {
        int displayId = win != 0L ? SDLVideo.SDL_GetDisplayForWindow(win) : 0;
        if (displayId == 0) {
            displayId = SDLVideo.SDL_GetPrimaryDisplay();
        }
        if (displayId == 0) {
            return;
        }
        SDL_DisplayMode desktop = SDLVideo.SDL_GetDesktopDisplayMode(displayId);
        if (desktop != null && desktop.w() > 0 && desktop.h() > 0) {
            desktopAspectRatio = (float) desktop.w() / (float) desktop.h();
        }
        SDL_DisplayMode activeMode = SDLVideo.SDL_GetCurrentDisplayMode(displayId);
        if (activeMode == null) {
            activeMode = desktop;
        }
        if (activeMode != null) {
            double hz = resolveRefreshRateHz(activeMode);
            if (hz > 0.0) {
                double prev = displayRefreshRateHz;
                displayRefreshRateHz = hz;
                if (Math.abs(hz - prev) > 0.01) {
                    presentationEpoch.incrementAndGet();
                }
            }
        }
    }

    private void applySwapIntervalNow(boolean enabled) {
        if (windowHandle == 0L || glContextHandle == 0L) {
            effectiveVsync = enabled;
            presentationEpoch.incrementAndGet();
            return;
        }
        boolean applied = SDLVideo.SDL_GL_SetSwapInterval(enabled ? 1 : 0);
        if (!applied) {
            LOG.warn("设置 SDL VSync={} 失败: {}", enabled, SDLError.SDL_GetError());
        }
        effectiveVsync = enabled && applied;
        presentationEpoch.incrementAndGet();
    }

    private static double resolveRefreshRateHz(SDL_DisplayMode mode) {
        int num = mode.refresh_rate_numerator();
        int den = mode.refresh_rate_denominator();
        if (num > 0 && den > 0) {
            return (double) num / (double) den;
        }
        float hz = mode.refresh_rate();
        return hz > 0.0f ? hz : 0.0;
    }

    private void refreshWindowPosition() {
        long win = windowHandle;
        if (win == 0L) {
            return;
        }
        queryIntPair((x, y) -> SDLVideo.SDL_GetWindowPosition(win, x, y), (x, y) -> {
            windowX = x;
            windowY = y;
        });
    }

    private void onWindowMetricsChanged(boolean markResized, boolean syncFixedSize) {
        refreshWindowMetrics();
        if (syncFixedSize && !actualFullscreen && !fullscreen && !resizable) {
            syncFixedLogicalSize(windowHandle);
        }
        reapplyTextInputAreaIfActive(windowHandle);
        if (markResized) {
            resized.set(true);
        }
    }

    private void dispatchEvent(SDL_Event event) {
        int type = event.type();
        if (type == SDLEvents.SDL_EVENT_QUIT) {
            closeRequested = true;
            return;
        }
        if (type >= SDLEvents.SDL_EVENT_WINDOW_FIRST && type <= SDLEvents.SDL_EVENT_WINDOW_LAST) {
            dispatchWindowEvent(type, event.window());
            return;
        }
        switch (type) {
            case SDLEvents.SDL_EVENT_MOUSE_MOTION -> {
                SDL_MouseMotionEvent motion = event.motion();
                if (!matchesWindow(motion.windowID())) {
                    return;
                }
                float density = pixelDensity;
                inputState.onMouseMotion(
                        SdlInputState.toPhysical(motion.x(), density),
                        SdlInputState.toPhysical(motion.y(), density),
                        SdlInputState.toPhysical(motion.xrel(), density),
                        SdlInputState.toPhysical(motion.yrel(), density),
                        motion.timestamp()
                );
            }
            case SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN,
                 SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP -> {
                SDL_MouseButtonEvent button = event.button();
                if (!matchesWindow(button.windowID())) {
                    return;
                }
                float density = pixelDensity;
                inputState.onMouseButton(
                        Byte.toUnsignedInt(button.button()),
                        button.down(),
                        SdlInputState.toPhysical(button.x(), density),
                        SdlInputState.toPhysical(button.y(), density),
                        button.timestamp()
                );
            }
            case SDLEvents.SDL_EVENT_MOUSE_WHEEL -> {
                SDL_MouseWheelEvent wheel = event.wheel();
                if (!matchesWindow(wheel.windowID())) {
                    return;
                }
                float density = pixelDensity;
                float wheelY = wheel.direction() == SDLMouse.SDL_MOUSEWHEEL_FLIPPED ? -wheel.y() : wheel.y();
                inputState.onMouseWheel(
                        wheelY,
                        SdlInputState.toPhysical(wheel.mouse_x(), density),
                        SdlInputState.toPhysical(wheel.mouse_y(), density),
                        wheel.timestamp()
                );
            }
            case SDLEvents.SDL_EVENT_TEXT_EDITING -> {
                SDL_TextEditingEvent edit = event.edit();
                if (matchesWindow(edit.windowID()) && isLocalTextInputActive()) {
                    inputState.onTextEditing(edit.textString(), edit.start());
                }
            }
            case SDLEvents.SDL_EVENT_TEXT_EDITING_CANDIDATES -> {
                SDL_TextEditingCandidatesEvent candEvent = event.edit_candidates();
                if (!matchesWindow(candEvent.windowID()) || !isLocalTextInputActive()) {
                    return;
                }
                int count = candEvent.num_candidates();
                PointerBuffer ptrs = candEvent.candidates();
                List<String> list = List.of();
                if (count > 0 && ptrs != null) {
                    int limit = Math.min(count, ptrs.remaining());
                    list = new ArrayList<>(limit);
                    for (int i = 0; i < limit; i++) {
                        long addr = ptrs.get(i);
                        list.add(addr != 0L ? MemoryUtil.memUTF8(addr) : "");
                    }
                }
                inputState.onTextEditingCandidates(list, candEvent.selected_candidate(), candEvent.horizontal());
            }
            case SDLEvents.SDL_EVENT_TEXT_INPUT -> {
                if (matchesWindow(event.text().windowID()) && isLocalTextInputActive()) {
                    inputState.onTextInput(event.text().textString());
                }
            }
            case SDLEvents.SDL_EVENT_KEY_DOWN,
                 SDLEvents.SDL_EVENT_KEY_UP -> {
                SDL_KeyboardEvent keyEvent = event.key();
                if (!matchesWindow(keyEvent.windowID())) {
                    return;
                }
                int scancode = keyEvent.scancode();
                int keycode = keyEvent.key();
                short rawMod = keyEvent.mod();
                int unsignedMods = Short.toUnsignedInt(rawMod);
                boolean down = keyEvent.down();
                boolean repeat = keyEvent.repeat();
                WindowKeyEventFilter filter = keyEventFilter;
                if (filter != null && inputState.isExternalImeActive() && inputState.isTextInputEnabled()) {
                    long timestampMs = Long.divideUnsigned(keyEvent.timestamp(), 1_000_000L);
                    if (filter.onKeyEvent(scancode, keycode, unsignedMods, down, repeat, timestampMs)) {
                        inputState.onKeyConsumedByExternalIme(scancode, keycode, unsignedMods, down, keyEvent.timestamp());
                        return;
                    }
                }
                int translatedKey = down
                        ? SDLKeyboard.SDL_GetKeyFromScancode(scancode, rawMod, false)
                        : keycode;
                inputState.onKeyEvent(
                        scancode,
                        keycode,
                        translatedKey,
                        unsignedMods,
                        down,
                        repeat,
                        keyEvent.timestamp()
                );
            }
            case SDLEvents.SDL_EVENT_DISPLAY_CURRENT_MODE_CHANGED,
                 SDLEvents.SDL_EVENT_DISPLAY_DESKTOP_MODE_CHANGED -> {
                refreshWindowMetrics();
                presentationEpoch.incrementAndGet();
            }
            default -> {
            }
        }
    }

    private void dispatchWindowEvent(int type, SDL_WindowEvent windowEvent) {
        if (!matchesWindow(windowEvent.windowID())) {
            return;
        }
        switch (type) {
            case SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED -> closeRequested = true;
            case SDLEvents.SDL_EVENT_WINDOW_FOCUS_GAINED -> {
                focused = true;
                inputState.onFocusChanged(true);
                if (!isLocalTextInputActive()) {
                    ensureTextInputDisabledNow(windowHandle, IS_WINDOWS);
                }
            }
            case SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST -> {
                focused = false;
                inputState.onFocusChanged(false);
            }
            case SDLEvents.SDL_EVENT_WINDOW_MINIMIZED -> {
                minimized = true;
                visible = false;
            }
            case SDLEvents.SDL_EVENT_WINDOW_RESTORED -> {
                minimized = false;
                visible = true;
                refreshWindowMetrics();
                presentationEpoch.incrementAndGet();
            }
            case SDLEvents.SDL_EVENT_WINDOW_SHOWN -> visible = true;
            case SDLEvents.SDL_EVENT_WINDOW_HIDDEN -> visible = false;
            case SDLEvents.SDL_EVENT_WINDOW_EXPOSED -> {
                visible = true;
                exposed.set(true);
            }
            case SDLEvents.SDL_EVENT_WINDOW_MOVED -> {
                windowX = windowEvent.data1();
                windowY = windowEvent.data2();
            }
            case SDLEvents.SDL_EVENT_WINDOW_RESIZED,
                 SDLEvents.SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED ->
                onWindowMetricsChanged(true, false);
            case SDLEvents.SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED -> onWindowMetricsChanged(true, true);
            case SDLEvents.SDL_EVENT_WINDOW_DISPLAY_CHANGED -> {
                refreshWindowMetrics();
                presentationEpoch.incrementAndGet();
            }
            case SDLEvents.SDL_EVENT_WINDOW_ENTER_FULLSCREEN -> {
                actualFullscreen = true;
                onWindowMetricsChanged(false, false);
                presentationEpoch.incrementAndGet();
            }
            case SDLEvents.SDL_EVENT_WINDOW_LEAVE_FULLSCREEN -> {
                actualFullscreen = false;
                onWindowMetricsChanged(false, false);
                presentationEpoch.incrementAndGet();
            }
            case SDLEvents.SDL_EVENT_WINDOW_MOUSE_ENTER -> inputState.setMouseInside(true);
            case SDLEvents.SDL_EVENT_WINDOW_MOUSE_LEAVE -> inputState.setMouseInside(false);
            default -> {
            }
        }
    }

    private boolean isLocalTextInputActive() {
        return inputState.isTextInputEnabled() && !inputState.isExternalImeActive();
    }

    private static void forEachFullscreenMode(int displayId, Consumer<SDL_DisplayMode> consumer) {
        forEachFullscreenMode(displayId, consumer, null);
    }

    private static void forEachFullscreenMode(int displayId, Consumer<SDL_DisplayMode> consumer, @Nullable Runnable beforeFree) {
        PointerBuffer nativeModes = SDLVideo.SDL_GetFullscreenDisplayModes(displayId);
        if (nativeModes == null) {
            return;
        }
        try {
            for (int i = 0; i < nativeModes.remaining(); i++) {
                long address = nativeModes.get(i);
                if (address != 0L) {
                    consumer.accept(SDL_DisplayMode.create(address));
                }
            }
            if (beforeFree != null) {
                beforeFree.run();
            }
        } finally {
            SDLStdinc.SDL_free(nativeModes);
        }
    }

    private static void queryIntPair(IntPairQuery query, IntPairConsumer consumer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer first = stack.mallocInt(1);
            IntBuffer second = stack.mallocInt(1);
            if (query.query(first, second)) {
                consumer.accept(first.get(0), second.get(0));
            }
        }
    }

    @FunctionalInterface
    private interface IntPairQuery { boolean query(IntBuffer first, IntBuffer second); }

    @FunctionalInterface
    private interface IntPairConsumer { void accept(int first, int second); }

    private boolean matchesWindow(int eventWindowId) {
        return eventWindowId == 0 || eventWindowId == windowId;
    }

    private void runOnVideoThread(Runnable action) {
        if (windowHandle == 0L || destroyed.get()) {
            return;
        }
        if (Thread.currentThread() == videoThread) {
            action.run();
        } else {
            pendingActions.add(action);
        }
    }

    private void drainPendingActions() {
        Runnable action;
        while ((action = pendingActions.poll()) != null) {
            action.run();
        }
    }

    private void restorePreviousContext(long prevWin, long prevCtx, boolean switchedToMain) {
        if (prevWin != 0L && prevCtx != 0L) {
            if (!SDLVideo.SDL_GL_MakeCurrent(prevWin, prevCtx)) {
                LOG.warn("恢复原 OpenGL 上下文失败: {}", SDLError.SDL_GetError());
            }
            GLCapabilities caps = glCapabilities;
            if (prevCtx == glContextHandle && caps != null) {
                GL.setCapabilities(caps);
            }
        } else if (switchedToMain) {
            releaseContext();
        }
    }

    private void destroyOnShutdown() {
        try {
            if (destroyed.get()) {
                return;
            }
            Thread current = Thread.currentThread();
            // SDL3 窗口、OpenGL 上下文与 SDL_Quit 只能在创建它们的视频/初始化线程上调用；
            // JVM shutdown hook 运行在独立线程中，跨线程销毁 Win32 HWND 或仍在绑定的 OpenGL 上下文会引发死锁，
            // 当窗口或 SDL 仍归属其他线程时直接交由操作系统在进程退出时回收。
            if ((windowHandle != 0L || glContextHandle != 0L) && videoThread != current) {
                destroyed.set(true);
                return;
            }
            if (sdlInitialized && sdlInitThread != current) {
                destroyed.set(true);
                return;
            }
            destroy();
        } catch (Throwable failure) {
            LOG.warn("JVM 关闭阶段清理 SDL 窗口资源失败", failure);
        }
    }

    private static VideoMode toVideoMode(SDL_DisplayMode mode) {
        float density = SdlInputState.sanitizePixelDensity(mode.pixel_density());
        int physW = Math.max(1, Math.round(mode.w() * density));
        int physH = Math.max(1, Math.round(mode.h() * density));
        int bpp = SDLPixels.SDL_BITSPERPIXEL(mode.format());
        if (bpp <= 0) {
            bpp = 32;
        }
        int hz = Math.round(mode.refresh_rate());
        return new VideoMode(physW, physH, bpp, hz);
    }

    private static @Nullable IconPixels selectBestIcon(@Nullable ByteBuffer @Nullable... icons) {
        if (icons == null || icons.length == 0) {
            return null;
        }
        ByteBuffer bestBuffer = null;
        int bestSide = 0;
        for (ByteBuffer buffer : icons) {
            if (buffer == null) {
                continue;
            }
            int remaining = buffer.remaining();
            if (remaining < 4 || (remaining & 3) != 0) {
                continue;
            }
            int pixelCount = remaining / 4;
            int side = (int) Math.round(Math.sqrt(pixelCount));
            if (side > 0 && side * side == pixelCount && side > bestSide) {
                bestSide = side;
                bestBuffer = buffer;
            }
        }
        if (bestBuffer == null) {
            return null;
        }
        byte[] copy = new byte[bestSide * bestSide * 4];
        ByteBuffer duplicate = bestBuffer.duplicate();
        duplicate.get(copy);
        return new IconPixels(bestSide, copy);
    }

    private record IconPixels(int side, byte[] rgba) {
    }

    private record TextInputArea(int pixelX, int pixelY, int pixelWidth, int pixelHeight, int cursorOffset) {
    }

}
