package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.LayeredRenderer;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.combat.BatchRemovable;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.util.collection.FastContainsArrayList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 将 {@code CombatEngine} 的待增删与机库战机列表替换为 O(1) 成员判定列表，
 * 并在 {@code executeRemoves()} 批量移除多实体时对 {@code ObjectRepository} 与 {@code LayeredRenderer}
 * 启用单遍保序压缩作用域。
 */
@Mixin(targets = GameClassNames.COMBAT_ENGINE_DOTTED, remap = false)
public abstract class CombatEngineFastMembershipMixin {

    @Shadow
    private List<Object> objectsToAdd;

    @Shadow
    private List<Object> objectsToRemove;

    @Shadow
    private List<Ship> fightersInLaunchBays;

    @Shadow
    private ObjectRepository objects;

    @Shadow
    private LayeredRenderer<?, ?> renderer;

    @Shadow
    private void removeObjectFromEngine(final Object object) {
    }

    @Inject(method = "<init>()V", at = @At("RETURN"))
    private void ssoptimizer$replaceMembershipLists(final CallbackInfo ci) {
        if (!(this.objectsToAdd instanceof FastContainsArrayList<?>)) {
            this.objectsToAdd = this.objectsToAdd == null || this.objectsToAdd.isEmpty()
                    ? new FastContainsArrayList<>()
                    : new FastContainsArrayList<>(this.objectsToAdd);
        }
        if (!(this.objectsToRemove instanceof FastContainsArrayList<?>)) {
            this.objectsToRemove = this.objectsToRemove == null || this.objectsToRemove.isEmpty()
                    ? new FastContainsArrayList<>()
                    : new FastContainsArrayList<>(this.objectsToRemove);
        }
        if (!(this.fightersInLaunchBays instanceof FastContainsArrayList<?>)) {
            this.fightersInLaunchBays = this.fightersInLaunchBays == null || this.fightersInLaunchBays.isEmpty()
                    ? new FastContainsArrayList<>()
                    : new FastContainsArrayList<>(this.fightersInLaunchBays);
        }
    }

    @Overwrite(remap = false)
    public void executeRemoves() {
        while (!this.objectsToRemove.isEmpty()) {
            final List<Object> copy = new ArrayList<>(this.objectsToRemove);
            this.objectsToRemove.clear();
            final boolean batch = copy.size() >= 2;
            final BatchRemovable repoBatch = batch && this.objects instanceof BatchRemovable
                    ? (BatchRemovable) this.objects
                    : null;
            final BatchRemovable rendererBatch = batch && this.renderer instanceof BatchRemovable
                    ? (BatchRemovable) this.renderer
                    : null;
            if (repoBatch != null) {
                repoBatch.ssoptimizer$beginBatchRemove();
            }
            try {
                if (rendererBatch != null) {
                    rendererBatch.ssoptimizer$beginBatchRemove();
                }
                try {
                    for (int i = 0, n = copy.size(); i < n; i++) {
                        this.removeObjectFromEngine(copy.get(i));
                    }
                } finally {
                    if (rendererBatch != null) {
                        rendererBatch.ssoptimizer$endBatchRemove();
                    }
                }
            } finally {
                if (repoBatch != null) {
                    repoBatch.ssoptimizer$endBatchRemove();
                }
            }
        }
    }

}
