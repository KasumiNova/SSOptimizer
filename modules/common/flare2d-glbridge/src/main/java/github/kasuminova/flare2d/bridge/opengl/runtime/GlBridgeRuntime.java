package github.kasuminova.flare2d.bridge.opengl.runtime;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 宿主向 {@code flare2d-glbridge} 注入运行期开关、帧捕获回调与原生库路径解析器的入口。
 * 默认取值供独立单元测试使用，宿主在安装渲染队列前绑定实际配置来源。
 */
public final class GlBridgeRuntime {

    private static volatile BooleanSupplier loadingFinishedSupplier = () -> false;
    private static volatile boolean         spriteInstancedEnabled  = true;
    private static volatile boolean         spriteStatsEnabled;
    private static volatile boolean         forceModernPipelineOnIntel;
    private static volatile boolean         hardwareVsyncActive;

    private static volatile @Nullable Runnable frameCaptureCallback;

    private static volatile @Nullable Supplier<@Nullable Path> nativeLibraryResolver;

    private GlBridgeRuntime() {
    }

    public static void configureLoadingFinished(final BooleanSupplier supplier) {
        loadingFinishedSupplier = Objects.requireNonNull(supplier, "supplier");
    }

    public static void configureSpriteOptions(final boolean instancedEnabled, final boolean statsEnabled) {
        spriteInstancedEnabled = instancedEnabled;
        spriteStatsEnabled = statsEnabled;
    }

    public static void configureForceModernPipelineOnIntel(final boolean forceModern) {
        forceModernPipelineOnIntel = forceModern;
    }

    public static void setSpriteStatsEnabled(final boolean statsEnabled) {
        spriteStatsEnabled = statsEnabled;
    }

    public static void setHardwareVsyncActive(final boolean active) {
        hardwareVsyncActive = active;
    }

    public static void configureFrameCaptureCallback(final @Nullable Runnable callback) {
        frameCaptureCallback = callback;
    }

    public static void configureNativeLibraryResolver(final @Nullable Supplier<@Nullable Path> resolver) {
        nativeLibraryResolver = resolver;
    }

    public static boolean isLoadingFinished() {
        return loadingFinishedSupplier.getAsBoolean();
    }

    public static boolean isSpriteInstancedEnabled() {
        return spriteInstancedEnabled;
    }

    public static boolean isSpriteStatsEnabled() {
        return spriteStatsEnabled;
    }

    public static boolean isForceModernPipelineOnIntel() {
        return forceModernPipelineOnIntel;
    }

    public static boolean isHardwareVsyncActive() {
        return hardwareVsyncActive;
    }

    public static void fireFrameCapture() {
        final Runnable callback = frameCaptureCallback;
        if (callback != null) {
            callback.run();
        }
    }

    public static @Nullable Path resolveNativeLibrary() {
        final Supplier<@Nullable Path> resolver = nativeLibraryResolver;
        return resolver != null ? resolver.get() : null;
    }

}
