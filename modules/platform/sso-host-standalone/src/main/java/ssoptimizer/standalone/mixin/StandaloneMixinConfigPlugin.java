package ssoptimizer.standalone.mixin;

import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import ssoptimizer.standalone.host.StandaloneStage;

import java.util.List;
import java.util.Set;

/**
 * 按当前启动阶段与渲染线程分离状态选择独立宿主 Mixin，避免在开启渲染线程分离时锚定已被重定向的原始 Display 调用。
 */
public final class StandaloneMixinConfigPlugin implements IMixinConfigPlugin {

    private static final Set<String> LAUNCHER_DIRECT_MIXINS = Set.of(
            "ssoptimizer.standalone.mixin.GLLauncherMixin",
            "ssoptimizer.standalone.mixin.GLLauncherGameLaunchRunnableDirectMixin"
    );

    private static final Set<String> LAUNCHER_BRIDGE_MIXINS = Set.of(
            "ssoptimizer.standalone.mixin.GLLauncherBridgeMixin"
    );

    private static final Set<String> LAUNCHER_COMMON_MIXINS = Set.of(
            "ssoptimizer.standalone.mixin.GLLauncherGameLaunchRunnableMixin"
    );

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (LAUNCHER_DIRECT_MIXINS.contains(mixinClassName)) {
            return StandaloneStage.isLauncherActive() && !StandaloneStage.isRenderThreadEnabled();
        }
        if (LAUNCHER_BRIDGE_MIXINS.contains(mixinClassName)) {
            return StandaloneStage.isLauncherActive() && StandaloneStage.isRenderThreadEnabled();
        }
        if (LAUNCHER_COMMON_MIXINS.contains(mixinClassName)) {
            return StandaloneStage.isLauncherActive();
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public @Nullable List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

}
