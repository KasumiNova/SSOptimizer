package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.loading.specs.SlotNode;
import com.fs.starfarer.prototype.Utils;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipFacingTrigCache;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 在 {@code WeaponSlot.computePosition} 中复用 {@link ShipFacingTrigCache} 的朝向三角缓存，
 * 避免每门武器每帧重复执行 {@code Math.cos}/{@code Math.sin}。
 */
@Mixin(targets = "com.fs.starfarer.loading.specs.WeaponSlot", remap = false)
public abstract class WeaponSlotFacingCacheMixin {

    @Shadow
    public abstract SlotNode getNode();

    @Shadow
    public abstract float getAngle();

    @Inject(
            method = "computePosition(Lcom/fs/starfarer/api/combat/CombatEntityAPI;)Lorg/lwjgl/util/vector/Vector2f;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void ssoptimizer$computePositionCached(final CombatEntityAPI entity,
                                                   final CallbackInfoReturnable<Vector2f> cir) {
        if (!(entity instanceof ShipFacingTrigCache cache)) {
            return;
        }
        final Vector2f local = this.getNode().getLocation();
        final float facing = entity.getFacing();
        final Vector2f loc = entity.getLocation();
        final float cos = cache.ssoptimizer$getFacingCos(facing);
        final float sin = cache.ssoptimizer$getFacingSin(facing);
        final float rx = loc.x + local.x * cos - local.y * sin;
        final float ry = loc.y + local.x * sin + local.y * cos;
        cir.setReturnValue(new Vector2f(rx, ry));
    }

    @Inject(
            method = "computePosition(Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lorg/lwjgl/util/vector/Vector2f;)Lorg/lwjgl/util/vector/Vector2f;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void ssoptimizer$computePositionWithOffsetApi(final CombatEntityAPI entity,
                                                          final Vector2f offset,
                                                          final CallbackInfoReturnable<Vector2f> cir) {
        if (!(entity instanceof ShipFacingTrigCache cache)) {
            return;
        }
        final Vector2f local = this.getNode().getLocation();
        final float facing = entity.getFacing();
        final Vector2f loc = entity.getLocation();
        final float cos = cache.ssoptimizer$getFacingCos(facing);
        final float sin = cache.ssoptimizer$getFacingSin(facing);
        if (offset == null) {
            cir.setReturnValue(new Vector2f(
                    loc.x + local.x * cos - local.y * sin,
                    loc.y + local.x * sin + local.y * cos));
            return;
        }
        final Vector2f rotatedOffset = Utils.rotate(offset, this.getAngle());
        rotatedOffset.negate();
        final float ox = local.x + rotatedOffset.x;
        final float oy = local.y + rotatedOffset.y;
        cir.setReturnValue(new Vector2f(
                loc.x + ox * cos - oy * sin,
                loc.y + ox * sin + oy * cos));
    }

    @Inject(
            method = "computePosition(Lcom/fs/starfarer/combat/entities/Ship;Lorg/lwjgl/util/vector/Vector2f;)Lorg/lwjgl/util/vector/Vector2f;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void ssoptimizer$computePositionWithOffsetShip(final Ship ship,
                                                           final Vector2f offset,
                                                           final CallbackInfoReturnable<Vector2f> cir) {
        if (!(ship instanceof ShipFacingTrigCache cache)) {
            return;
        }
        final Vector2f local = this.getNode().getLocation();
        final float facing = ship.getFacing();
        final Vector2f loc = ship.getLocation();
        final float cos = cache.ssoptimizer$getFacingCos(facing);
        final float sin = cache.ssoptimizer$getFacingSin(facing);
        if (offset == null) {
            cir.setReturnValue(new Vector2f(
                    loc.x + local.x * cos - local.y * sin,
                    loc.y + local.x * sin + local.y * cos));
            return;
        }
        final Vector2f rotatedOffset = Utils.rotate(offset, this.getAngle());
        rotatedOffset.negate();
        final float ox = local.x + rotatedOffset.x;
        final float oy = local.y + rotatedOffset.y;
        cir.setReturnValue(new Vector2f(
                loc.x + ox * cos - oy * sin,
                loc.y + ox * sin + oy * cos));
    }

}
