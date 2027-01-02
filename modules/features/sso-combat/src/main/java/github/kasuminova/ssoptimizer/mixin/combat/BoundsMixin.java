package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.Bounds;
import github.kasuminova.ssoptimizer.common.combat.collision.BoundsFastAccess;
import github.kasuminova.ssoptimizer.common.combat.collision.BoundsPoseCache;
import github.kasuminova.ssoptimizer.common.combat.collision.BoundsSegmentOwnerAccess;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(targets = "com.fs.starfarer.combat.Bounds", remap = false)
public abstract class BoundsMixin implements BoundsFastAccess {

    @Shadow
    public List<Bounds.BoundsSegment> segments;

    @Shadow
    public List<Bounds.BoundsSegment> origSegments;

    @Unique
    private BoundsPoseCache ssoptimizer$poseCache = new BoundsPoseCache();

    @Inject(method = "addSegment(FFFF)V", at = @At("RETURN"))
    private void ssoptimizer$onAddSegment(final float x1, final float y1,
                                          final float x2, final float y2,
                                          final CallbackInfo ci) {
        final int origSize = this.origSegments.size();
        if (origSize > 0) {
            ((BoundsSegmentOwnerAccess) (Object) this.origSegments.get(origSize - 1)).ssoptimizer$setOwner(this);
        }
        final int segSize = this.segments.size();
        if (segSize > 0) {
            ((BoundsSegmentOwnerAccess) (Object) this.segments.get(segSize - 1)).ssoptimizer$setOwner(this);
        }
        this.ssoptimizer$poseCache.invalidate();
    }

    @Inject(method = "clear()V", at = @At("HEAD"))
    private void ssoptimizer$detachOwnersBeforeClear(final CallbackInfo ci) {
        for (int i = 0, n = this.origSegments.size(); i < n; i++) {
            ((BoundsSegmentOwnerAccess) (Object) this.origSegments.get(i)).ssoptimizer$setOwner(null);
        }
        for (int i = 0, n = this.segments.size(); i < n; i++) {
            ((BoundsSegmentOwnerAccess) (Object) this.segments.get(i)).ssoptimizer$setOwner(null);
        }
    }

    @Inject(method = "clear()V", at = @At("RETURN"))
    private void ssoptimizer$onClear(final CallbackInfo ci) {
        this.ssoptimizer$poseCache.clearBounds();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/combat/Bounds;", at = @At("RETURN"))
    private void ssoptimizer$onClone(final CallbackInfoReturnable<Bounds> cir) {
        final Bounds cloned = cir.getReturnValue();
        if (cloned != null) {
            ((BoundsMixin) (Object) cloned).ssoptimizer$resetAfterClone();
        }
    }

    @Unique
    private void ssoptimizer$resetAfterClone() {
        // Object.clone() 会浅拷贝缓存引用，克隆体必须持有独立 BoundsPoseCache 并重新绑定线段属主。
        this.ssoptimizer$poseCache = new BoundsPoseCache();
        for (int i = 0, n = this.origSegments.size(); i < n; i++) {
            ((BoundsSegmentOwnerAccess) (Object) this.origSegments.get(i)).ssoptimizer$setOwner(this);
        }
        for (int i = 0, n = this.segments.size(); i < n; i++) {
            ((BoundsSegmentOwnerAccess) (Object) this.segments.get(i)).ssoptimizer$setOwner(this);
        }
    }

    @Overwrite
    public void rotateAndTranslate(final float angle, final Vector2f loc) {
        final float locX = loc.x;
        final float locY = loc.y;
        final BoundsPoseCache cache = this.ssoptimizer$poseCache;
        if (cache.isPoseHit(angle, locX, locY, this.origSegments.size())) {
            return;
        }
        // 并行 AI 期间主线程会内联执行模组 AI，因此未命中路径对所有线程统一加实例锁。
        synchronized (this) {
            if (cache.isPoseHit(angle, locX, locY, this.origSegments.size())) {
                return;
            }
            cache.recomputeWorld(angle, locX, locY, this.origSegments, this.segments, this);
        }
    }

    @Override
    @Unique
    public float[] ssoptimizer$getWorldSegs() {
        return this.ssoptimizer$poseCache.worldSegs();
    }

    @Override
    @Unique
    public int ssoptimizer$getWorldSegCount() {
        return this.ssoptimizer$poseCache.worldSegCount();
    }

    @Override
    @Unique
    public float ssoptimizer$getWorldMinX() {
        return this.ssoptimizer$poseCache.worldMinX();
    }

    @Override
    @Unique
    public float ssoptimizer$getWorldMinY() {
        return this.ssoptimizer$poseCache.worldMinY();
    }

    @Override
    @Unique
    public float ssoptimizer$getWorldMaxX() {
        return this.ssoptimizer$poseCache.worldMaxX();
    }

    @Override
    @Unique
    public float ssoptimizer$getWorldMaxY() {
        return this.ssoptimizer$poseCache.worldMaxY();
    }

    @Override
    @Unique
    public boolean ssoptimizer$ensureWorldSegsReady() {
        final BoundsPoseCache cache = this.ssoptimizer$poseCache;
        if (cache.isWorldCacheFresh(this.segments.size())) {
            return cache.worldSegCount() > 0;
        }
        synchronized (this) {
            return cache.ensureWorldSegsReady(this.segments);
        }
    }

    @Override
    @Unique
    public void ssoptimizer$invalidate() {
        this.ssoptimizer$poseCache.invalidate();
    }

}
