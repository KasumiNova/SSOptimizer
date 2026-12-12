package github.kasuminova.ssoptimizer.mixin.combat;

import github.kasuminova.ssoptimizer.common.combat.BatchRemovable;
import github.kasuminova.ssoptimizer.common.combat.ObjectRepositoryBatchCompactor;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * 为 {@code ObjectRepository} 增加可重入批量移除保序压缩能力。
 * 批删期间保留 {@code forFastContains}、{@code maps} 与 {@code listener} 的即时语义，
 * 仅将各分类 {@code ArrayList} 的移除合并为单遍双指针就地压缩。
 */
@Mixin(targets = GameClassNames.OBJECT_REPOSITORY_DOTTED, remap = false)
public abstract class ObjectRepositoryBatchRemoveMixin implements BatchRemovable {

    @Unique
    private transient volatile ObjectRepositoryBatchCompactor ssoptimizer$compactor;

    @Redirect(
            method = "remove(Ljava/lang/Object;)Z",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/List;remove(Ljava/lang/Object;)Z"
            )
    )
    private boolean ssoptimizer$deferListRemove(final List<?> list, final Object obj) {
        final ObjectRepositoryBatchCompactor compactor = this.ssoptimizer$compactor;
        if (compactor != null && compactor.isBatchActive()) {
            compactor.deferRemove(list, obj);
            return true;
        }
        return list.remove(obj);
    }

    @Inject(method = "add(Ljava/lang/Object;)Z", at = @At("HEAD"))
    private void ssoptimizer$flushPendingBeforeReAdd(final Object obj, final CallbackInfoReturnable<Boolean> cir) {
        final ObjectRepositoryBatchCompactor compactor = this.ssoptimizer$compactor;
        if (compactor != null) {
            compactor.beforeAdd(obj);
        }
    }

    @Inject(method = "getList(Ljava/lang/Class;)Ljava/util/List;", at = @At("RETURN"))
    private void ssoptimizer$compactDirtyListOnRead(final Class<?> cls, final CallbackInfoReturnable<List<?>> cir) {
        final ObjectRepositoryBatchCompactor compactor = this.ssoptimizer$compactor;
        if (compactor != null) {
            compactor.compactIfDirty(cir.getReturnValue());
        }
    }

    @Inject(method = "clear()V", at = @At("HEAD"))
    private void ssoptimizer$clearPendingOnClear(final CallbackInfo ci) {
        final ObjectRepositoryBatchCompactor compactor = this.ssoptimizer$compactor;
        if (compactor != null) {
            compactor.onClear();
        }
    }

    @Override
    public void ssoptimizer$beginBatchRemove() {
        ObjectRepositoryBatchCompactor compactor = this.ssoptimizer$compactor;
        if (compactor == null) {
            compactor = new ObjectRepositoryBatchCompactor();
            this.ssoptimizer$compactor = compactor;
        }
        compactor.beginBatchRemove();
    }

    @Override
    public void ssoptimizer$endBatchRemove() {
        final ObjectRepositoryBatchCompactor compactor = this.ssoptimizer$compactor;
        if (compactor != null) {
            compactor.endBatchRemove();
        }
    }
}
