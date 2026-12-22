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
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 延迟分配 {@code DynamicStats} 内部的 {@code stats} 与 {@code mods} 映射，并采用无锁读路径。
 * 通过 {@code transient volatile} 并发视图与初始化标记区分新构造空实例和 XStream 反序列化出的普通 {@code HashMap}：
 * 正常读路径零加锁；遇到反序列化出的旧映射时在首次访问时迁移为 {@link ConcurrentHashMap}，
 * 若存在 {@code null} 键则安全保留在同步分支中处理。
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
    private ConcurrentHashMap<String, MutableStat> ssoptimizer$ensureStatsMapLocked(final boolean createIfNull) {
        ConcurrentHashMap<String, MutableStat> cmap = this.ssoptimizer$concurrentStats;
        if (cmap != null) {
            return cmap;
        }
        final Map<String, MutableStat> existing = this.stats;
        if (existing == null) {
            if (!createIfNull) {
                this.ssoptimizer$statsReady = true;
                return null;
            }
            cmap = new ConcurrentHashMap<>(4);
            this.stats = cmap;
            this.ssoptimizer$concurrentStats = cmap;
            this.ssoptimizer$statsReady = true;
            return cmap;
        }
        if (existing instanceof ConcurrentHashMap<String, MutableStat> already) {
            this.ssoptimizer$concurrentStats = already;
            this.ssoptimizer$statsReady = true;
            return already;
        }
        // XStream 反序列化出的普通 HashMap 若不含 null 键/值，迁移至 ConcurrentHashMap 以启用无锁读。
        for (final Map.Entry<String, MutableStat> e : existing.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                return null;
            }
        }
        cmap = new ConcurrentHashMap<>(Math.max(4, existing.size()));
        cmap.putAll(existing);
        this.stats = cmap;
        this.ssoptimizer$concurrentStats = cmap;
        this.ssoptimizer$statsReady = true;
        return cmap;
    }

    @Unique
    private ConcurrentHashMap<String, StatBonus> ssoptimizer$ensureModsMapLocked(final boolean createIfNull) {
        ConcurrentHashMap<String, StatBonus> cmap = this.ssoptimizer$concurrentMods;
        if (cmap != null) {
            return cmap;
        }
        final Map<String, StatBonus> existing = this.mods;
        if (existing == null) {
            if (!createIfNull) {
                this.ssoptimizer$modsReady = true;
                return null;
            }
            cmap = new ConcurrentHashMap<>(4);
            this.mods = cmap;
            this.ssoptimizer$concurrentMods = cmap;
            this.ssoptimizer$modsReady = true;
            return cmap;
        }
        if (existing instanceof ConcurrentHashMap<String, StatBonus> already) {
            this.ssoptimizer$concurrentMods = already;
            this.ssoptimizer$modsReady = true;
            return already;
        }
        for (final Map.Entry<String, StatBonus> e : existing.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                return null;
            }
        }
        cmap = new ConcurrentHashMap<>(Math.max(4, existing.size()));
        cmap.putAll(existing);
        this.mods = cmap;
        this.ssoptimizer$concurrentMods = cmap;
        this.ssoptimizer$modsReady = true;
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
            Map<String, MutableStat> map = this.stats;
            if (map == null || map instanceof ConcurrentHashMap) {
                final HashMap<String, MutableStat> fallback = new HashMap<>(map == null ? 4 : map.size() + 1);
                if (map != null) {
                    fallback.putAll(map);
                }
                this.stats = fallback;
                this.ssoptimizer$concurrentStats = null;
                this.ssoptimizer$statsReady = false;
                map = fallback;
            }
            MutableStat stat = map.get(id);
            if (stat == null) {
                stat = new MutableStat(1.0F);
                map.put(id, stat);
            }
            return stat;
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
            Map<String, StatBonus> map = this.mods;
            if (map == null || map instanceof ConcurrentHashMap) {
                final HashMap<String, StatBonus> fallback = new HashMap<>(map == null ? 4 : map.size() + 1);
                if (map != null) {
                    fallback.putAll(map);
                }
                this.mods = fallback;
                this.ssoptimizer$concurrentMods = null;
                this.ssoptimizer$modsReady = false;
                map = fallback;
            }
            StatBonus mod = map.get(id);
            if (mod == null) {
                mod = new StatBonus();
                map.put(id, mod);
            }
            return mod;
        }
    }

    @Overwrite(remap = false)
    public float getValue(final String id) {
        if (id != null) {
            final ConcurrentHashMap<String, MutableStat> cmap = this.ssoptimizer$concurrentStats;
            if (cmap != null) {
                final MutableStat stat = cmap.get(id);
                return stat == null ? 1.0F : stat.getModifiedValue();
            }
            if (this.ssoptimizer$statsReady) {
                return 1.0F;
            }
        }
        synchronized (this) {
            if (id != null) {
                final ConcurrentHashMap<String, MutableStat> cmap = ssoptimizer$ensureStatsMapLocked(false);
                if (cmap != null) {
                    final MutableStat stat = cmap.get(id);
                    return stat == null ? 1.0F : stat.getModifiedValue();
                }
            }
            final Map<String, MutableStat> map = this.stats;
            if (map == null) {
                return 1.0F;
            }
            final MutableStat stat = map.get(id);
            return stat == null ? 1.0F : stat.getModifiedValue();
        }
    }

    @Overwrite(remap = false)
    public float getValue(final String id, final float defaultValue) {
        if (id != null) {
            final ConcurrentHashMap<String, StatBonus> cmap = this.ssoptimizer$concurrentMods;
            if (cmap != null) {
                final StatBonus mod = cmap.get(id);
                return mod == null ? defaultValue : mod.computeEffective(defaultValue);
            }
            if (this.ssoptimizer$modsReady) {
                return defaultValue;
            }
        }
        synchronized (this) {
            if (id != null) {
                final ConcurrentHashMap<String, StatBonus> cmap = ssoptimizer$ensureModsMapLocked(false);
                if (cmap != null) {
                    final StatBonus mod = cmap.get(id);
                    return mod == null ? defaultValue : mod.computeEffective(defaultValue);
                }
            }
            final Map<String, StatBonus> map = this.mods;
            if (map == null) {
                return defaultValue;
            }
            final StatBonus mod = map.get(id);
            return mod == null ? defaultValue : mod.computeEffective(defaultValue);
        }
    }

    @Overwrite(remap = false)
    public void removeUmodified() {
        synchronized (this) {
            if (this.stats != null) {
                final Iterator<MutableStat> iter = this.stats.values().iterator();
                while (iter.hasNext()) {
                    if (iter.next().isUnmodified()) {
                        iter.remove();
                    }
                }
            }
            if (this.mods != null) {
                final Iterator<StatBonus> iter = this.mods.values().iterator();
                while (iter.hasNext()) {
                    if (iter.next().isUnmodified()) {
                        iter.remove();
                    }
                }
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
