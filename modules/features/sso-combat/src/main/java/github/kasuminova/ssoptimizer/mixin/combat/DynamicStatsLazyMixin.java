package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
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

    @Unique
    private static final HashMap<?, ?> ssoptimizer$SKIP_SENTINEL = new HashMap<>(0);

    @Shadow
    private Map<String, MutableStat> stats;

    @Shadow
    private Map<String, StatBonus> mods;

    @Unique
    private transient volatile ConcurrentHashMap<String, MutableStat> ssoptimizer$concurrentStats;

    @Unique
    private transient volatile ConcurrentHashMap<String, StatBonus> ssoptimizer$concurrentMods;

    @Unique
    private transient volatile boolean ssoptimizer$statsReady;

    @Unique
    private transient volatile boolean ssoptimizer$modsReady;

    @Redirect(
            method = "<init>()V",
            at = @At(value = "NEW", target = "java/util/HashMap"),
            remap = false
    )
    private static HashMap<?, ?> ssoptimizer$skipEagerHashMap() {
        // SpongeMixin 禁止 NEW 重定向返回 null，此处返回静态占位并在构造返回前清零。
        return ssoptimizer$SKIP_SENTINEL;
    }

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$clearInitialSentinels(final CallbackInfo ci) {
        this.stats = null;
        this.mods = null;
        this.ssoptimizer$concurrentStats = null;
        this.ssoptimizer$concurrentMods = null;
        this.ssoptimizer$statsReady = true;
        this.ssoptimizer$modsReady = true;
    }

    @Unique
    private static <V> ConcurrentHashMap<String, V> ssoptimizer$migrateToConcurrent(final Map<String, V> existing,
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
    private static <V> HashMap<String, V> ssoptimizer$toFallbackHashMap(final Map<String, V> current) {
        final HashMap<String, V> fallback = new HashMap<>(current == null ? 4 : current.size() + 1);
        if (current != null) {
            fallback.putAll(current);
        }
        return fallback;
    }

    @Unique
    private static <V> V ssoptimizer$getOrCreateInMap(final Map<String, V> map,
                                                      final String id,
                                                      final Supplier<V> factory) {
        V value = map.get(id);
        if (value == null) {
            value = factory.get();
            map.put(id, value);
        }
        return value;
    }

    @Unique
    private ConcurrentHashMap<String, MutableStat> ssoptimizer$ensureStatsMapLocked(final boolean createIfNull) {
        if (this.ssoptimizer$concurrentStats != null) {
            return this.ssoptimizer$concurrentStats;
        }
        final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$migrateToConcurrent(this.stats, createIfNull);
        if (cmap != null) {
            this.stats = cmap;
            this.ssoptimizer$concurrentStats = cmap;
            this.ssoptimizer$statsReady = true;
        } else if (this.stats == null) {
            this.ssoptimizer$statsReady = true;
        }
        return cmap;
    }

    @Unique
    private ConcurrentHashMap<String, StatBonus> ssoptimizer$ensureModsMapLocked(final boolean createIfNull) {
        if (this.ssoptimizer$concurrentMods != null) {
            return this.ssoptimizer$concurrentMods;
        }
        final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$migrateToConcurrent(this.mods, createIfNull);
        if (cmap != null) {
            this.mods = cmap;
            this.ssoptimizer$concurrentMods = cmap;
            this.ssoptimizer$modsReady = true;
        } else if (this.mods == null) {
            this.ssoptimizer$modsReady = true;
        }
        return cmap;
    }

    @Overwrite(remap = false)
    public MutableStat getStat(final String id) {
        if (id != null) {
            final ConcurrentHashMap<String, MutableStat> cmap = this.ssoptimizer$concurrentStats;
            if (cmap != null) {
                final MutableStat existing = cmap.get(id);
                if (existing != null) {
                    return existing;
                }
            }
        }
        synchronized (this) {
            if (id != null) {
                final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$ensureStatsMapLocked(true);
                if (cmap != null) {
                    return cmap.computeIfAbsent(id, ignored -> new MutableStat(1.0F));
                }
            }
            if (this.stats == null || this.stats instanceof ConcurrentHashMap) {
                this.stats = ssoptimizer$toFallbackHashMap(this.stats);
                this.ssoptimizer$concurrentStats = null;
                this.ssoptimizer$statsReady = false;
            }
            return ssoptimizer$getOrCreateInMap(this.stats, id, () -> new MutableStat(1.0F));
        }
    }

    @Overwrite(remap = false)
    public StatBonus getMod(final String id) {
        if (id != null) {
            final ConcurrentHashMap<String, StatBonus> cmap = this.ssoptimizer$concurrentMods;
            if (cmap != null) {
                final StatBonus existing = cmap.get(id);
                if (existing != null) {
                    return existing;
                }
            }
        }
        synchronized (this) {
            if (id != null) {
                final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$ensureModsMapLocked(true);
                if (cmap != null) {
                    return cmap.computeIfAbsent(id, ignored -> new StatBonus());
                }
            }
            if (this.mods == null || this.mods instanceof ConcurrentHashMap) {
                this.mods = ssoptimizer$toFallbackHashMap(this.mods);
                this.ssoptimizer$concurrentMods = null;
                this.ssoptimizer$modsReady = false;
            }
            return ssoptimizer$getOrCreateInMap(this.mods, id, StatBonus::new);
        }
    }

    @Overwrite(remap = false)
    public float getValue(final String id) {
        final MutableStat stat = ssoptimizer$findStat(id);
        return stat == null ? 1.0F : stat.getModifiedValue();
    }

    @Overwrite(remap = false)
    public float getValue(final String id, final float defaultValue) {
        final StatBonus mod = ssoptimizer$findMod(id);
        return mod == null ? defaultValue : mod.computeEffective(defaultValue);
    }

    @Unique
    private MutableStat ssoptimizer$findStat(final String id) {
        if (id != null) {
            final ConcurrentHashMap<String, MutableStat> cmap = this.ssoptimizer$concurrentStats;
            if (cmap != null) {
                return cmap.get(id);
            }
            if (this.ssoptimizer$statsReady) {
                return null;
            }
        }
        synchronized (this) {
            if (id != null) {
                final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$ensureStatsMapLocked(false);
                if (cmap != null) {
                    return cmap.get(id);
                }
            }
            return this.stats == null ? null : this.stats.get(id);
        }
    }

    @Unique
    private StatBonus ssoptimizer$findMod(final String id) {
        if (id != null) {
            final ConcurrentHashMap<String, StatBonus> cmap = this.ssoptimizer$concurrentMods;
            if (cmap != null) {
                return cmap.get(id);
            }
            if (this.ssoptimizer$modsReady) {
                return null;
            }
        }
        synchronized (this) {
            if (id != null) {
                final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$ensureModsMapLocked(false);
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
        final ConcurrentHashMap<String, MutableStat> cs = this.ssoptimizer$concurrentStats;
        final ConcurrentHashMap<String, StatBonus> cm = this.ssoptimizer$concurrentMods;
        if (this.ssoptimizer$statsReady && this.ssoptimizer$modsReady) {
            return (cs == null || cs.isEmpty()) && (cm == null || cm.isEmpty());
        }
        synchronized (this) {
            return (this.stats == null || this.stats.isEmpty())
                    && (this.mods == null || this.mods.isEmpty());
        }
    }

    @Overwrite(remap = false)
    public Map<String, MutableStat> getStats() {
        final ConcurrentHashMap<String, MutableStat> cmap = this.ssoptimizer$concurrentStats;
        if (cmap != null) {
            return cmap;
        }
        synchronized (this) {
            final ConcurrentHashMap<String, MutableStat> ensured = ssoptimizer$ensureStatsMapLocked(true);
            return ensured != null ? ensured : this.stats;
        }
    }

    @Overwrite(remap = false)
    public Map<String, StatBonus> getMods() {
        final ConcurrentHashMap<String, StatBonus> cmap = this.ssoptimizer$concurrentMods;
        if (cmap != null) {
            return cmap;
        }
        synchronized (this) {
            final ConcurrentHashMap<String, StatBonus> ensured = ssoptimizer$ensureModsMapLocked(true);
            return ensured != null ? ensured : this.mods;
        }
    }
}
