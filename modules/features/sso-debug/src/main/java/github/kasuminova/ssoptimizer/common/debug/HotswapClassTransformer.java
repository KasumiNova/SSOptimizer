package github.kasuminova.ssoptimizer.common.debug;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 仅在已加载类重定义（HotSwap / {@code redefineClasses}）期间介入的类变换器。
 * 常规类加载路径（{@code classBeingRedefined == null}）直接返回 {@code null}，不干扰类加载流程。
 */
public final class HotswapClassTransformer implements ClassFileTransformer {

    private static final Logger LOGGER = Logger.getLogger(HotswapClassTransformer.class);

    static final List<String> EXCLUDED_PREFIXES = List.of(
            "java/",
            "jdk/",
            "sun/",
            "javax/",
            "org/lwjgl/",
            "org/spongepowered/",
            "com/llamalad7/mixinextras/",
            "net/minecraft/launchwrapper/",
            "com/gtnewhorizons/retrofuturabootstrap/",
            "github/kasuminova/flare2d/bridge/opengl/",
            "github/kasuminova/ssoptimizer/util/",
            "ssoptimizer/standalone/"
    );

    private final ClassLoader targetLoader;

    private final ThreadLocal<@Nullable Boolean> inFlight = new ThreadLocal<>();

    private volatile BytecodeTransformPipeline pipeline;

    public HotswapClassTransformer(final ClassLoader targetLoader, final BytecodeTransformPipeline pipeline) {
        this.targetLoader = Objects.requireNonNull(targetLoader, "targetLoader");
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
    }

    public void updatePipeline(final BytecodeTransformPipeline pipeline) {
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
    }

    public ClassLoader targetLoader() {
        return targetLoader;
    }

    @Override
    public byte @Nullable [] transform(final @Nullable ClassLoader loader,
                                       final @Nullable String className,
                                       final @Nullable Class<?> classBeingRedefined,
                                       final @Nullable ProtectionDomain protectionDomain,
                                       final byte @Nullable [] classfileBuffer) {
        if (classBeingRedefined == null) {
            return null;
        }
        if (loader != targetLoader || className == null || classfileBuffer == null) {
            return null;
        }
        if (isExcluded(className)) {
            return null;
        }
        if (Boolean.TRUE.equals(inFlight.get())) {
            return null;
        }
        inFlight.set(Boolean.TRUE);
        try {
            final BytecodeTransformPipeline current = this.pipeline;
            final byte[] transformed = current.transform(className, classfileBuffer);
            if (transformed == null || transformed == classfileBuffer || Arrays.equals(transformed, classfileBuffer)) {
                return null;
            }
            LOGGER.info("[SSOptimizer] HotSwap 重新变换已加载类: " + className);
            return transformed;
        } catch (final Throwable t) {
            LOGGER.warn("[SSOptimizer] HotSwap 重新变换已加载类失败，保持原始字节: " + className, t);
            return null;
        } finally {
            inFlight.remove();
        }
    }

    private static boolean isExcluded(final String internalName) {
        for (String prefix : EXCLUDED_PREFIXES) {
            if (internalName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

}
