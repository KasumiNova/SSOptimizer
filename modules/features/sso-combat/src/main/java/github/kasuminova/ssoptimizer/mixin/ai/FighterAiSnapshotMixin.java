package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipwideAIFlags;
import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.ai.FighterAI;
import com.fs.starfarer.combat.ai.FighterWing;
import com.fs.starfarer.combat.ai.movement.maneuvers.Maneuver;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/**
 * 为战机编队成员迭代提供快照，避免与工作线程或主线程的增删冲突。
 * 编队领袖或机动在 {@code instanceof} 后失效时返回 {@code null}，使原调用点跳过对应分支；
 * 同时将 {@code getCarrierTarget} 改为单次读取自定义标志并做类型与空值校验，消除跨船并发读取的 TOCTOU 空指针。
 */
@Mixin(targets = GameClassNames.FIGHTER_AI)
public abstract class FighterAiSnapshotMixin {

    @Redirect(
            method = "*",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/ai/FighterWing;getMembers()Ljava/util/List;"
            ),
            remap = false
    )
    private List<Ship> ssoptimizer$snapshotWingMembers(FighterWing wing) {
        return new ArrayList<>(wing.getMembers());
    }

    @Redirect(
            method = "*",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/entities/Ship;getAI()Lcom/fs/starfarer/combat/ai/AI;"
            ),
            remap = false
    )
    private @Nullable AI ssoptimizer$guardGetAi(final @Nullable Ship ship) {
        return ship != null ? ship.getAI() : null;
    }

    @Redirect(
            method = "*",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/ai/FighterAI;getCurrentManeuver()Lcom/fs/starfarer/combat/ai/movement/maneuvers/Maneuver;"
            ),
            remap = false
    )
    private @Nullable Maneuver ssoptimizer$guardCurrentManeuver(final @Nullable FighterAI ai) {
        return ai != null ? ai.getCurrentManeuver() : null;
    }

    @Inject(
            method = "getCarrierTarget(Lcom/fs/starfarer/combat/entities/Ship;)Lcom/fs/starfarer/combat/entities/Ship;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void ssoptimizer$safeGetCarrierTarget(final @Nullable Ship carrier,
                                                         final CallbackInfoReturnable<Ship> cir) {
        if (carrier == null) {
            cir.setReturnValue(null);
            return;
        }
        final AI aiObj = carrier.getAI();
        if (aiObj instanceof ShipAIPlugin ai) {
            final ShipwideAIFlags flags = ai.getAIFlags();
            if (flags != null) {
                final Object carrierTarget = flags.getCustom(ShipwideAIFlags.AIFlags.CARRIER_FIGHTER_TARGET);
                if (carrierTarget instanceof Ship target
                        && !target.isHulk()
                        && (!target.isFriendOf(carrier) || !target.isFighter())) {
                    cir.setReturnValue(target);
                    return;
                }
                final Object maneuverTarget = flags.getCustom(ShipwideAIFlags.AIFlags.MANEUVER_TARGET);
                if (maneuverTarget instanceof Ship target
                        && !target.isHulk()
                        && target.isEnemyOf(carrier)) {
                    cir.setReturnValue(target);
                    return;
                }
            }
        }
        final Ship shipTarget = carrier.getShipTarget();
        if (shipTarget != null
                && !shipTarget.isHulk()
                && (!shipTarget.isFriendOf(carrier) || !shipTarget.isFighter())) {
            cir.setReturnValue(shipTarget);
            return;
        }
        cir.setReturnValue(null);
    }

}
