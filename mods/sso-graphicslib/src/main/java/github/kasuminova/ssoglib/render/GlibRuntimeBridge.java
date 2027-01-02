package github.kasuminova.ssoglib.render;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssoglib.render.direct.DirectGlibGlOps;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.concurrent.IntRangeConsumer;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 零反射桥接 ShaderLib 内部静态状态、渲染线程执行器与模板 Renderbuffer 生命周期，
 * 避免 LaunchClassLoader 直接引用沙盒加载器中的 org.dark.shaders.* 类型。
 */
public final class GlibRuntimeBridge {

    private static final Logger LOGGER = Logger.getLogger(GlibRuntimeBridge.class);

    @FunctionalInterface
    public interface BooleanConsumer { void accept(boolean value); }

    @FunctionalInterface
    public interface IntSupplier { int getAsInt(); }

    private record TrackedRenderbuffer(int rbId, int mode) {
    }

    private static final CopyOnWriteArrayList<IntConsumer> LOCAL_TEXTURE_DELETE_LISTENERS = new CopyOnWriteArrayList<>();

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
            return registerLocalTextureDeleteListener(listener);
        }

        @Override
        public boolean isTexturePendingUpgrade(int textureId) {
            return false;
        }

        @Override
        public void deleteTexture(int textureId) {
            DirectGlibGlOps.deleteTexture(textureId);
        }

    };

    private static final FrameRangeScheduler FALLBACK_RANGE_SCHEDULER = new FrameRangeScheduler() {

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
    private static volatile FrameRangeScheduler  frameRangeScheduler  = FALLBACK_RANGE_SCHEDULER;

    private static volatile @Nullable PolygonTriangulator polygonTriangulator;
    private static volatile @Nullable FlareDevice         flareDevice;
    private static volatile @Nullable FlareGlHost         flareHost;
    private static volatile @Nullable BooleanSupplier     shadersEnabledGetter;
    private static volatile @Nullable BooleanSupplier     foregroundRenderedGetter;
    private static volatile @Nullable BooleanConsumer     foregroundRenderedSetter;
    private static volatile @Nullable BooleanConsumer     foregroundEmptySetter;
    private static volatile @Nullable IntSupplier         foregroundTextureGetter;
    private static volatile @Nullable IntSupplier         auxiliaryTextureGetter;
    private static volatile @Nullable BooleanSupplier     firstScreenCopyGetter;
    private static volatile @Nullable BooleanConsumer     firstScreenCopySetter;

    private static final AtomicInteger TEXTURE_EPOCH = new AtomicInteger(1);

    private static final Map<Integer, TrackedRenderbuffer> trackedByFbo = new HashMap<>();

    private GlibRuntimeBridge() {
    }

    public static void setRenderThreadExecutor(@Nullable RenderThreadExecutor executor) {
        renderThreadExecutor = executor != null ? executor : FALLBACK_EXECUTOR;
    }

    public static RenderThreadExecutor renderThreadExecutor() {
        return renderThreadExecutor;
    }

    public static void setFrameRangeScheduler(@Nullable FrameRangeScheduler scheduler) {
        frameRangeScheduler = scheduler != null ? scheduler : FALLBACK_RANGE_SCHEDULER;
    }

    public static FrameRangeScheduler frameRangeScheduler() {
        return frameRangeScheduler;
    }

    public static void setPolygonTriangulator(@Nullable PolygonTriangulator triangulator) {
        polygonTriangulator = triangulator;
    }

    public static @Nullable PolygonTriangulator polygonTriangulator() {
        return polygonTriangulator;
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

    public static AutoCloseable registerLocalTextureDeleteListener(IntConsumer listener) {
        Objects.requireNonNull(listener, "listener");
        LOCAL_TEXTURE_DELETE_LISTENERS.add(listener);
        AtomicBoolean closed = new AtomicBoolean(false);
        return () -> {
            if (closed.compareAndSet(false, true)) {
                LOCAL_TEXTURE_DELETE_LISTENERS.remove(listener);
            }
        };
    }

    /**
     * 在当前渲染模式下安全删除纹理对象，并在删除前通知已注册的纹理删除监听器释放 Bindless 句柄。
     */
    public static void deleteTexture(int textureId) {
        if (textureId <= 0) {
            return;
        }
        RenderThreadExecutor executor = renderThreadExecutor;
        if (executor == FALLBACK_EXECUTOR) {
            notifyDirectTextureDeleteIfSync(textureId);
        }
        executor.deleteTexture(textureId);
    }

    public static float displayPixelScaleFactor() {
        return renderThreadExecutor.displayPixelScaleFactor();
    }

    public static boolean isNpotTextureSupported() {
        FlareDevice device = flareDevice;
        if (device != null) {
            return renderThreadExecutor.invokeAndWait(() -> device.capabilities().npotTexture());
        }
        return renderThreadExecutor.invokeAndWait(DirectGlibGlOps::probeNpotTextureSupport);
    }

    public static int makeTrackedFramebuffer(int attachment, int texture, int texWidth, int texHeight, int mipLevel) {
        long packed = renderThreadExecutor.invokeAndWait(
                () -> DirectGlibGlOps.makeTrackedFramebuffer(attachment, texture, texWidth, texHeight, mipLevel));
        if (packed == 0L) {
            return 0;
        }
        int fboId = (int) (packed >>> 32);
        int rbId = (int) packed;
        trackRenderbuffer(fboId, rbId, 0);
        return fboId;
    }

    /**
     * 在非分离模式下，直接调用原生纹理删除前同步触发本地监听，确保 Bindless 常驻句柄先释放。
     * 分离模式下删除命令经 bridge.opengl.GL11 入队，由本体在渲染线程真正删除前触发。
     */
    public static void notifyDirectTextureDeleteIfSync(int textureId) {
        if (textureId <= 0 || renderThreadExecutor != FALLBACK_EXECUTOR || LOCAL_TEXTURE_DELETE_LISTENERS.isEmpty()) {
            return;
        }
        for (IntConsumer listener : LOCAL_TEXTURE_DELETE_LISTENERS) {
            try {
                listener.accept(textureId);
            } catch (RuntimeException | Error failure) {
                LOGGER.warn("[SSO-GraphicsLib] 纹理删除前本地监听执行失败: textureId=" + textureId, failure);
            }
        }
    }

    public static int textureEpoch() {
        return TEXTURE_EPOCH.get();
    }

    public static void bumpTextureEpoch() {
        TEXTURE_EPOCH.incrementAndGet();
    }

    public static void bindShaderLibState(BooleanSupplier shadersEnabled,
                                          BooleanSupplier renderedGetter,
                                          BooleanConsumer renderedSetter,
                                          BooleanConsumer emptySetter,
                                          IntSupplier foregroundTexGetter,
                                          IntSupplier auxiliaryTexGetter) {
        shadersEnabledGetter = shadersEnabled;
        foregroundRenderedGetter = renderedGetter;
        foregroundRenderedSetter = renderedSetter;
        foregroundEmptySetter = emptySetter;
        foregroundTextureGetter = foregroundTexGetter;
        auxiliaryTextureGetter = auxiliaryTexGetter;
    }

    public static void bindScreenCopyState(BooleanSupplier firstFrameGetter,
                                           BooleanConsumer firstFrameSetter) {
        firstScreenCopyGetter = firstFrameGetter;
        firstScreenCopySetter = firstFrameSetter;
    }

    public static boolean consumeFirstScreenCopy() {
        BooleanSupplier getter = firstScreenCopyGetter;
        if (getter != null && getter.getAsBoolean()) {
            BooleanConsumer setter = firstScreenCopySetter;
            if (setter != null) {
                setter.accept(false);
            }
            return true;
        }
        return false;
    }

    public static boolean isShadersEnabled() {
        BooleanSupplier getter = shadersEnabledGetter;
        return getter != null && getter.getAsBoolean();
    }

    public static boolean isBridgeReady() {
        return foregroundRenderedGetter != null
                && foregroundRenderedSetter != null
                && foregroundEmptySetter != null
                && foregroundTextureGetter != null
                && auxiliaryTextureGetter != null;
    }

    public static boolean isForegroundRendered() {
        BooleanSupplier getter = foregroundRenderedGetter;
        return getter != null && getter.getAsBoolean();
    }

    public static void markForegroundState(boolean rendered, boolean empty) {
        BooleanConsumer emptySetter = foregroundEmptySetter;
        BooleanConsumer renderedSetter = foregroundRenderedSetter;
        if (emptySetter != null) {
            emptySetter.accept(empty);
        }
        if (renderedSetter != null) {
            renderedSetter.accept(rendered);
        }
    }

    public static int getForegroundTextureId() {
        IntSupplier getter = foregroundTextureGetter;
        return getter != null ? getter.getAsInt() : 0;
    }

    public static int getAuxiliaryTextureId() {
        IntSupplier getter = auxiliaryTextureGetter;
        return getter != null ? getter.getAsInt() : 0;
    }

    public static synchronized void trackRenderbuffer(int fboId, int rbId, int mode) {
        if (fboId == 0 || rbId == 0) {
            return;
        }
        TrackedRenderbuffer previous = trackedByFbo.put(fboId, new TrackedRenderbuffer(rbId, mode));
        if (previous != null && previous.rbId != rbId) {
            deleteRenderbuffer(previous);
        }
    }

    public static synchronized void releaseRenderbufferForFbo(int fboId) {
        if (fboId == 0) {
            return;
        }
        TrackedRenderbuffer tracked = trackedByFbo.remove(fboId);
        if (tracked != null) {
            deleteRenderbuffer(tracked);
        }
    }

    private static void deleteRenderbuffer(TrackedRenderbuffer tracked) {
        int rbId = tracked.rbId;
        renderThreadExecutor.submit(() -> DirectGlibGlOps.deleteRenderbuffer(rbId));
    }

}
