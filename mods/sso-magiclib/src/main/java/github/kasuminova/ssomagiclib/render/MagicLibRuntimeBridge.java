package github.kasuminova.ssomagiclib.render;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssomagiclib.pipeline.TrailBatchPlanner;
import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.pipeline.TrailGeometryExpander;
import github.kasuminova.ssomagiclib.render.direct.DirectTrailRenderer;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.concurrent.IntRangeConsumer;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 协调宿主并发调度器、渲染线程执行器与原生拖尾批量渲染器的运行期桥接层。
 */
public final class MagicLibRuntimeBridge {

    private static final Logger LOGGER = Logger.getLogger(MagicLibRuntimeBridge.class);

    private static final int STATE_UNINITIALIZED = 0;
    private static final int STATE_READY         = 1;
    private static final int STATE_FAILED        = 2;

    private static final RenderThreadExecutor FALLBACK_EXECUTOR = new RenderThreadExecutor() {

        @Override
        @Deprecated(forRemoval = true)
        public boolean isRenderThreadEnabled() {
            return false;
        }

        @Override
        public void submit(Runnable command) {
            Objects.requireNonNull(command, "command").run();
        }

        @Override
        public <T extends @Nullable Object> T invokeAndWait(Supplier<T> task) {
            return Objects.requireNonNull(task, "task").get();
        }

        @Override
        public void runAndWait(Runnable task) {
            Objects.requireNonNull(task, "task").run();
        }

        @Override
        public AutoCloseable registerTextureDeleteListener(IntConsumer listener) {
            return () -> {};
        }

        @Override
        public boolean isTexturePendingUpgrade(int textureId) {
            return false;
        }

    };

    private static final FrameRangeScheduler FALLBACK_SCHEDULER = new FrameRangeScheduler() {

        @Override
        public int workerCount() {
            return 1;
        }

        @Override
        public void executeRanges(int count, int minGrain, IntRangeConsumer consumer) {
            if (count <= 0) {
                return;
            }
            if (minGrain < 1) {
                throw new IllegalArgumentException("minGrain must be >= 1, got " + minGrain);
            }
            Objects.requireNonNull(consumer, "consumer").accept(0, count);
        }

    };

    private static volatile RenderThreadExecutor renderThreadExecutor = FALLBACK_EXECUTOR;
    private static volatile FrameRangeScheduler  frameRangeScheduler  = FALLBACK_SCHEDULER;

    private static volatile @Nullable FlareDevice flareDevice;
    private static volatile @Nullable FlareGlHost flareHost;

    private static final TrailFrameData.Pool FRAME_POOL    = new TrailFrameData.Pool();
    private static final TrailBatchPlanner   BATCH_PLANNER = new TrailBatchPlanner();

    private static volatile int rendererState         = STATE_UNINITIALIZED;
    private static volatile int cachedMaxTextureSlots = 16;

    private static volatile @Nullable DirectTrailRenderer directRenderer;

    private MagicLibRuntimeBridge() {
    }

    public static void setRenderThreadExecutor(@Nullable RenderThreadExecutor executor) {
        renderThreadExecutor = executor != null ? executor : FALLBACK_EXECUTOR;
    }

    public static RenderThreadExecutor renderThreadExecutor() {
        return renderThreadExecutor;
    }

    public static void setFrameRangeScheduler(@Nullable FrameRangeScheduler scheduler) {
        frameRangeScheduler = scheduler != null ? scheduler : FALLBACK_SCHEDULER;
    }

    public static FrameRangeScheduler frameRangeScheduler() {
        return frameRangeScheduler;
    }

    public static void setFlareDevice(@Nullable FlareDevice device) {
        flareDevice = device;
    }

    public static @Nullable FlareDevice flareDevice() {
        return flareDevice;
    }

    public static void setFlareHost(@Nullable FlareGlHost host) {
        flareHost = host;
    }

    public static @Nullable FlareGlHost flareHost() {
        return flareHost;
    }

    public static boolean ensureRendererReady() {
        int state = rendererState;
        if (state == STATE_READY) {
            return true;
        }
        if (state == STATE_FAILED) {
            return false;
        }
        return initializeRenderer();
    }

    private static synchronized boolean initializeRenderer() {
        int state = rendererState;
        if (state == STATE_READY) {
            return true;
        }
        if (state == STATE_FAILED) {
            return false;
        }
        DirectTrailRenderer renderer = new DirectTrailRenderer(
                FRAME_POOL, flareHost, MagicLibRuntimeBridge::markRendererFailed);
        try {
            boolean ok = renderThreadExecutor.invokeAndWait(renderer::initialize);
            if (ok) {
                directRenderer = renderer;
                cachedMaxTextureSlots = renderer.maxTextureSlots();
                rendererState = STATE_READY;
                return true;
            }
            rendererState = STATE_FAILED;
            return false;
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-MagicLib] 初始化拖尾批量渲染器异常，将退回 MagicLib 原版路径", failure);
            rendererState = STATE_FAILED;
            return false;
        }
    }

    public static TrailFrameData acquireFrame(float llx, float lly, float visibleWidth, float visibleHeight,
                                              boolean everythingNearViewport) {
        return FRAME_POOL.acquire(llx, lly, visibleWidth, visibleHeight, everythingNearViewport);
    }

    public static void releaseFrame(TrailFrameData data) {
        FRAME_POOL.release(data);
    }

    public static void planExpandAndSubmit(@Nullable TrailFrameData data) {
        if (data == null) {
            return;
        }
        if (data.trailCount() <= 0) {
            FRAME_POOL.release(data);
            return;
        }
        DirectTrailRenderer renderer = directRenderer;
        if (renderer == null || rendererState != STATE_READY) {
            FRAME_POOL.release(data);
            return;
        }
        try {
            BATCH_PLANNER.plan(data, cachedMaxTextureSlots);
            TrailGeometryExpander.expandAll(data, frameRangeScheduler);
            renderThreadExecutor.submit(() -> renderer.renderFrameAndRecycle(data));
        } catch (RuntimeException | Error failure) {
            FRAME_POOL.release(data);
            throw failure;
        }
    }

    public static void markRendererFailed() {
        rendererState = STATE_FAILED;
        directRenderer = null;
    }

    public static synchronized void shutdownRenderer() {
        DirectTrailRenderer renderer = directRenderer;
        directRenderer = null;
        rendererState = STATE_UNINITIALIZED;
        if (renderer != null) {
            try {
                renderThreadExecutor.runAndWait(renderer::destroy);
            } catch (RuntimeException | Error failure) {
                LOGGER.warn("[SSO-MagicLib] 释放拖尾批量渲染器显存资源失败", failure);
            }
        }
    }

}
