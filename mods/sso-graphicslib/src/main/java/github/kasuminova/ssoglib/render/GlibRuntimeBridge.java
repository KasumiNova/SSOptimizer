package github.kasuminova.ssoglib.render;

import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL30;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 零反射桥接 ShaderLib 内部静态状态与模板 Renderbuffer 生命周期跟踪，
 * 避免 LaunchClassLoader 直接引用沙盒加载器中的 org.dark.shaders.* 类型。
 */
public final class GlibRuntimeBridge {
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

    private static volatile BooleanSupplier shadersEnabledGetter;
    private static volatile BooleanSupplier foregroundRenderedGetter;
    private static volatile BooleanConsumer foregroundRenderedSetter;
    private static volatile BooleanConsumer foregroundEmptySetter;
    private static volatile IntSupplier foregroundTextureGetter;
    private static volatile IntSupplier auxiliaryTextureGetter;

    private static final Map<Integer, TrackedRenderbuffer> trackedByFbo = new HashMap<>();

    private GlibRuntimeBridge() {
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
