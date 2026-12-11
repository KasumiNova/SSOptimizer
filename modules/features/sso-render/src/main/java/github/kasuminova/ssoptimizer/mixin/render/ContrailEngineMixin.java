package github.kasuminova.ssoptimizer.mixin.render;

import github.kasuminova.ssoptimizer.common.render.contrail.ContrailAdvanceHelper;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailBatchHelper;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailGroupBoundsBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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
     * addSegment 早退路径（距离小于 minSegmentLength）也会先写入 group.tail，
     * 因此在各返回路径统一将新位置扩张进已建立的包围盒。
     */
    @Inject(
            method = "addSegment(Ljava/lang/Object;Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;F)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$expandBoundsOnAddSegment(
            Object key, Vector2f pos, Vector2f vel, float alphaMult, CallbackInfo ci
    ) {
        if (pos == null || this.ssoptimizer$groups == null) {
            return;
        }
        Object groupObj = this.ssoptimizer$groups.get(key);
        if (groupObj instanceof ContrailGroupBoundsBridge bounds && bounds.ssoptimizer$isBoundsValid()) {
            float halfWidth = Math.abs(((ContrailGroupAccessor) groupObj).ssoptimizer$getWidth()) * 0.5f;
            bounds.ssoptimizer$expandBounds(pos.x, pos.y, halfWidth);
        }
    }
}
