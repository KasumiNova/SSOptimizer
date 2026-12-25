package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.ui.PositionImpl;
import github.kasuminova.ssoptimizer.common.campaign.ui.PositionSortHelper;
import github.kasuminova.ssoptimizer.common.campaign.ui.PositionSortTracker;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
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
    private List<PositionImpl> children;
    @Shadow
    private PositionImpl parent;
    @Shadow
    private PositionImpl base;
    @Shadow
    private boolean suspendRecompute;
    @Shadow
    private boolean withSort;
    @Shadow
    private static boolean suspendSort;

    @Unique
    private static int ssoptimizer$multiOwnerBaseEpoch;

    @Unique
    private boolean ssoptimizer$childrenSortDirty = true;

    @Unique
    private int ssoptimizer$lastSortedMultiEpoch = -1;

    @Unique
    private boolean ssoptimizer$containsSelf;

    @Unique
    private PositionImpl ssoptimizer$ownerParent;

    @Unique
    private boolean ssoptimizer$hasMultipleOwners;

    @Override
    public void ssoptimizer$markChildrenSortDirty() {
        this.ssoptimizer$childrenSortDirty = true;
    }

    @Override
    public void ssoptimizer$onAddedToParent(final PositionImpl owner) {
        if (this.ssoptimizer$ownerParent == null) {
            this.ssoptimizer$ownerParent = owner;
        } else if (this.ssoptimizer$ownerParent != owner) {
            this.ssoptimizer$hasMultipleOwners = true;
        }
    }

    @Override
    public void ssoptimizer$onRemovedFromParent(final PositionImpl owner) {
        if (this.ssoptimizer$ownerParent == owner) {
            this.ssoptimizer$ownerParent = null;
        }
    }

    @Inject(method = "add(ILcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onAddChildAt(final int index, final PositionImpl child, final CallbackInfo ci) {
        ssoptimizer$recordChildAdded(child);
    }

    @Inject(method = "add(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onAddChild(final PositionImpl child, final CallbackInfo ci) {
        ssoptimizer$recordChildAdded(child);
    }

    @Inject(method = "remove(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onRemoveChild(final PositionImpl child, final CallbackInfo ci) {
        ssoptimizer$recordChildRemoved(child);
    }

    @Inject(method = "remove2(Lcom/fs/starfarer/api/ui/PositionAPI;)V", at = @At("HEAD"), require = 0, remap = false)
    private void ssoptimizer$onRemoveChildApi(final PositionAPI child, final CallbackInfo ci) {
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
        this.ssoptimizer$childrenSortDirty = true;
        this.ssoptimizer$containsSelf = false;
    }

    @Inject(
            method = "relativeTo(Lcom/fs/starfarer/ui/PositionImpl;FFFFFF)Lcom/fs/starfarer/ui/PositionImpl;",
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$onRelativeTo(final PositionImpl newBase,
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
    private void ssoptimizer$onSet(final PositionImpl other, final CallbackInfo ci) {
        if (other != null && this.base != other.getBase()) {
            ssoptimizer$notifyBaseChanged();
        }
    }

    @Inject(method = "setBase(Lcom/fs/starfarer/ui/PositionImpl;)V", at = @At("HEAD"), require = 0, remap = false)
    private void ssoptimizer$onSetBase(final PositionImpl newBase, final CallbackInfo ci) {
        if (this.base != newBase) {
            ssoptimizer$notifyBaseChanged();
        }
    }

    @Redirect(
            method = "recompute()V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;contains(Ljava/lang/Object;)Z"),
            remap = false
    )
    private boolean ssoptimizer$fastContainsSelf(final List<PositionImpl> list, final Object candidate) {
        return candidate == (Object) this ? this.ssoptimizer$containsSelf : list.contains(candidate);
    }

    @Overwrite(remap = false)
    private void sortChildren() {
        if (!this.suspendRecompute && this.withSort && !suspendSort) {
            final int multiEpoch = ssoptimizer$multiOwnerBaseEpoch;
            if (this.ssoptimizer$childrenSortDirty || this.ssoptimizer$lastSortedMultiEpoch != multiEpoch) {
                PositionSortHelper.sortByAnchor(this.children, PositionImpl::getBase);
                this.ssoptimizer$childrenSortDirty = false;
                this.ssoptimizer$lastSortedMultiEpoch = multiEpoch;
            }
        }
    }

    @Unique
    private void ssoptimizer$recordChildAdded(final PositionImpl child) {
        this.ssoptimizer$childrenSortDirty = true;
        if (child == (Object) this) {
            this.ssoptimizer$containsSelf = true;
        }
        if (child != null) {
            ((PositionSortTracker) (Object) child).ssoptimizer$onAddedToParent((PositionImpl) (Object) this);
        }
    }

    @Unique
    private void ssoptimizer$recordChildRemoved(final Object child) {
        this.ssoptimizer$childrenSortDirty = true;
        if (child == (Object) this) {
            this.ssoptimizer$containsSelf = false;
        }
        if (child instanceof PositionSortTracker tracker) {
            tracker.ssoptimizer$onRemovedFromParent((PositionImpl) (Object) this);
        }
    }

    @Unique
    private void ssoptimizer$notifyBaseChanged() {
        if (this.ssoptimizer$hasMultipleOwners) {
            ssoptimizer$multiOwnerBaseEpoch++;
            return;
        }
        if (this.parent != null) {
            ((PositionSortTracker) (Object) this.parent).ssoptimizer$markChildrenSortDirty();
        }
        if (this.ssoptimizer$ownerParent != null && this.ssoptimizer$ownerParent != this.parent) {
            ((PositionSortTracker) (Object) this.ssoptimizer$ownerParent).ssoptimizer$markChildrenSortDirty();
        }
    }
}
