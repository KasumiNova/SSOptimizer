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

/**
 * 延迟分配 {@code DynamicStats} 内部的 {@code stats} 与 {@code mods} 映射。
 * 构造期保持两个字段为 {@code null}，全部读写与懒初始化统一在实例监视器下同步，
 * 保证多线程可见性并兼容 XStream 直接反序列化空字段或已有映射。
 */
@Mixin(targets = GameClassNames.DYNAMIC_STATS_DOTTED, remap = false)
public abstract class DynamicStatsLazyMixin {

    @Unique
    private static final HashMap<?, ?> ssoptimizer$SKIP_SENTINEL = new HashMap<>(0);

    @Shadow
    private Map<String, MutableStat> stats;

    @Shadow
    private Map<String, StatBonus> mods;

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
    }

    @Overwrite(remap = false)
    public MutableStat getStat(final String id) {
        synchronized (this) {
            Map<String, MutableStat> map = this.stats;
            if (map == null) {
                map = new HashMap<>();
                this.stats = map;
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
        synchronized (this) {
            Map<String, StatBonus> map = this.mods;
            if (map == null) {
                map = new HashMap<>();
                this.mods = map;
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
        synchronized (this) {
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
        synchronized (this) {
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
        synchronized (this) {
            return (this.stats == null || this.stats.isEmpty())
                    && (this.mods == null || this.mods.isEmpty());
        }
    }

    @Overwrite(remap = false)
    public Map<String, MutableStat> getStats() {
        synchronized (this) {
            Map<String, MutableStat> map = this.stats;
            if (map == null) {
                map = new HashMap<>();
                this.stats = map;
            }
            return map;
        }
    }

    @Overwrite(remap = false)
    public Map<String, StatBonus> getMods() {
        synchronized (this) {
            Map<String, StatBonus> map = this.mods;
            if (map == null) {
                map = new HashMap<>();
                this.mods = map;
            }
            return map;
        }
    }
}
