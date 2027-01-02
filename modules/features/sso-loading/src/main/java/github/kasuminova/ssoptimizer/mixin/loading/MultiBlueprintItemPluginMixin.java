package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.api.campaign.impl.items.MultiBlueprintItemPlugin;
import github.kasuminova.ssoptimizer.common.loading.spec.BlueprintTagFilter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

import java.util.List;
import java.util.Set;

@Mixin(value = MultiBlueprintItemPlugin.class, remap = false)
public abstract class MultiBlueprintItemPluginMixin {

    /**
     * @author SSOptimizer
     * @reason 以单遍收集与 Codex 倒排索引替代原版在 ArrayList 上循环调用 Iterator.remove() 的二次方开销。
     */
    @Overwrite(remap = false)
    public static List<String> getWeaponIds(final Set<String> tags) {
        return BlueprintTagFilter.getWeaponIds(tags);
    }

    /**
     * @author SSOptimizer
     * @reason 以单遍收集与 Codex 倒排索引替代原版在 ArrayList 上循环调用 Iterator.remove() 的二次方开销。
     */
    @Overwrite(remap = false)
    public static List<String> getShipIds(final Set<String> tags) {
        return BlueprintTagFilter.getShipIds(tags);
    }

    /**
     * @author SSOptimizer
     * @reason 以单遍收集与 Codex 倒排索引替代原版在 ArrayList 上循环调用 Iterator.remove() 的二次方开销。
     */
    @Overwrite(remap = false)
    public static List<String> getWingIds(final Set<String> tags) {
        return BlueprintTagFilter.getWingIds(tags);
    }

}
