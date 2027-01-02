package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.CollisionEntity;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionPairAccess;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(targets = "com.fs.starfarer.combat.CollisionHandlerImpl$CollisionPair", remap = false)
public abstract class CollisionPairMixin implements Cloneable, CollisionPairAccess {

    @Shadow
    public @Nullable CollisionEntity one;

    @Shadow
    public @Nullable CollisionEntity two;

    @Shadow
    public float collisionDuration;

    @Shadow
    public boolean isNew;

    @Shadow
    public boolean handledThisFrame;

    @Override
    @Unique
    public @Nullable CollisionEntity ssoptimizer$getOne() {
        return this.one;
    }

    @Override
    @Unique
    public @Nullable CollisionEntity ssoptimizer$getTwo() {
        return this.two;
    }

    @Override
    @Unique
    public void ssoptimizer$setEntities(final @Nullable CollisionEntity one, final @Nullable CollisionEntity two) {
        this.one = one;
        this.two = two;
    }

    @Override
    @Unique
    public boolean ssoptimizer$isHandledThisFrame() {
        return this.handledThisFrame;
    }

    @Override
    @Unique
    public void ssoptimizer$setHandledThisFrame(final boolean handled) {
        this.handledThisFrame = handled;
    }

    @Override
    @Unique
    public float ssoptimizer$getCollisionDuration() {
        return this.collisionDuration;
    }

    @Override
    @Unique
    public void ssoptimizer$markExisting(final float dt) {
        this.handledThisFrame = true;
        this.collisionDuration += dt;
        this.isNew = false;
    }

    @Override
    @Unique
    public CollisionPairAccess ssoptimizer$createProbe() {
        try {
            final CollisionPairAccess probe = (CollisionPairAccess) super.clone();
            probe.ssoptimizer$setEntities(null, null);
            return probe;
        } catch (final CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }

}
