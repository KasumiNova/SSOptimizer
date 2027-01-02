package github.kasuminova.ssoptimizer.common.logging;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public final class LoadingNoiseAggregator {

    public static final int DEFAULT_RECENT_CAPACITY = 32;

    public record NoisePattern(Pattern regex, String label) {

        boolean matches(final String message) {
            return regex.matcher(message).find();
        }

    }

    static final List<NoisePattern> NOISE_PATTERNS = List.of(
            noise("^Loading JSON from ", "JSON files"),
            noise("^Class .* already loaded", "classes"),
            noise("^Loading rule: ", "rules"),
            noise("^Loading variant ", "variants"),
            noise("^Cleaned buffer for texture ", "texture buffers"),
            noise("^Applying data from [A-Za-z_]+\\.csv to ", "csv data entries"),
            noise("^Loading weapon ", "weapon specs"),
            noise("^Loading ship hull ", "ship hull specs"),
            noise("^Loaded spec with id ", "specs"),
            noise("^Loading sound ", "sounds"),
            noise("^Loading hullmod ", "hullmods"),
            noise("^Loading CSV data from ", "CSV files"),
            noise("^Loading projectile ", "projectile specs"),
            noise("^Loading ship system-specific weapon ", "ship system weapon specs"),
            noise("^Loading ship system ", "ship system specs"),
            noise("^Loading wing ", "fighter wings"),
            noise("^Loading skill ", "skills"),
            noise("^Loading hull skin ", "hull skins"),
            noise("^Loading custom campaign entity ", "custom campaign entities"),
            noise("^Loading ability with id ", "abilities"),
            noise("^Loading condition", "conditions"),
            noise("^Loading mission ", "missions"),
            noise("^Loading saved variants ", "saved variants"),
            noise("^Loading terrain", "terrains"),
            noise("^Loading submarket", "submarkets"),
            noise("^Loading intel tag", "intel tags"),
            noise("^Loading ping", "pings"),
            noise("^Loading objective", "objectives"),
            noise("^Loading data/", "data files"),
            noise("^Loading contact tag", "contact tags"),
            noise("^Loading event with ", "events"),
            noise("^Creating streaming player for music with id ", "music streams"),
            noise("^Cleaning up music with id ", "music stream cleanups")
    );

    private static final String REPORT_PREFIX = "[SSOptimizer] Loaded ";

    private final Map<String, Long> pendingCounts = new LinkedHashMap<>();
    private final Consumer<String>  reporter;
    private volatile boolean        hasPending;

    private final int recentCapacity;

    private final BooleanSupplier         retainRecentCondition;
    private final ThreadLocal<RecentRing> threadRecent = new ThreadLocal<>();

    public LoadingNoiseAggregator(final Consumer<String> reporter) {
        this(reporter, DEFAULT_RECENT_CAPACITY, LoadingTraceContext::isTrackingActive);
    }

    LoadingNoiseAggregator(final Consumer<String> reporter,
                           final int recentCapacity,
                           final BooleanSupplier retainRecentCondition) {
        this.reporter = Objects.requireNonNull(reporter, "reporter");
        this.recentCapacity = Math.max(0, recentCapacity);
        this.retainRecentCondition = Objects.requireNonNull(retainRecentCondition, "retainRecentCondition");
    }

    public boolean decideSuppress(final @Nullable String message) {
        return decideSuppress(null, message);
    }

    public boolean decideSuppress(final @Nullable String loggerName, final @Nullable String message) {
        if (message == null || message.isEmpty()) {
            return false;
        }
        final String matchedLabel = matchLabel(message);
        if (matchedLabel == null) {
            return false;
        }
        synchronized (this) {
            pendingCounts.merge(matchedLabel, 1L, Long::sum);
            hasPending = true;
        }
        if (recentCapacity > 0) {
            if (retainRecentCondition.getAsBoolean()) {
                appendEntryToCurrentThread(formatEntry(loggerName, message));
            } else {
                threadRecent.remove();
            }
        }
        return true;
    }

    public void appendCurrentThreadRecent(final @Nullable List<String> entries) {
        if (recentCapacity <= 0 || entries == null || entries.isEmpty()) {
            return;
        }
        if (!retainRecentCondition.getAsBoolean()) {
            threadRecent.remove();
            return;
        }
        for (final String entry : entries) {
            if (entry != null && !entry.isEmpty()) {
                appendEntryToCurrentThread(entry);
            }
        }
    }

    public List<String> drainCurrentThreadRecent() {
        final RecentRing ring = threadRecent.get();
        if (ring == null || ring.isEmpty()) {
            threadRecent.remove();
            return List.of();
        }
        final List<String> drained = ring.drain();
        threadRecent.remove();
        return drained;
    }

    public void clearCurrentThreadRecent() {
        threadRecent.remove();
    }

    public void flush() {
        if (!hasPending) {
            return;
        }
        final Map<String, Long> snapshot;
        synchronized (this) {
            if (pendingCounts.isEmpty()) {
                hasPending = false;
                return;
            }
            // 先快照并释放锁，避免持有聚合锁调用日志 Appender 引发锁序反转或递归阻塞。
            snapshot = new LinkedHashMap<>(pendingCounts);
            pendingCounts.clear();
            hasPending = false;
        }
        for (final Map.Entry<String, Long> entry : snapshot.entrySet()) {
            reporter.accept(REPORT_PREFIX + entry.getValue() + " " + entry.getKey());
        }
    }

    private void appendEntryToCurrentThread(final String formattedEntry) {
        RecentRing ring = threadRecent.get();
        if (ring == null) {
            ring = new RecentRing(recentCapacity);
            threadRecent.set(ring);
        }
        ring.add(formattedEntry);
    }

    private static @Nullable String matchLabel(final String message) {
        for (final NoisePattern pattern : NOISE_PATTERNS) {
            if (pattern.matches(message)) {
                return pattern.label();
            }
        }
        return null;
    }

    private static String formatEntry(final @Nullable String loggerName, final String message) {
        if (loggerName == null || loggerName.isEmpty()) {
            return message;
        }
        final int dot = loggerName.lastIndexOf('.');
        final String shortLogger = dot >= 0 && dot + 1 < loggerName.length()
                ? loggerName.substring(dot + 1)
                : loggerName;
        return shortLogger + ": " + message;
    }

    private static NoisePattern noise(final String regex, final String label) {
        return new NoisePattern(Pattern.compile(regex), label);
    }

    private static final class RecentRing {

        private final @Nullable String[] entries;

        private int nextIndex;
        private int size;

        private RecentRing(final int capacity) {
            this.entries = new @Nullable String[capacity];
        }

        private void add(final String entry) {
            entries[nextIndex] = entry;
            nextIndex = (nextIndex + 1) % entries.length;
            if (size < entries.length) {
                size++;
            }
        }

        private boolean isEmpty() {
            return size == 0;
        }

        private List<String> drain() {
            final List<String> result = new ArrayList<>(size);
            final int start = size < entries.length ? 0 : nextIndex;
            for (int i = 0; i < size; i++) {
                final String entry = entries[(start + i) % entries.length];
                if (entry != null) {
                    result.add(entry);
                }
            }
            size = 0;
            nextIndex = 0;
            return List.copyOf(result);
        }

    }

}
