package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.Bounds;
import github.kasuminova.ssoptimizer.common.combat.collision.BoundsFastAccess;
import github.kasuminova.ssoptimizer.common.combat.collision.BoundsSegmentOwnerAccess;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "com.fs.starfarer.combat.Bounds$BoundsSegment", remap = false)
public abstract class BoundsSegmentMixin implements BoundsSegmentOwnerAccess {

    @Unique
    private @Nullable BoundsFastAccess ssoptimizer$owner;

    @Override
    @Unique
    public void ssoptimizer$setOwner(final @Nullable BoundsFastAccess owner) {
        this.ssoptimizer$owner = owner;
    }

    @Inject(method = "set(FFFF)V", at = @At("RETURN"))
    private void ssoptimizer$invalidateOwnerOnSet(final float x1, final float y1,
                                                  final float x2, final float y2,
                                                  final CallbackInfo ci) {
        final BoundsFastAccess owner = this.ssoptimizer$owner;
        if (owner != null) {
            owner.ssoptimizer$invalidate();
        }
    }

    @Inject(method = "clone()Lcom/fs/starfarer/combat/Bounds$BoundsSegment;", at = @At("RETURN"))
    private void ssoptimizer$detachOwnerOnClone(final CallbackInfoReturnable<Bounds.BoundsSegment> cir) {
        final Bounds.BoundsSegment cloned = cir.getReturnValue();
        if (cloned != null) {
            ((BoundsSegmentOwnerAccess) (Object) cloned).ssoptimizer$setOwner(null);
        }
    }

}
