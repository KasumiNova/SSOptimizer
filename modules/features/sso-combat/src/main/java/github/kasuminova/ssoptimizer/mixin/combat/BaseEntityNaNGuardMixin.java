package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.entities.BaseEntity;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.combat.CombatNaNGuard;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipAiWrapperOwnerAccess;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * NaN/Inf 写入守卫。setHitpoints/setFacing/setAngularVelocity 均为单条 PUTFIELD 纯字段写入，
 * 改用 PUTFIELD @Redirect 条件写入，消除每次调用的可取消 @Inject CallbackInfo 分配；
 * 值合法时执行原字段写，值非法时跳过写入，语义与原 HEAD cancel 等价。
 */
@Mixin(targets = GameClassNames.BASE_ENTITY_DOTTED, remap = false)
public abstract class BaseEntityNaNGuardMixin {

    @Shadow(remap = false)
    private float hitpoints;

    @Shadow(remap = false)
    private float facing;

    @Shadow(remap = false)
    private float angularVelocity;

    @Redirect(
            method = "setHitpoints(F)V",
            remap = false,
            at = @At(
                    value = "FIELD",
                    opcode = Opcodes.PUTFIELD,
                    target = "Lcom/fs/starfarer/combat/entities/BaseEntity;hitpoints:F"
            )
    )
    private void ssoptimizer$nanHitpointsGuard(final BaseEntity self, final float value) {
        if (!CombatNaNGuard.shouldRejectHitpoints(value, self)) {
            this.hitpoints = value;
        }
    }

    @Redirect(
            method = "setFacing(F)V",
            remap = false,
            at = @At(
                    value = "FIELD",
                    opcode = Opcodes.PUTFIELD,
                    target = "Lcom/fs/starfarer/combat/entities/BaseEntity;facing:F"
            )
    )
    private void ssoptimizer$nanFacingGuard(final BaseEntity self, final float value) {
        if (!CombatNaNGuard.shouldRejectFacing(value, self)) {
            this.facing = value;
        }
    }

    @Redirect(
            method = "setAngularVelocity(F)V",
            remap = false,
            at = @At(
                    value = "FIELD",
                    opcode = Opcodes.PUTFIELD,
                    target = "Lcom/fs/starfarer/combat/entities/BaseEntity;angularVelocity:F"
            )
    )
    private void ssoptimizer$nanAngularVelocityGuard(final BaseEntity self, final float value) {
        if (!CombatNaNGuard.shouldRejectAngularVelocity(value, self)) {
            this.angularVelocity = value;
        }
    }

    @Inject(method = "setAI(Lcom/fs/starfarer/combat/ai/AI;)V", at = @At("HEAD"))
    private void ssoptimizer$bindShipAiWrapperOwner(final AI ai, final CallbackInfo ci) {
        if ((Object) this instanceof Ship ship && ai instanceof ShipAiWrapperOwnerAccess wrapper) {
            wrapper.ssoptimizer$setOwnerShip(ship);
        }
    }

}
