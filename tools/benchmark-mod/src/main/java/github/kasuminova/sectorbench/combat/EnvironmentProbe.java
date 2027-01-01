package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.sectorbench.metrics.BenchmarkReport;
import org.apache.log4j.Logger;
import org.json.JSONObject;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ATIMeminfo;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.NVXGpuMemoryInfo;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class EnvironmentProbe {
    private static final Logger LOG = Global.getLogger(EnvironmentProbe.class);
    private static final double BYTES_PER_MB = 1024.0 * 1024.0;

    private record VramSample(String provider, BenchmarkReport.VramMetricKind kind, long totalMb, long valueMb) {
    }

    private static final int MAX_GL_CAPTURE_ATTEMPTS = 3;

    private final List<GarbageCollectorMXBean> gcBeans;
    private final List<GarbageCollectorMXBean> pauseGcBeans;
    private final List<GarbageCollectorMXBean> cycleGcBeans;
    private final MemoryMXBean memoryBean;
    private final ThreadMXBean threadBean;
    private final boolean cpuTimeSupported;

    private volatile String glVendor = "Unknown";
    private volatile String glRenderer = "Unknown";
    private volatile String glVersion = "Unknown";
    private volatile String vramProvider = "N/A";
    private volatile BenchmarkReport.VramMetricKind vramKind = BenchmarkReport.VramMetricKind.UNAVAILABLE;
    private volatile long vramTotalMb = -1L;
    private volatile long vramStartValueMb = -1L;
    private volatile long vramEndValueMb = -1L;
    private volatile boolean glCaptured;
    private volatile boolean vramStartCaptured;
    private int glCaptureAttempts;

    public EnvironmentProbe() {
        this.gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
        this.pauseGcBeans = new ArrayList<>();
        this.cycleGcBeans = new ArrayList<>();
        for (GarbageCollectorMXBean bean : gcBeans) {
            if (isConcurrentCycleBean(bean.getName())) {
                cycleGcBeans.add(bean);
            } else {
                pauseGcBeans.add(bean);
            }
        }
        if (pauseGcBeans.isEmpty() && !cycleGcBeans.isEmpty()) {
            pauseGcBeans.addAll(cycleGcBeans);
            cycleGcBeans.clear();
        }
        this.memoryBean = ManagementFactory.getMemoryMXBean();
        this.threadBean = ManagementFactory.getThreadMXBean();
        boolean supported = false;
        try {
            supported = threadBean.isCurrentThreadCpuTimeSupported() && threadBean.isThreadCpuTimeEnabled();
        } catch (RuntimeException e) {
            LOG.warn("无法读取线程 CPU 时间支持状态", e);
        }
        this.cpuTimeSupported = supported;
    }

    public void captureGlOnFirstRender() {
        if ((glCaptured && vramStartCaptured) || glCaptureAttempts >= MAX_GL_CAPTURE_ATTEMPTS) {
            return;
        }
        glCaptureAttempts++;
        try {
            if (!glCaptured) {
                String vendor = safeGlString(GL11.GL_VENDOR);
                String renderer = safeGlString(GL11.GL_RENDERER);
                String version = safeGlString(GL11.GL_VERSION);
                glVendor = vendor;
                glRenderer = renderer;
                glVersion = version;
                if (!"Unknown".equals(vendor) || !"Unknown".equals(renderer) || !"Unknown".equals(version)) {
                    glCaptured = true;
                }
            }
            if (!vramStartCaptured && GLContext.getCapabilities() != null) {
                VramSample sample = queryVramSample();
                if (sample != null) {
                    vramProvider = sample.provider();
                    vramKind = sample.kind();
                    vramTotalMb = sample.totalMb();
                    vramStartValueMb = sample.valueMb();
                    vramEndValueMb = sample.valueMb();
                    vramStartCaptured = true;
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("读取 OpenGL 显卡与显存信息失败", e);
        }
    }

    public void captureEndVram() {
        try {
            VramSample sample = queryVramSample();
            if (sample != null) {
                if (vramKind == BenchmarkReport.VramMetricKind.UNAVAILABLE) {
                    vramProvider = sample.provider();
                    vramKind = sample.kind();
                    vramTotalMb = sample.totalMb();
                }
                vramEndValueMb = sample.valueMb();
            }
        } catch (RuntimeException e) {
            LOG.warn("读取结束阶段 OpenGL 显存信息失败", e);
        }
    }

    public long totalGcCount() {
        List<GarbageCollectorMXBean> beans = pauseGcBeans.isEmpty() ? gcBeans : pauseGcBeans;
        long sum = 0L;
        for (GarbageCollectorMXBean bean : beans) {
            long c = bean.getCollectionCount();
            if (c > 0L) {
                sum += c;
            }
        }
        return sum;
    }

    public long totalGcTimeMs() {
        List<GarbageCollectorMXBean> beans = pauseGcBeans.isEmpty() ? gcBeans : pauseGcBeans;
        long sum = 0L;
        for (GarbageCollectorMXBean bean : beans) {
            long t = bean.getCollectionTime();
            if (t > 0L) {
                sum += t;
            }
        }
        return sum;
    }

    public long totalGcCycleCount() {
        long sum = 0L;
        for (GarbageCollectorMXBean bean : cycleGcBeans) {
            long c = bean.getCollectionCount();
            if (c > 0L) {
                sum += c;
            }
        }
        return sum;
    }

    public long totalGcCycleTimeMs() {
        long sum = 0L;
        for (GarbageCollectorMXBean bean : cycleGcBeans) {
            long t = bean.getCollectionTime();
            if (t > 0L) {
                sum += t;
            }
        }
        return sum;
    }

    public Map<String, long[]> captureGcBeanCounters() {
        Map<String, long[]> counters = new LinkedHashMap<>();
        for (GarbageCollectorMXBean bean : gcBeans) {
            counters.put(bean.getName(), new long[] {
                    Math.max(0L, bean.getCollectionCount()),
                    Math.max(0L, bean.getCollectionTime())
            });
        }
        return counters;
    }

    public List<BenchmarkReport.GcBeanDelta> computeGcBeanDeltas(Map<String, long[]> start, Map<String, long[]> end) {
        List<BenchmarkReport.GcBeanDelta> deltas = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : end.entrySet()) {
            long[] startCounter = start.getOrDefault(entry.getKey(), new long[] {0L, 0L});
            long[] endCounter = entry.getValue();
            String name = entry.getKey();
            deltas.add(new BenchmarkReport.GcBeanDelta(
                    name,
                    (!cycleGcBeans.isEmpty() && isConcurrentCycleBean(name)) ? "CYCLE" : "PAUSE",
                    Math.max(0L, endCounter[0] - startCounter[0]),
                    Math.max(0L, endCounter[1] - startCounter[1])));
        }
        return List.copyOf(deltas);
    }

    static boolean isConcurrentCycleBean(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).contains("cycles");
    }

    public double heapUsedMb() {
        MemoryUsage usage = memoryBean.getHeapMemoryUsage();
        return usage.getUsed() / BYTES_PER_MB;
    }

    public double nonHeapUsedMb() {
        MemoryUsage usage = memoryBean.getNonHeapMemoryUsage();
        return Math.max(0L, usage.getUsed()) / BYTES_PER_MB;
    }

    public long currentThreadCpuTimeNanos() {
        if (!cpuTimeSupported) {
            return -1L;
        }
        return threadBean.getCurrentThreadCpuTime();
    }

    public boolean isVsyncEnabled() {
        return readVsyncSetting(Global.getSettings());
    }

    public int configuredMaxFps() {
        return readMaxFpsSetting(Global.getSettings());
    }

    public BenchmarkReport.EnvironmentSnapshot buildSnapshot() {
        SettingsAPI settings = Global.getSettings();
        RuntimeMXBean rt = ManagementFactory.getRuntimeMXBean();

        List<String> filteredFlags = new ArrayList<>();
        for (String arg : rt.getInputArguments()) {
            if (arg.startsWith("-Xms")
                    || arg.startsWith("-Xmx")
                    || arg.startsWith("-Xss")
                    || arg.startsWith("-XX:")
                    || arg.startsWith("--enable-")) {
                filteredFlags.add(arg);
            }
        }

        List<String> gcNames = new ArrayList<>();
        for (GarbageCollectorMXBean bean : gcBeans) {
            gcNames.add(bean.getName());
        }

        List<ModSpecAPI> rawMods = new ArrayList<>(settings.getModManager().getEnabledModsCopy());
        rawMods.sort(Comparator.comparing(ModSpecAPI::getId, String.CASE_INSENSITIVE_ORDER));
        List<BenchmarkReport.ModEntry> mods = new ArrayList<>(rawMods.size());
        StringBuilder fingerprintInput = new StringBuilder();
        for (ModSpecAPI spec : rawMods) {
            String id = safeText(spec.getId());
            String name = safeText(spec.getName());
            String ver = safeText(spec.getVersion());
            mods.add(new BenchmarkReport.ModEntry(id, name, ver, spec.isUtility()));
            fingerprintInput.append(id).append('@').append(ver).append('\n');
        }

        long maxHeapBytes = memoryBean.getHeapMemoryUsage().getMax();
        if (maxHeapBytes <= 0L) {
            maxHeapBytes = Runtime.getRuntime().maxMemory();
        }

        BenchmarkReport.VramReading vram = vramKind != BenchmarkReport.VramMetricKind.UNAVAILABLE
                ? new BenchmarkReport.VramReading(vramProvider, vramKind, vramTotalMb, vramStartValueMb, vramEndValueMb)
                : BenchmarkReport.VramReading.unavailable();

        return BenchmarkReport.EnvironmentSnapshot.builder()
                .gameVersion(safeText(settings.getVersionString()))
                .osName(safeText(System.getProperty("os.name")))
                .osArch(safeText(System.getProperty("os.arch")))
                .logicalProcessors(Runtime.getRuntime().availableProcessors())
                .javaVersion(safeText(System.getProperty("java.version")))
                .javaVendor(safeText(System.getProperty("java.vendor")))
                .vmName(safeText(rt.getVmName()))
                .jvmFlags(filteredFlags)
                .gcNames(gcNames)
                .heapMaxMb(Math.round(maxHeapBytes / BYTES_PER_MB))
                .screenPixels(Math.round(settings.getScreenWidthPixels()), Math.round(settings.getScreenHeightPixels()))
                .screenUi(settings.getScreenWidth(), settings.getScreenHeight(), settings.getScreenScaleMult())
                .configuredBattleSize(settings.getBattleSize())
                .vsyncSetting(readVsyncSetting(settings))
                .configuredMaxFps(readMaxFpsSetting(settings))
                .graphicsLibEnabled(settings.getModManager().isModEnabled("shaderLib"))
                .glInfo(glVendor, glRenderer, glVersion)
                .vram(vram)
                .mods(sha256Short(fingerprintInput.toString()), mods)
                .build();
    }

    private VramSample queryVramSample() {
        ContextCapabilities caps = GLContext.getCapabilities();
        if (caps == null) {
            return null;
        }
        if (caps.GL_NVX_gpu_memory_info) {
            int totalKb = GL11.glGetInteger(NVXGpuMemoryInfo.GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX);
            int availKb = GL11.glGetInteger(NVXGpuMemoryInfo.GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX);
            if (totalKb > 0 && availKb >= 0) {
                long totalMb = totalKb / 1024L;
                long usedMb = Math.max(0L, (totalKb - availKb) / 1024L);
                return new VramSample("GL_NVX_gpu_memory_info", BenchmarkReport.VramMetricKind.USED, totalMb, usedMb);
            }
        }
        if (caps.GL_ATI_meminfo) {
            IntBuffer buf = BufferUtils.createIntBuffer(4);
            GL11.glGetInteger(ATIMeminfo.GL_TEXTURE_FREE_MEMORY_ATI, buf);
            int freeKb = buf.get(0);
            if (freeKb >= 0) {
                return new VramSample("GL_ATI_meminfo", BenchmarkReport.VramMetricKind.FREE, -1L, freeKb / 1024L);
            }
        }
        return null;
    }

    private static boolean readVsyncSetting(SettingsAPI settings) {
        try {
            JSONObject obj = settings.getSettingsJSON();
            if (obj != null && obj.has("vsync")) {
                return obj.optBoolean("vsync", false);
            }
            return settings.getBoolean("vsync");
        } catch (RuntimeException e) {
            LOG.warn("读取 vsync 游戏设置失败，按关闭处理", e);
            return false;
        }
    }

    private static int readMaxFpsSetting(SettingsAPI settings) {
        try {
            JSONObject obj = settings.getSettingsJSON();
            if (obj != null && obj.has("fps")) {
                return obj.optInt("fps", 60);
            }
            return settings.getInt("fps");
        } catch (RuntimeException e) {
            LOG.warn("读取 fps 上限设置失败，按未知处理", e);
            return 0;
        }
    }

    private static String safeGlString(int name) {
        String s = GL11.glGetString(name);
        return s == null || s.isBlank() ? "Unknown" : s.trim();
    }

    private static String safeText(String raw) {
        return raw == null ? "" : raw;
    }

    private static String sha256Short(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8 && i < hash.length; i++) {
                hex.append(String.format("%02x", hash[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少标准 SHA-256 摘要实现", e);
        }
    }
}
