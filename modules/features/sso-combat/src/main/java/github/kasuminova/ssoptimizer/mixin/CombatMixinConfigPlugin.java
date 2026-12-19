package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.service.MixinService;

public final class CombatMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final String LAYERED_RENDERER_FAST_MIXIN =
            MIXIN_PACKAGE_PREFIX + "combat.LayeredRendererFastMixin";
    private static final String LAYERED_RENDERER_GET_LIST_LINKED_HASH_SET_DESC =
            "(Ljava/lang/Enum;)Ljava/util/LinkedHashSet;";

    public CombatMixinConfigPlugin() {
        super();
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.contains(".mixin.ai.") && !SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL)) {
            logger.debug("[SSOptimizer] 战斗 AI 并行已通过配置关闭，跳过 Mixin: " + mixinClassName);
            return false;
        }
        if (LAYERED_RENDERER_FAST_MIXIN.equals(mixinClassName) && isLayeredRendererAlreadySetBacked(targetClassName)) {
            logger.info("[SSOptimizer] 目标游戏 LayeredRenderer 已使用 LinkedHashSet，跳过 0.98 专用 Mixin: "
                    + mixinClassName);
            return false;
        }
        return true;
    }

    private boolean isLayeredRendererAlreadySetBacked(final String targetClassName) {
        try {
            final ClassNode node = MixinService.getService().getBytecodeProvider().getClassNode(targetClassName, false);
            if (node == null || node.methods == null) {
                return false;
            }
            for (final MethodNode method : node.methods) {
                if ("getList".equals(method.name) && LAYERED_RENDERER_GET_LIST_LINKED_HASH_SET_DESC.equals(method.desc)) {
                    return true;
                }
            }
            return false;
        } catch (final Exception e) {
            logger.warn("[SSOptimizer] 检查 LayeredRenderer.getList 签名失败，按默认行为继续织入", e);
            return false;
        }
    }
}
