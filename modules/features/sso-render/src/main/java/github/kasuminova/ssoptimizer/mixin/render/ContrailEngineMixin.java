package github.kasuminova.ssoptimizer.mixin.render;

import github.kasuminova.ssoptimizer.common.render.contrail.ContrailAdvanceHelper;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailBatchHelper;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailGroupBoundsBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(targets = GameClassNames.CONTRAIL_ENGINE_DOTTED)
public abstract class ContrailEngineMixin {

    @Shadow(remap = false, aliases = "groups")
    private Map<?, ?> ssoptimizer$groups;

    @Inject(method = "render(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderContrails(float alphaScale, CallbackInfo ci) {
        if (ContrailBatchHelper.renderContrails(ssoptimizer$groups, alphaScale)) {
            ci.cancel();
        }
    }

    @Overwrite(remap = false)
    public void advance(float amount) {
        ContrailAdvanceHelper.advance(ssoptimizer$groups, amount);
    }

    /**
     * 复用原版 addSegment 唯一一次 groups.get(key) 查找结果扩张包围盒。
     * 即使后续因距离小于 minSegmentLength 早退，原版也会先写入 group.tail，且不会修改 group.width。
     */
    @Redirect(
            method = "addSegment(Ljava/lang/Object;Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;F)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"),
            remap = false
    )
    private @Nullable Object ssoptimizer$getGroupAndExpandBounds(
                                                                 Map<?, ?> map, @Nullable Object mapKey, @Nullable Object key, @Nullable Vector2f pos,
                                                                 @Nullable Vector2f vel, float alphaMult
    ) {
        Object groupObj = map.get(mapKey);
        if (pos != null && groupObj instanceof ContrailGroupBoundsBridge bounds && bounds.ssoptimizer$isBoundsValid()) {
            float halfWidth = Math.abs(((ContrailGroupAccessor) groupObj).ssoptimizer$getWidth()) * 0.5f;
            bounds.ssoptimizer$expandBounds(pos.x, pos.y, halfWidth);
        }
        return groupObj;
    }

}
