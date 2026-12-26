package github.kasuminova.ssoglib.render;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.concurrent.IntRangeConsumer;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL30;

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
    public interface BooleanConsumer {
        void accept(boolean value);
    }

    @FunctionalInterface
    public interface IntSupplier {
        int getAsInt();
    }

    private record TrackedRenderbuffer(int rbId, int mode) {
    }

    private static final CopyOnWriteArrayList<IntConsumer> LOCAL_TEXTURE_DELETE_LISTENERS =
            new CopyOnWriteArrayList<>();

    private static final RenderThreadExecutor FALLBACK_EXECUTOR = new RenderThreadExecutor() {
        @Override
        public boolean isRenderThreadEnabled() {
            return false;
        }

        @Override
        public void submit(Runnable command) {
            Objects.requireNonNull(command, "command").run();
        }

        @Override
        public <T> T invokeAndWait(Supplier<T> task) {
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
    private static volatile FrameRangeScheduler frameRangeScheduler = FALLBACK_RANGE_SCHEDULER;
    private static volatile PolygonTriangulator polygonTriangulator;
    private static volatile FlareDevice flareDevice;
    private static volatile FlareGlHost flareHost;
    private static volatile BooleanSupplier shadersEnabledGetter;
    private static volatile BooleanSupplier foregroundRenderedGetter;
    private static volatile BooleanConsumer foregroundRenderedSetter;
    private static volatile BooleanConsumer foregroundEmptySetter;
    private static volatile IntSupplier foregroundTextureGetter;
    private static volatile IntSupplier auxiliaryTextureGetter;
    private static volatile BooleanSupplier firstScreenCopyGetter;
    private static volatile BooleanConsumer firstScreenCopySetter;

    private static final AtomicInteger TEXTURE_EPOCH = new AtomicInteger(1);
    private static final Map<Integer, TrackedRenderbuffer> trackedByFbo = new HashMap<>();

    private GlibRuntimeBridge() {
    }

    public static void setRenderThreadExecutor(RenderThreadExecutor executor) {
        renderThreadExecutor = executor != null ? executor : FALLBACK_EXECUTOR;
    }

    public static RenderThreadExecutor renderThreadExecutor() {
        return renderThreadExecutor;
    }

    public static void setFrameRangeScheduler(FrameRangeScheduler scheduler) {
        frameRangeScheduler = scheduler != null ? scheduler : FALLBACK_RANGE_SCHEDULER;
    }

    public static FrameRangeScheduler frameRangeScheduler() {
        return frameRangeScheduler;
    }

    public static void setPolygonTriangulator(PolygonTriangulator triangulator) {
        polygonTriangulator = triangulator;
    }

    public static PolygonTriangulator polygonTriangulator() {
        return polygonTriangulator;
    }

    public static void setFlareDevice(FlareDevice device) {
        flareDevice = device;
    }

    public static FlareDevice flareDevice() {
        return flareDevice;
    }

    public static void setFlareHost(FlareGlHost host) {
        flareHost = host;
    }

    public static FlareGlHost flareHost() {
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
     * 在非分离模式下，直接调用原生 GL11.glDeleteTextures 前同步触发本地监听，确保 Bindless 常驻句柄先释放。
     * 分离模式下删除命令经 bridge.opengl.GL11 入队，由本体在渲染线程真正删除前触发。
     */
    public static void notifyDirectTextureDeleteIfSync(int textureId) {
        if (textureId <= 0 || renderThreadExecutor.isRenderThreadEnabled() || LOCAL_TEXTURE_DELETE_LISTENERS.isEmpty()) {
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
        if (tracked.mode == 0) {
            GL30.glDeleteRenderbuffers(tracked.rbId);
        } else if (tracked.mode == 1) {
            ARBFramebufferObject.glDeleteRenderbuffers(tracked.rbId);
        } else {
            EXTFramebufferObject.glDeleteRenderbuffersEXT(tracked.rbId);
        }
    }
}
