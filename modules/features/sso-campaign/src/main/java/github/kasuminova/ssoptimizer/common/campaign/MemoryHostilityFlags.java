package github.kasuminova.ssoptimizer.common.campaign;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

public final class MemoryHostilityFlags {

    public static final String PREFIX_MAKE_NON_HOSTILE = "$cfai_makeNonHostile_";
    public static final String PREFIX_MAKE_HOSTILE     = "$cfai_makeHostile_";

    public static final String KEY_MAKE_HOSTILE_TO_ALL_TRADERS = "$cfai_makeHostileToAllTradeFleets";

    private static final String COMMON_PREFIX    = "$cfai_make";
    private static final int    MIN_MATCH_LENGTH = PREFIX_MAKE_HOSTILE.length();

    private static final ConcurrentHashMap<String, String> NON_HOSTILE_KEY_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> HOSTILE_KEY_CACHE     = new ConcurrentHashMap<>();

    private MemoryHostilityFlags() {
    }

    public static int classifyKey(final @Nullable String key) {
        if (key == null
                || key.length() < MIN_MATCH_LENGTH
                || !key.regionMatches(0, COMMON_PREFIX, 0, COMMON_PREFIX.length())) {
            return 0;
        }
        if (key.startsWith(PREFIX_MAKE_NON_HOSTILE)) {
            return MemoryHostilityFlagsBridge.FLAG_MAKE_NON_HOSTILE_PREFIX;
        }
        if (key.startsWith(PREFIX_MAKE_HOSTILE)) {
            return MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_PREFIX;
        }
        if (KEY_MAKE_HOSTILE_TO_ALL_TRADERS.equals(key)) {
            return MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_TO_ALL_TRADERS;
        }
        return 0;
    }

    public static String makeNonHostileKey(final @Nullable String factionId) {
        if (factionId == null) {
            return PREFIX_MAKE_NON_HOSTILE + "null";
        }
        final String cached = NON_HOSTILE_KEY_CACHE.get(factionId);
        if (cached != null) {
            return cached;
        }
        return NON_HOSTILE_KEY_CACHE.computeIfAbsent(factionId, id -> PREFIX_MAKE_NON_HOSTILE + id);
    }

    public static String makeHostileKey(final @Nullable String factionId) {
        if (factionId == null) {
            return PREFIX_MAKE_HOSTILE + "null";
        }
        final String cached = HOSTILE_KEY_CACHE.get(factionId);
        if (cached != null) {
            return cached;
        }
        return HOSTILE_KEY_CACHE.computeIfAbsent(factionId, id -> PREFIX_MAKE_HOSTILE + id);
    }

}
