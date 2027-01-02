package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.combat.ai.IndexedDeployedSet;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * 将 {@code deployed} 替换为带 O(1) 舰船与战机联队反向索引的并发集合，
 * 既消除 AI 工作线程迭代时的并发修改，又消除 {@code findDeployedFleetMember} 的线性遍历。
 */
@Mixin(targets = GameClassNames.COMBAT_FLEET_MANAGER_DOTTED)
public abstract class CombatFleetManagerConcurrentSetMixin {

    @Shadow(remap = false)
    private Set deployed;

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void ssoptimizer$concurrentDeployed(final CallbackInfo ci) {
        if (!(this.deployed instanceof IndexedDeployedSet)) {
            final IndexedDeployedSet indexed = new IndexedDeployedSet(Math.max(16, this.deployed.size()));
            indexed.addAll(this.deployed);
            this.deployed = indexed;
        }
    }

    @Inject(
            method = "findDeployedFleetMember(Lcom/fs/starfarer/combat/entities/Ship;Ljava/util/Set;)Lcom/fs/starfarer/combat/CombatFleetManager$DeployedFleetMember;",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$fastFindDeployedFleetMember(
            final Ship ship,
            final Set<CombatFleetManager.DeployedFleetMember> set,
            final CallbackInfoReturnable<CombatFleetManager.DeployedFleetMember> cir) {
        if (ship == null) {
            cir.setReturnValue(null);
            return;
        }
        if (set instanceof IndexedDeployedSet indexed) {
            cir.setReturnValue(indexed.findByShip(ship));
        }
    }

}
