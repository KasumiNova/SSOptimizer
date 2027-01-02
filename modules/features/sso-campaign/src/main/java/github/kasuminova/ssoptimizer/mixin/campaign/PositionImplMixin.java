package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.ui.PositionImpl;
import github.kasuminova.ssoptimizer.common.campaign.ui.PositionHierarchyState;
import github.kasuminova.ssoptimizer.common.campaign.ui.PositionSortHelper;
import github.kasuminova.ssoptimizer.common.campaign.ui.PositionSortTracker;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(targets = GameMixinSignatures.PositionImpl.TARGET_CLASS, remap = false)
public abstract class PositionImplMixin implements PositionSortTracker {

    @Shadow
    private List<PositionImpl>     children;
    @Shadow
    private @Nullable PositionImpl parent;
    @Shadow
    private @Nullable PositionImpl base;

    @Shadow
    private boolean        suspendRecompute;
    @Shadow
    private boolean        withSort;
    @Shadow
    private static boolean suspendSort;

    @Unique
    private @Nullable PositionHierarchyState ssoptimizer$hierarchyState;

    @Unique
    private @Nullable PositionHierarchyState ssoptimizer$hierarchyStateOrNull() {
        final PositionHierarchyState state = this.ssoptimizer$hierarchyState;
        if (state == null || state.owner == this) {
            return state;
        }
        // PositionImpl.clone() 浅拷贝后，新实例必须与原宿主隔离排序与父子追踪状态。
        this.ssoptimizer$hierarchyState = null;
        return null;
    }

    @Unique
    private PositionHierarchyState ssoptimizer$ensureHierarchyState() {
        PositionHierarchyState state = this.ssoptimizer$hierarchyState;
        if (state == null || state.owner != this) {
            state = new PositionHierarchyState(this);
            this.ssoptimizer$hierarchyState = state;
        }
        return state;
    }

    @Override
    public void ssoptimizer$markChildrenSortDirty() {
        final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
        if (state != null) {
            state.childrenSortDirty = true;
        }
    }

    @Override
    public void ssoptimizer$onAddedToParent(final PositionImpl owner) {
        final PositionHierarchyState state = ssoptimizer$ensureHierarchyState();
        if (state.ownerParent == null) {
            state.ownerParent = owner;
        } else if (state.ownerParent != owner) {
            state.hasMultipleOwners = true;
        }
    }

    @Override
    public void ssoptimizer$onRemovedFromParent(final PositionImpl owner) {
        final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
        if (state != null && state.ownerParent == owner) {
            state.ownerParent = null;
        }
    }

    @Inject(method = "add(ILcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onAddChildAt(final int index, final @Nullable PositionImpl child, final CallbackInfo ci) {
        ssoptimizer$recordChildAdded(child);
    }

    @Inject(method = "add(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onAddChild(final @Nullable PositionImpl child, final CallbackInfo ci) {
        ssoptimizer$recordChildAdded(child);
    }

    @Inject(method = "remove(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onRemoveChild(final @Nullable PositionImpl child, final CallbackInfo ci) {
        ssoptimizer$recordChildRemoved(child);
    }

    @Inject(method = "remove2(Lcom/fs/starfarer/api/ui/PositionAPI;)V", at = @At("HEAD"), require = 0, remap = false)
    private void ssoptimizer$onRemoveChildApi(final @Nullable PositionAPI child, final CallbackInfo ci) {
        ssoptimizer$recordChildRemoved(child);
    }

    @Inject(method = "clearChildren()V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onClearChildren(final CallbackInfo ci) {
        final PositionImpl self = (PositionImpl) (Object) this;
        for (int i = 0, size = this.children.size(); i < size; i++) {
            final PositionImpl child = this.children.get(i);
            if (child != null) {
                ((PositionSortTracker) (Object) child).ssoptimizer$onRemovedFromParent(self);
            }
        }
        final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
        if (state != null) {
            state.childrenSortDirty = true;
            state.containsSelf = false;
        }
    }

    @Inject(
            method = "relativeTo(Lcom/fs/starfarer/ui/PositionImpl;FFFFFF)Lcom/fs/starfarer/ui/PositionImpl;",
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$onRelativeTo(final @Nullable PositionImpl newBase,
                                          final float parentFractionX,
                                          final float parentFractionY,
                                          final float selfFractionX,
                                          final float selfFractionY,
                                          final float alignOffsetX,
                                          final float alignOffsetY,
                                          final CallbackInfoReturnable<PositionImpl> cir) {
        if (this.base != newBase) {
            ssoptimizer$notifyBaseChanged();
        }
    }

    @Inject(method = "set(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onSet(final @Nullable PositionImpl other, final CallbackInfo ci) {
        if (other != null && this.base != other.getBase()) {
            ssoptimizer$notifyBaseChanged();
        }
    }

    @Inject(method = "setBase(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), require = 0, remap = false)
    private void ssoptimizer$onSetBase(final @Nullable PositionImpl newBase, final CallbackInfo ci) {
        if (this.base != newBase) {
            ssoptimizer$notifyBaseChanged();
        }
    }

    @Redirect(
            method = "recompute()V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;contains(Ljava/lang/Object;)Z"),
            remap = false
    )
    private boolean ssoptimizer$fastContainsSelf(final List<PositionImpl> list, final @Nullable Object candidate) {
        if (candidate == (Object) this) {
            final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
            return state != null && state.containsSelf;
        }
        return list.contains(candidate);
    }

    @Overwrite(remap = false)
    private void sortChildren() {
        if (!this.suspendRecompute && this.withSort && !suspendSort) {
            final PositionHierarchyState state = ssoptimizer$ensureHierarchyState();
            final int multiEpoch = PositionHierarchyState.multiOwnerBaseEpoch();
            if (state.childrenSortDirty || state.lastSortedMultiEpoch != multiEpoch) {
                PositionSortHelper.sortByAnchor(this.children, PositionImpl::getBase);
                state.childrenSortDirty = false;
                state.lastSortedMultiEpoch = multiEpoch;
            }
        }
    }

    @Unique
    private void ssoptimizer$recordChildAdded(final @Nullable PositionImpl child) {
        if (child == (Object) this) {
            final PositionHierarchyState state = ssoptimizer$ensureHierarchyState();
            state.childrenSortDirty = true;
            state.containsSelf = true;
        } else {
            final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
            if (state != null) {
                state.childrenSortDirty = true;
            }
        }
        if (child != null) {
            ((PositionSortTracker) (Object) child).ssoptimizer$onAddedToParent((PositionImpl) (Object) this);
        }
    }

    @Unique
    private void ssoptimizer$recordChildRemoved(final @Nullable Object child) {
        final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
        if (state != null) {
            state.childrenSortDirty = true;
            if (child == (Object) this) {
                state.containsSelf = false;
            }
        }
        if (child instanceof PositionSortTracker tracker) {
            tracker.ssoptimizer$onRemovedFromParent((PositionImpl) (Object) this);
        }
    }

    @Unique
    private void ssoptimizer$notifyBaseChanged() {
        final PositionHierarchyState state = ssoptimizer$hierarchyStateOrNull();
        if (state != null && state.hasMultipleOwners) {
            PositionHierarchyState.bumpMultiOwnerBaseEpoch();
            return;
        }
        final PositionImpl currentParent = this.parent;
        if (currentParent != null) {
            ((PositionSortTracker) (Object) currentParent).ssoptimizer$markChildrenSortDirty();
        }
        final PositionImpl ownerParent = state != null ? state.ownerParent : null;
        if (ownerParent != null && ownerParent != currentParent) {
            ((PositionSortTracker) (Object) ownerParent).ssoptimizer$markChildrenSortDirty();
        }
    }

}
