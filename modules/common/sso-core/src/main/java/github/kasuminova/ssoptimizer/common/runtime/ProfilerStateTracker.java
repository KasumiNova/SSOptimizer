package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 跟踪原版 {@code com.fs.profiler.Profiler} 的开启状态，供并行渲染路径零反射判定准入条件。
 */
public final class ProfilerStateTracker {

    private static volatile boolean profilerEnabled;

    private ProfilerStateTracker() {
    }

    public static void setProfilerEnabled(final boolean enabled) {
        profilerEnabled = enabled;
    }

    public static boolean isProfilerEnabled() {
        return profilerEnabled;
    }

}
