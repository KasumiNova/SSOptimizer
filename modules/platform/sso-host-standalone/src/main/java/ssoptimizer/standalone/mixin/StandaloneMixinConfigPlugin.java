package ssoptimizer.standalone.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import ssoptimizer.standalone.host.StandaloneStage;

import java.util.List;
import java.util.Set;

/**
 * 约束仅属于独立启动器阶段的 Mixin（锚定原始 LWJGL Display 调用，避免在游戏阶段开启渲染线程分离时发生织入冲突）。
 */
public final class StandaloneMixinConfigPlugin implements IMixinConfigPlugin {
    private static final Set<String> LAUNCHER_ONLY_MIXINS = Set.of(
            "ssoptimizer.standalone.mixin.GLLauncherMixin",
            "ssoptimizer.standalone.mixin.GLLauncherGameLaunchRunnableMixin"
    );

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (LAUNCHER_ONLY_MIXINS.contains(mixinClassName)) {
            return StandaloneStage.isLauncherStage();
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
