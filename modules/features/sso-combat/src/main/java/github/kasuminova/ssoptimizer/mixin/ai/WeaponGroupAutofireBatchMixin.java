package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.profiler.Profiler;
import com.fs.starfarer.api.combat.AutofireAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.Weapon;
import github.kasuminova.ssoptimizer.common.combat.ai.AutofireBatchRunner;
import github.kasuminova.ssoptimizer.common.combat.ai.WeaponGroupBatchMarker;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 在主线程应用并行收集的自动开火决策。
 * 通过武器组直挂 epoch 标记 O(1) 判断是否命中本轮批处理，并从武器直挂字段消费槽位后立即作废。
 */
@Mixin(targets = GameClassNames.WEAPON_GROUP_DOTTED)
public abstract class WeaponGroupAutofireBatchMixin implements WeaponGroupBatchMarker {
    @Shadow(remap = false)
    private List<AutofireAIPlugin> ais;

    @Shadow(remap = false)
    private Ship ship;

    @Shadow(remap = false)
    public abstract boolean isAutofiring();

    @Unique
    private long ssoptimizer$batchedEpoch;

    @Override
    public long ssoptimizer$getBatchedEpoch() {
        return ssoptimizer$batchedEpoch;
    }

    @Override
    public void ssoptimizer$setBatchedEpoch(final long epoch) {
        ssoptimizer$batchedEpoch = epoch;
    }

    @Inject(method = "advanceAuto", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$applyBatchedDecisions(final boolean selected, final Object param, final float amount,
                                                   final CallbackInfo ci) {
        final long epoch = AutofireBatchRunner.currentEpoch();
        if (epoch == 0L || this.ssoptimizer$batchedEpoch != epoch) {
            return;
        }
        this.ssoptimizer$batchedEpoch = 0L;
        if (this.ship.isHulk() || !this.isAutofiring()) {
            return;
        }
        final List<AutofireAIPlugin> plugins = this.ais;
        final int count = plugins.size();
        if (count == 0) {
            return;
        }

        final Ship prevTarget = this.ship.getShipTarget();
        for (int i = 0; i < count; i++) {
            final AutofireAIPlugin plugin = plugins.get(i);
            final WeaponAPI weaponApi = plugin.getWeapon();
            if (!(weaponApi instanceof Weapon weapon)) {
                continue;
            }
            final AutofireBatchRunner.DecisionSlot slot = AutofireBatchRunner.consumeSlotForEpoch(weapon, epoch);
            final boolean fire;
            final Vector2f aim;
            final Ship targetShip;
            if (slot != null && slot.isReady()) {
                fire = slot.fire();
                aim = slot.aimOrNull();
                targetShip = slot.takeTargetShip();
            } else {
                // slot != null 表示工作线程已完成 advance 但 getter 异常，主线程只补读 getter 绝不重复推进。
                if (slot == null) {
                    Profiler.begin("Advancing weapon AI");
                    try {
                        plugin.advance(amount);
                    } finally {
                        Profiler.end();
                    }
                }
                fire = plugin.shouldFire();
                aim = plugin.getTarget();
                final ShipAPI targetApi = plugin.getTargetShip();
                targetShip = targetApi instanceof Ship s ? s : null;
            }
            this.ship.setShipTarget(targetShip);
            try {
                Profiler.begin("Advancing individual weapon");
                try {
                    weapon.advance(fire && !this.ship.isHoldFire() && !this.ship.isHoldFireOneFrame(), aim, amount);
                } finally {
                    Profiler.end();
                }
            } finally {
                this.ship.setShipTarget(prevTarget);
            }
        }
        ci.cancel();
    }
}
