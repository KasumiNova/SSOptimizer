package github.kasuminova.ssoptimizer.mixin;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * 各功能模块 Mixin 配置插件的公共基类，允许子类按功能配置控制特定 Mixin 是否织入。
 */
public abstract class AbstractSsoMixinConfigPlugin implements IMixinConfigPlugin {

    protected static final String MIXIN_PACKAGE_PREFIX = "github.kasuminova.ssoptimizer.mixin.";

    protected final Logger logger = Logger.getLogger(getClass());

    protected AbstractSsoMixinConfigPlugin() {
    }

    @Override
    public void onLoad(final String mixinPackage) {
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public final boolean shouldApplyMixin(final String targetClassName, final String mixinClassName) {
        return shouldApplyModuleMixin(targetClassName, mixinClassName);
    }

    /**
     * 供模块子类扩展特有的 Mixin 启用条件。
     */
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(final Set<String> myTargets, final Set<String> otherTargets) {
    }

    @Override
    public @Nullable List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(final String targetClassName,
                         final ClassNode targetClass,
                         final String mixinClassName,
                         final IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(final String targetClassName,
                          final ClassNode targetClass,
                          final String mixinClassName,
                          final IMixinInfo mixinInfo) {
    }

}
