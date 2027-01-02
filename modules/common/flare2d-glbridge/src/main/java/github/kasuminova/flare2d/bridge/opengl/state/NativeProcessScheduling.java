package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeNativeRuntime;
import github.kasuminova.ssoptimizer.util.jvm.ProcessSchedulingInfo;
import github.kasuminova.ssoptimizer.util.jvm.ProcessSchedulingProbe;
import org.apache.log4j.Logger;

import java.util.Locale;

/**
 * 进程亲和性、进程优先级、Windows EcoQoS 与当前线程 OS 优先级的跨平台探测入口。
 * Windows 使用 render 原生模块查询 Win32 API；Linux 走 {@link ProcessSchedulingProbe} 读取 procfs。
 */
public final class NativeProcessScheduling {
    private static final Logger LOGGER = Logger.getLogger(NativeProcessScheduling.class);
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static volatile boolean nativeLoaded;
    private static volatile boolean nativeProbeBroken;

    private NativeProcessScheduling() {
    }

    public static ProcessSchedulingInfo queryProcessScheduling() {
        if (!IS_WINDOWS) {
            return ProcessSchedulingProbe.sampleLinuxProcess();
        }
        if (!ensureNativeAvailable()) {
            return ProcessSchedulingInfo.EMPTY;
        }
        try {
            final String[] fields = nativeQueryProcessScheduling();
            if (fields == null || fields.length < 4) {
                return ProcessSchedulingInfo.EMPTY;
            }
            int cores = -1;
            if (fields[1] != null && !fields[1].isEmpty()) {
                try {
                    cores = Integer.parseInt(fields[1]);
                } catch (final NumberFormatException e) {
                    LOGGER.warn("[SSOptimizer] 解析进程亲和性核数失败: " + fields[1], e);
                }
            }
            return new ProcessSchedulingInfo(fields[0], cores, fields[2], fields[3]);
        } catch (final UnsatisfiedLinkError e) {
            nativeProbeBroken = true;
            LOGGER.warn("[SSOptimizer] 原生进程调度信息探测符号链接失败，后续将跳过 Windows 调度采集", e);
            return ProcessSchedulingInfo.EMPTY;
        }
    }

    public static String queryCurrentThreadPriority() {
        if (!IS_WINDOWS) {
            return ProcessSchedulingProbe.sampleLinuxCurrentThreadPriority();
        }
        final int javaPriority = Thread.currentThread().getPriority();
        if (!ensureNativeAvailable()) {
            return "java=" + javaPriority;
        }
        try {
            final int osPriority = nativeQueryCurrentThreadPriority();
            if (osPriority == Integer.MIN_VALUE) {
                return "java=" + javaPriority;
            }
            return formatWin32ThreadPriority(osPriority) + ",java=" + javaPriority;
        } catch (final UnsatisfiedLinkError e) {
            nativeProbeBroken = true;
            LOGGER.warn("[SSOptimizer] 原生线程优先级探测符号链接失败，退回 Java 优先级", e);
            return "java=" + javaPriority;
        }
    }

    private static boolean ensureNativeAvailable() {
        if (nativeProbeBroken) {
            return false;
        }
        if (!nativeLoaded) {
            if (!GlBridgeNativeRuntime.isLoaded()) {
                return false;
            }
            nativeLoaded = true;
        }
        return true;
    }

    private static String formatWin32ThreadPriority(final int osPriority) {
        final String label = switch (osPriority) {
            case -15 -> "IDLE";
            case -2 -> "LOWEST";
            case -1 -> "BELOW_NORMAL";
            case 0 -> "NORMAL";
            case 1 -> "ABOVE_NORMAL";
            case 2 -> "HIGHEST";
            case 15 -> "TIME_CRITICAL";
            default -> "OS";
        };
        return label + "(" + osPriority + ")";
    }

    private static native String[] nativeQueryProcessScheduling();

    private static native int nativeQueryCurrentThreadPriority();
}
