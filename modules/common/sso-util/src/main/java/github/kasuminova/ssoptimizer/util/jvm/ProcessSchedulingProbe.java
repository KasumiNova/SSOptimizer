package github.kasuminova.ssoptimizer.util.jvm;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Linux procfs 进程亲和性与调度优先级探测。非 Linux 平台返回空快照或仅返回 Java 线程优先级。
 */
public final class ProcessSchedulingProbe {

    private static final System.Logger LOGGER   = System.getLogger(ProcessSchedulingProbe.class.getName());
    private static final boolean       IS_LINUX = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");

    private static final Path   PROC_SELF_STATUS      = Path.of("/proc/self/status");
    private static final Path   PROC_SELF_STAT        = Path.of("/proc/self/stat");
    private static final Path   PROC_THREAD_SELF_STAT = Path.of("/proc/thread-self/stat");
    private static final String CPUS_ALLOWED_PREFIX   = "Cpus_allowed:";

    private static final int PROC_STAT_NICE_INDEX_AFTER_COMM = 16;

    private ProcessSchedulingProbe() {
    }

    public static ProcessSchedulingInfo sampleLinuxProcess() {
        if (!IS_LINUX) {
            return ProcessSchedulingInfo.EMPTY;
        }
        String status = "";
        String stat = "";
        try {
            status = Files.readString(PROC_SELF_STATUS, StandardCharsets.UTF_8);
        } catch (final IOException | RuntimeException e) {
            LOGGER.log(System.Logger.Level.DEBUG, "读取 /proc/self/status 失败: " + e.getMessage());
        }
        try {
            stat = Files.readString(PROC_SELF_STAT, StandardCharsets.UTF_8);
        } catch (final IOException | RuntimeException e) {
            LOGGER.log(System.Logger.Level.DEBUG, "读取 /proc/self/stat 失败: " + e.getMessage());
        }
        return parseLinuxStatusAndStat(status, stat);
    }

    public static String sampleLinuxCurrentThreadPriority() {
        final int javaPriority = Thread.currentThread().getPriority();
        if (!IS_LINUX) {
            return "java=" + javaPriority;
        }
        try {
            final String stat = Files.readString(PROC_THREAD_SELF_STAT, StandardCharsets.UTF_8);
            final Integer nice = parseLinuxNice(stat);
            if (nice != null) {
                return "nice=" + nice + ",java=" + javaPriority;
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.log(System.Logger.Level.DEBUG, "读取 /proc/thread-self/stat 失败: " + e.getMessage());
        }
        return "java=" + javaPriority;
    }

    static ProcessSchedulingInfo parseLinuxStatusAndStat(final @Nullable String statusContent, final @Nullable String statContent) {
        String affinityMask = "";
        int affinityCores = -1;
        if (statusContent != null && !statusContent.isEmpty()) {
            final int lineStart = findLineStartingWith(statusContent, CPUS_ALLOWED_PREFIX);
            if (lineStart >= 0) {
                int lineEnd = statusContent.indexOf('\n', lineStart);
                if (lineEnd < 0) {
                    lineEnd = statusContent.length();
                }
                final String rawMask = statusContent
                        .substring(lineStart + CPUS_ALLOWED_PREFIX.length(), lineEnd)
                        .trim();
                final ParsedMask parsed = parseCpusAllowedMask(rawMask);
                if (parsed != null) {
                    affinityMask = parsed.normalizedHex();
                    affinityCores = parsed.coreCount();
                }
            }
        }
        final Integer nice = parseLinuxNice(statContent);
        final String processPriority = nice != null ? "nice=" + nice : "";
        return new ProcessSchedulingInfo(affinityMask, affinityCores, processPriority, "");
    }

    static @Nullable Integer parseLinuxNice(final @Nullable String statContent) {
        if (statContent == null || statContent.isEmpty()) {
            return null;
        }
        final int closeParen = statContent.lastIndexOf(')');
        if (closeParen < 0 || closeParen + 1 >= statContent.length()) {
            return null;
        }
        final String tail = statContent.substring(closeParen + 1).trim();
        if (tail.isEmpty()) {
            return null;
        }
        final String[] fields = tail.split("\\s+");
        if (fields.length <= PROC_STAT_NICE_INDEX_AFTER_COMM) {
            return null;
        }
        try {
            return Integer.parseInt(fields[PROC_STAT_NICE_INDEX_AFTER_COMM]);
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static int findLineStartingWith(final String text, final String prefix) {
        int pos = 0;
        final int len = text.length();
        while (pos < len) {
            if (text.startsWith(prefix, pos)) {
                return pos;
            }
            final int nextNl = text.indexOf('\n', pos);
            if (nextNl < 0) {
                return -1;
            }
            pos = nextNl + 1;
        }
        return -1;
    }

    private record ParsedMask(String normalizedHex, int coreCount) {
    }

    private static @Nullable ParsedMask parseCpusAllowedMask(final String rawMask) {
        if (rawMask.isEmpty()) {
            return null;
        }
        final String[] groups = rawMask.split(",", -1);
        final long[] values = new long[groups.length];
        int cores = 0;
        for (int i = 0; i < groups.length; i++) {
            final String group = groups[i].trim();
            if (group.isEmpty() || group.length() > 8 || !isAsciiHex(group)) {
                return null;
            }
            final long value = Long.parseUnsignedLong(group, 16);
            values[i] = value;
            cores += Long.bitCount(value);
        }
        int firstNonZero = 0;
        while (firstNonZero < values.length - 1 && values[firstNonZero] == 0L) {
            firstNonZero++;
        }
        final StringBuilder hex = new StringBuilder(rawMask.length() + 2);
        hex.append("0x");
        hex.append(Long.toHexString(values[firstNonZero]).toUpperCase(Locale.ROOT));
        for (int i = firstNonZero + 1; i < values.length; i++) {
            hex.append(',');
            final String padded = Long.toHexString(values[i]).toUpperCase(Locale.ROOT);
            for (int pad = padded.length(); pad < 8; pad++) {
                hex.append('0');
            }
            hex.append(padded);
        }
        return new ParsedMask(hex.toString(), cores);
    }

    private static boolean isAsciiHex(final String text) {
        for (int i = 0; i < text.length(); i++) {
            final char ch = text.charAt(i);
            final boolean isHex = (ch >= '0' && ch <= '9')
                    || (ch >= 'a' && ch <= 'f')
                    || (ch >= 'A' && ch <= 'F');
            if (!isHex) {
                return false;
            }
        }
        return true;
    }

}
