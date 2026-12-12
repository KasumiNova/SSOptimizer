package github.kasuminova.ssoptimizer.common.render.asm;

import github.kasuminova.ssoptimizer.asm.render.ClassDefinitionRedirector;
import github.kasuminova.ssoptimizer.asm.render.RenderThreadRedirector;
import github.kasuminova.ssoptimizer.asm.render.UrlClassDefinition;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import net.minecraft.launchwrapper.IClassTransformer;
import org.apache.log4j.Logger;

/**
 * Launch 域中的 OpenGL 调用和 JDK 类定义调用需要按字节码指令改写，Mixin 无法逐类声明开放的调用方集合。
 */
public final class RenderThreadRedirectTransformer implements IClassTransformer {
    private static final Logger LOGGER = Logger.getLogger(RenderThreadRedirectTransformer.class);

    private static final ThreadLocal<Boolean> IN_FLIGHT = new ThreadLocal<>();
    private static final ThreadLocal<ClassLoader> DEFINING_LOADER = new ThreadLocal<>();

    public RenderThreadRedirectTransformer() {
    }

    public static ClassLoader enterDefiningLoader(final ClassLoader loader) {
        final ClassLoader previous = DEFINING_LOADER.get();
        if (loader != null) {
            DEFINING_LOADER.set(loader);
        } else {
            DEFINING_LOADER.remove();
        }
        return previous;
    }

    public static void exitDefiningLoader(final ClassLoader previous) {
        if (previous != null) {
            DEFINING_LOADER.set(previous);
        } else {
            DEFINING_LOADER.remove();
        }
    }

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) {
            return null;
        }
        final boolean redirectGl = RenderThreadMode.isEnabled();
        if (!redirectGl && !UrlClassDefinition.hasClassNormalizer()) return basicClass;

        String className = transformedName != null ? transformedName : name;
        if (className == null) {
            return basicClass;
        }

        if (IN_FLIGHT.get() != null) {
            return basicClass;
        }
        IN_FLIGHT.set(Boolean.TRUE);
        try {
            final byte[] redirected = RenderThreadRedirector.redirect(className, basicClass);
            final ClassLoader activeLoader = DEFINING_LOADER.get();
            final ClassLoader headerLoader = activeLoader != null ? activeLoader : getClass().getClassLoader();
            return ClassDefinitionRedirector.rewrite(redirected, headerLoader);
        } catch (Throwable t) {
            LOGGER.error("[SSOptimizer] GL 重定向改写失败（该类保持原字节）: " + className, t);
            return basicClass;
        } finally {
            IN_FLIGHT.remove();
        }
    }
}
