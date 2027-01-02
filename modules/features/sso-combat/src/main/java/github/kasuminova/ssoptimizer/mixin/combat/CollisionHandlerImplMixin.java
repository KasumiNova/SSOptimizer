package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.CollisionEntity;
import com.fs.starfarer.combat.CollisionHandlerImpl;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionHandlerState;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionPairAccess;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * 优化 {@code CollisionHandlerImpl} 的活跃碰撞对查询、过期清理与推离计算。
 * 注意：{@code applyCollisionImpulse} 已有 ASM 处理器 {@code CollisionImpulseClampProcessor}，此处不触碰该方法。
 */
@Mixin(targets = GameClassNames.COLLISION_HANDLER_IMPL_DOTTED, remap = false)
public abstract class CollisionHandlerImplMixin {

    @Unique
    private static final float SSOPTIMIZER_MAX_COLLISION_DURATION = 0.25f;

    @Unique
    private static final float SSOPTIMIZER_MAX_NUDGE_SPEED = 50.0f;

    @Unique
    private static final float SSOPTIMIZER_NUDGE_SPEED = 900.0f;

    @Shadow
    private Set<CollisionEntity> unusedEntities;

    @Shadow
    private Map<Object, Object> collisionPairs;

    @Unique
    private final CollisionHandlerState ssoptimizer$handlerState = new CollisionHandlerState();

    @Overwrite
    public void advance(final float dt) {
        this.unusedEntities.clear();
        if (this.collisionPairs.isEmpty()) {
            return;
        }
        final CollisionHandlerState state = this.ssoptimizer$handlerState;
        final Iterator<Object> it = this.collisionPairs.keySet().iterator();
        while (it.hasNext()) {
            final CollisionPairAccess pair = (CollisionPairAccess) it.next();
            if (!pair.ssoptimizer$isHandledThisFrame()
                    || pair.ssoptimizer$getCollisionDuration() >= SSOPTIMIZER_MAX_COLLISION_DURATION) {
                it.remove();
                state.decrementActiveCount(pair.ssoptimizer$getOne());
                state.decrementActiveCount(pair.ssoptimizer$getTwo());
            } else {
                pair.ssoptimizer$setHandledThisFrame(false);
            }
        }
    }

    @Overwrite
    public boolean isCollidable(final @Nullable CollisionEntity entity) {
        return entity != null && this.ssoptimizer$handlerState.activeCounts.getInt(entity) > 0;
    }

    @Inject(method = "nudgeEntity", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$skipInactiveNudgeEntity(final @Nullable CollisionEntity entity,
                                                     final float dt,
                                                     final CallbackInfo ci) {
        if (entity == null || this.ssoptimizer$handlerState.activeCounts.getInt(entity) <= 0) {
            ci.cancel();
        }
    }

    @Inject(method = "getCollisionPair", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$probeExistingPair(final CollisionEntity one,
                                               final CollisionEntity two,
                                               final float dt,
                                               final CallbackInfoReturnable<Object> cir) {
        final CollisionPairAccess probe = this.ssoptimizer$handlerState.probePair;
        if (probe == null || this.collisionPairs.isEmpty()) {
            return;
        }
        probe.ssoptimizer$setEntities(one, two);
        final Object existing = this.collisionPairs.get(probe);
        probe.ssoptimizer$setEntities(null, null);
        if (existing != null) {
            ((CollisionPairAccess) existing).ssoptimizer$markExisting(dt);
            cir.setReturnValue(existing);
        }
    }

    @Redirect(
            method = "getCollisionPair",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;containsKey(Ljava/lang/Object;)Z")
    )
    private boolean ssoptimizer$skipRedundantContainsKey(final Map<Object, Object> map, final Object key) {
        // 已由 HEAD 探针确认未命中或当前映射为空，无需再次查询哈希表。
        if (this.ssoptimizer$handlerState.probePair != null || map.isEmpty()) {
            return false;
        }
        return map.containsKey(key);
    }

    @Redirect(
            method = "getCollisionPair",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
    )
    private @Nullable Object ssoptimizer$trackPutCollisionPair(final Map<Object, Object> map,
                                                               final Object key,
                                                               final Object value) {
        final Object prev = map.put(key, value);
        if (prev == null) {
            final CollisionHandlerState state = this.ssoptimizer$handlerState;
            final CollisionPairAccess pair = (CollisionPairAccess) key;
            final CollisionEntity one = pair.ssoptimizer$getOne();
            final CollisionEntity two = pair.ssoptimizer$getTwo();
            if (one != null) {
                state.activeCounts.addTo(one, 1);
            }
            if (two != null) {
                state.activeCounts.addTo(two, 1);
            }
            if (state.probePair == null) {
                state.probePair = pair.ssoptimizer$createProbe();
            }
        }
        return prev;
    }

    @Overwrite
    public static void nudgeApart(final CollisionEntity one, final CollisionEntity two, final float dt) {
        final Vector2f locA = CollisionHandlerImpl.getLocation(one);
        final Vector2f locB = CollisionHandlerImpl.getLocation(two);
        final Vector2f velA = CollisionHandlerImpl.getVelocity(one);
        final Vector2f velB = CollisionHandlerImpl.getVelocity(two);

        final float dx = locB.x - locA.x;
        final float dy = locB.y - locA.y;
        final float distSq0 = dx * dx + dy * dy;
        final float d0 = (float) Math.sqrt(distSq0);

        final float dx1 = (locA.x + velA.x * dt) - (locB.x + velB.x * dt);
        final float dy1 = (locA.y + velA.y * dt) - (locB.y + velB.y * dt);
        final float d1 = (float) Math.sqrt(dx1 * dx1 + dy1 * dy1);
        final float approachSpeed = Math.max(0.0f, (d1 - d0) / dt);
        if (approachSpeed > SSOPTIMIZER_MAX_NUDGE_SPEED) {
            return;
        }

        final float nx;
        final float ny;
        if (distSq0 > Float.MIN_VALUE) {
            nx = dx / d0;
            ny = dy / d0;
        } else {
            nx = dx;
            ny = dy;
        }

        final float m1 = CollisionHandlerImpl.getMass(one);
        final float m2 = CollisionHandlerImpl.getMass(two);
        final float massSum = m1 + m2;
        final float f1 = m2 / massSum;
        final float f2 = m1 / massSum;
        final float speed = SSOPTIMIZER_NUDGE_SPEED * dt;

        velA.x -= nx * f1 * speed;
        velA.y -= ny * f1 * speed;
        velB.x += nx * f2 * speed;
        velB.y += ny * f2 * speed;
    }

    @Overwrite
    private static float getApproachSpeed(final CollisionEntity one, final CollisionEntity two, final float dt) {
        final Vector2f velA = CollisionHandlerImpl.getVelocity(one);
        final Vector2f velB = CollisionHandlerImpl.getVelocity(two);
        final Vector2f locA = CollisionHandlerImpl.getLocation(one);
        final Vector2f locB = CollisionHandlerImpl.getLocation(two);

        final float dx0 = locA.x - locB.x;
        final float dy0 = locA.y - locB.y;
        final float d0 = (float) Math.sqrt(dx0 * dx0 + dy0 * dy0);

        final float dx1 = (locA.x + velA.x * dt) - (locB.x + velB.x * dt);
        final float dy1 = (locA.y + velA.y * dt) - (locB.y + velB.y * dt);
        final float d1 = (float) Math.sqrt(dx1 * dx1 + dy1 * dy1);
        return Math.max(0.0f, (d1 - d0) / dt);
    }

}
