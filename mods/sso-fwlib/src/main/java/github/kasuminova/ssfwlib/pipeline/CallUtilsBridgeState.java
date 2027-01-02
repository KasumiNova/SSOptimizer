package github.kasuminova.ssfwlib.pipeline;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

public final class CallUtilsBridgeState {

    private static final Logger LOGGER           = Logger.getLogger(CallUtilsBridgeState.class);
    private static final String CALL_UTILS_CLASS = "fw.lib.calllib.CallUtils";

    private static volatile boolean enabled;
    private static volatile boolean transformed;

    private static volatile @Nullable RuntimeSymbolTranslator symbolTranslator;

    private static volatile @Nullable ClassLoader modClassLoader;

    private static volatile List<String> unhandledNativeMethods = List.of();

    private CallUtilsBridgeState() {
    }

    public static void enable(final RuntimeSymbolTranslator translator) {
        symbolTranslator = Objects.requireNonNull(translator, "translator");
        enabled = true;
        transformed = false;
        unhandledNativeMethods = List.of();
        FwCallBridge.clearCaches();
    }

    public static void disable() {
        enabled = false;
        symbolTranslator = null;
        transformed = false;
        unhandledNativeMethods = List.of();
        FwCallBridge.clearCaches();
    }

    public static RuntimeSymbolTranslator requireTranslator() {
        final RuntimeSymbolTranslator translator = symbolTranslator;
        if (translator == null) {
            throw new IllegalStateException("SSO-FWLib dev 桥接符号翻译器尚未初始化");
        }
        return translator;
    }

    public static void updateCallerClass(final @Nullable Class<?> callerClass) {
        if (callerClass == null) {
            return;
        }
        final ClassLoader loader = callerClass.getClassLoader();
        if (loader != null) {
            modClassLoader = loader;
        }
    }

    public static @Nullable ClassLoader modClassLoader() {
        return modClassLoader;
    }

    public static void recordTransform(final int replacedCount, final List<String> unknownNatives) {
        transformed = true;
        unhandledNativeMethods = List.copyOf(unknownNatives);
        if (unknownNatives.isEmpty()) {
            LOGGER.info("[SSO-FWLib] CallUtils 字节码接管完成: 已替换 " + replacedCount + " 个 native 方法");
        } else {
            LOGGER.warn("[SSO-FWLib] CallUtils 存在未接管的 native 方法 (" + unknownNatives.size()
                    + " 个): " + unknownNatives + "，将保留原始本地库加载");
        }
    }

    public static boolean shouldSkipNativeLoad(final String libraryPath, final @Nullable Class<?> callerClass) {
        updateCallerClass(callerClass);
        if (!enabled) {
            return false;
        }
        if (!transformed) {
            final ClassLoader loader = modClassLoader;
            if (loader != null) {
                try {
                    Class.forName(CALL_UTILS_CLASS, false, loader);
                } catch (final ClassNotFoundException missing) {
                    LOGGER.warn("[SSO-FWLib] 触发 CallUtils 预加载失败，保留本地库加载: " + libraryPath, missing);
                    return false;
                }
            }
        }
        if (!transformed) {
            LOGGER.warn("[SSO-FWLib] dev 模式下 CallUtils 尚未完成字节码接管，保留本地库加载: " + libraryPath);
            return false;
        }
        if (!unhandledNativeMethods.isEmpty()) {
            LOGGER.warn("[SSO-FWLib] CallUtils 含未覆盖的 native 方法 " + unhandledNativeMethods
                    + "，保留本地库加载: " + libraryPath);
            return false;
        }
        LOGGER.info("[SSO-FWLib] dev 模式已完整接管 CallUtils，跳过本地库加载: " + libraryPath);
        return true;
    }

}
