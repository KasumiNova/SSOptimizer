package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import github.kasuminova.ssoptimizer.common.combat.stat.DynamicStatsLazyState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 延迟分配 {@code DynamicStats} 内部的 {@code stats} 与 {@code mods} 映射，并采用无锁读路径。
 * 遇到 XStream 反序列化出的普通 {@code HashMap} 时在首次访问迁移为 {@link ConcurrentHashMap}；
 * 若存在 {@code null} 键或值则留在同步分支中处理。
 */
@Mixin(targets = GameClassNames.DYNAMIC_STATS_DOTTED, remap = false)
public abstract class DynamicStatsLazyMixin {

    @Shadow
    private @Nullable Map<String, MutableStat> stats;

    @Shadow
    private @Nullable Map<String, StatBonus> mods;

    @Unique
    private transient volatile @Nullable DynamicStatsLazyState ssoptimizer$lazyState;

    @Redirect(
            method = "<init>()V",
            at = @At(value = "NEW", target = "java/util/HashMap"),
            remap = false
    )
    private static HashMap<?, ?> ssoptimizer$skipEagerHashMap() {
        return DynamicStatsLazyState.SKIP_SENTINEL;
    }

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$clearInitialSentinels(final CallbackInfo ci) {
        this.stats = null;
        this.mods = null;
        this.ssoptimizer$lazyState = new DynamicStatsLazyState(true);
    }

    @Unique
    private DynamicStatsLazyState ssoptimizer$ensureStateLocked() {
        DynamicStatsLazyState state = this.ssoptimizer$lazyState;
        if (state == null) {
            state = new DynamicStatsLazyState(false);
            this.ssoptimizer$lazyState = state;
        }
        return state;
    }

    @Unique
    private static <V> @Nullable ConcurrentHashMap<String, V> ssoptimizer$migrateToConcurrent(final @Nullable Map<String, V> existing,
                                                                                              final boolean createIfNull) {
        if (existing == null) {
            return createIfNull ? new ConcurrentHashMap<>(4) : null;
        }
        if (existing instanceof ConcurrentHashMap<String, V> already) {
            return already;
        }
        for (final Map.Entry<String, V> e : existing.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                return null;
            }
        }
        final ConcurrentHashMap<String, V> cmap = new ConcurrentHashMap<>(Math.max(4, existing.size()));
        cmap.putAll(existing);
        return cmap;
    }

    @Unique
    private static <V> HashMap<String, V> ssoptimizer$toFallbackHashMap(final @Nullable Map<String, V> current) {
        final HashMap<String, V> fallback = new HashMap<>(current == null ? 4 : current.size() + 1);
        if (current != null) {
            fallback.putAll(current);
        }
        return fallback;
    }

    @Unique
    @SuppressWarnings("NullAway") // 仅在普通 HashMap 回退分支调用，需要兼容原版允许 null 键的语义
    private static <V> V ssoptimizer$getOrCreateInMap(final Map<String, V> map,
                                                      final @Nullable String id,
                                                      final Supplier<V> factory) {
        V value = map.get(id);
        if (value == null) {
            value = factory.get();
            map.put(id, value);
        }
        return value;
    }

    @Unique
    private @Nullable ConcurrentHashMap<String, MutableStat> ssoptimizer$ensureStatsMapLocked(final DynamicStatsLazyState state,
                                                                                              final boolean createIfNull) {
        final ConcurrentHashMap<String, MutableStat> existing = state.concurrentStats;
        if (existing != null) {
            return existing;
        }
        final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$migrateToConcurrent(this.stats, createIfNull);
        if (cmap != null) {
            this.stats = cmap;
            state.concurrentStats = cmap;
            state.statsReady = true;
        } else if (this.stats == null) {
            state.statsReady = true;
        }
        return cmap;
    }

    @Unique
    private @Nullable ConcurrentHashMap<String, StatBonus> ssoptimizer$ensureModsMapLocked(final DynamicStatsLazyState state,
                                                                                           final boolean createIfNull) {
        final ConcurrentHashMap<String, StatBonus> existing = state.concurrentMods;
        if (existing != null) {
            return existing;
        }
        final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$migrateToConcurrent(this.mods, createIfNull);
        if (cmap != null) {
            this.mods = cmap;
            state.concurrentMods = cmap;
            state.modsReady = true;
        } else if (this.mods == null) {
            state.modsReady = true;
        }
        return cmap;
    }

    @Overwrite(remap = false)
    public MutableStat getStat(final @Nullable String id) {
        if (id != null) {
            final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
            final ConcurrentHashMap<String, MutableStat> cmap = state != null ? state.concurrentStats : null;
            if (cmap != null) {
                final MutableStat existing = cmap.get(id);
                if (existing != null) {
                    return existing;
                }
            }
        }
        synchronized (this) {
            final DynamicStatsLazyState state = ssoptimizer$ensureStateLocked();
            if (id != null) {
                final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$ensureStatsMapLocked(state, true);
                if (cmap != null) {
                    return cmap.computeIfAbsent(id, ignored -> new MutableStat(1.0F));
                }
            }
            Map<String, MutableStat> map = this.stats;
            if (map == null || map instanceof ConcurrentHashMap) {
                map = ssoptimizer$toFallbackHashMap(map);
                this.stats = map;
                state.statsReady = false;
                state.concurrentStats = null;
            }
            return ssoptimizer$getOrCreateInMap(map, id, () -> new MutableStat(1.0F));
        }
    }

    @Overwrite(remap = false)
    public StatBonus getMod(final @Nullable String id) {
        if (id != null) {
            final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
            final ConcurrentHashMap<String, StatBonus> cmap = state != null ? state.concurrentMods : null;
            if (cmap != null) {
                final StatBonus existing = cmap.get(id);
                if (existing != null) {
                    return existing;
                }
            }
        }
        synchronized (this) {
            final DynamicStatsLazyState state = ssoptimizer$ensureStateLocked();
            if (id != null) {
                final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$ensureModsMapLocked(state, true);
                if (cmap != null) {
                    return cmap.computeIfAbsent(id, ignored -> new StatBonus());
                }
            }
            Map<String, StatBonus> map = this.mods;
            if (map == null || map instanceof ConcurrentHashMap) {
                map = ssoptimizer$toFallbackHashMap(map);
                this.mods = map;
                state.modsReady = false;
                state.concurrentMods = null;
            }
            return ssoptimizer$getOrCreateInMap(map, id, StatBonus::new);
        }
    }

    @Overwrite(remap = false)
    public float getValue(final @Nullable String id) {
        final MutableStat stat = ssoptimizer$findStat(id);
        return stat == null ? 1.0F : stat.getModifiedValue();
    }

    @Overwrite(remap = false)
    public float getValue(final @Nullable String id, final float defaultValue) {
        final StatBonus mod = ssoptimizer$findMod(id);
        return mod == null ? defaultValue : mod.computeEffective(defaultValue);
    }

    @Unique
    private @Nullable MutableStat ssoptimizer$findStat(final @Nullable String id) {
        if (id != null) {
            final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
            if (state != null) {
                final ConcurrentHashMap<String, MutableStat> cmap = state.concurrentStats;
                if (cmap != null) {
                    return cmap.get(id);
                }
                if (state.statsReady) {
                    return null;
                }
            }
        }
        synchronized (this) {
            final DynamicStatsLazyState state = ssoptimizer$ensureStateLocked();
            if (id != null) {
                final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$ensureStatsMapLocked(state, false);
                if (cmap != null) {
                    return cmap.get(id);
                }
            }
            return this.stats == null ? null : this.stats.get(id);
        }
    }

    @Unique
    private @Nullable StatBonus ssoptimizer$findMod(final @Nullable String id) {
        if (id != null) {
            final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
            if (state != null) {
                final ConcurrentHashMap<String, StatBonus> cmap = state.concurrentMods;
                if (cmap != null) {
                    return cmap.get(id);
                }
                if (state.modsReady) {
                    return null;
                }
            }
        }
        synchronized (this) {
            final DynamicStatsLazyState state = ssoptimizer$ensureStateLocked();
            if (id != null) {
                final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$ensureModsMapLocked(state, false);
                if (cmap != null) {
                    return cmap.get(id);
                }
            }
            return this.mods == null ? null : this.mods.get(id);
        }
    }

    @Overwrite(remap = false)
    public void removeUmodified() {
        synchronized (this) {
            if (this.stats != null) {
                this.stats.values().removeIf(MutableStat::isUnmodified);
            }
            if (this.mods != null) {
                this.mods.values().removeIf(StatBonus::isUnmodified);
            }
        }
    }

    @Overwrite(remap = false)
    public boolean isEmpty() {
        final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
        if (state != null && state.statsReady && state.modsReady) {
            final ConcurrentHashMap<String, MutableStat> cs = state.concurrentStats;
            final ConcurrentHashMap<String, StatBonus> cm = state.concurrentMods;
            return (cs == null || cs.isEmpty()) && (cm == null || cm.isEmpty());
        }
        synchronized (this) {
            return (this.stats == null || this.stats.isEmpty())
                    && (this.mods == null || this.mods.isEmpty());
        }
    }

    @Overwrite(remap = false)
    public Map<String, MutableStat> getStats() {
        final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
        final ConcurrentHashMap<String, MutableStat> cmap = state != null ? state.concurrentStats : null;
        if (cmap != null) {
            return cmap;
        }
        synchronized (this) {
            final ConcurrentHashMap<String, MutableStat> ensured = ssoptimizer$ensureStatsMapLocked(ssoptimizer$ensureStateLocked(), true);
            if (ensured != null) {
                return ensured;
            }
            Map<String, MutableStat> current = this.stats;
            if (current == null) {
                current = new HashMap<>(4);
                this.stats = current;
            }
            return current;
        }
    }

    @Overwrite(remap = false)
    public Map<String, StatBonus> getMods() {
        final DynamicStatsLazyState state = this.ssoptimizer$lazyState;
        final ConcurrentHashMap<String, StatBonus> cmap = state != null ? state.concurrentMods : null;
        if (cmap != null) {
            return cmap;
        }
        synchronized (this) {
            final ConcurrentHashMap<String, StatBonus> ensured = ssoptimizer$ensureModsMapLocked(ssoptimizer$ensureStateLocked(), true);
            if (ensured != null) {
                return ensured;
            }
            Map<String, StatBonus> current = this.mods;
            if (current == null) {
                current = new HashMap<>(4);
                this.mods = current;
            }
            return current;
        }
    }

}
