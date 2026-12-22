package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.CollisionEntity;
import com.fs.starfarer.combat.CollisionHandlerImpl;
import github.kasuminova.ssoptimizer.common.combat.collision.CollisionPairAccess;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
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
    private final Reference2IntOpenHashMap<CollisionEntity> ssoptimizer$activeCounts = new Reference2IntOpenHashMap<>();

    @Unique
    private CollisionPairAccess ssoptimizer$probePair;

    @Overwrite
    public void advance(final float dt) {
        this.unusedEntities.clear();
        if (this.collisionPairs.isEmpty()) {
            return;
        }
        final Iterator<Object> it = this.collisionPairs.keySet().iterator();
        while (it.hasNext()) {
            final CollisionPairAccess pair = (CollisionPairAccess) it.next();
            if (!pair.ssoptimizer$isHandledThisFrame()
                    || pair.ssoptimizer$getCollisionDuration() >= SSOPTIMIZER_MAX_COLLISION_DURATION) {
                it.remove();
                ssoptimizer$decrementActiveCount(pair.ssoptimizer$getOne());
                ssoptimizer$decrementActiveCount(pair.ssoptimizer$getTwo());
            } else {
                pair.ssoptimizer$setHandledThisFrame(false);
            }
        }
    }

    @Overwrite
    public boolean isCollidable(final CollisionEntity entity) {
        return this.ssoptimizer$activeCounts.getInt(entity) > 0;
    }

    @Inject(method = "nudgeEntity", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$skipInactiveNudgeEntity(final CollisionEntity entity,
                                                     final float dt,
                                                     final CallbackInfo ci) {
        if (this.ssoptimizer$activeCounts.getInt(entity) <= 0) {
            ci.cancel();
        }
    }

    @Inject(method = "getCollisionPair", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$probeExistingPair(final CollisionEntity one,
                                               final CollisionEntity two,
                                               final float dt,
                                               final CallbackInfoReturnable<Object> cir) {
        final CollisionPairAccess probe = this.ssoptimizer$probePair;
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
        if (this.ssoptimizer$probePair != null || map.isEmpty()) {
            return false;
        }
        return map.containsKey(key);
    }

    @Redirect(
            method = "getCollisionPair",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
    )
    private Object ssoptimizer$trackPutCollisionPair(final Map<Object, Object> map,
                                                     final Object key,
                                                     final Object value) {
        final Object prev = map.put(key, value);
        if (prev == null) {
            final CollisionPairAccess pair = (CollisionPairAccess) key;
            this.ssoptimizer$activeCounts.addTo(pair.ssoptimizer$getOne(), 1);
            this.ssoptimizer$activeCounts.addTo(pair.ssoptimizer$getTwo(), 1);
            if (this.ssoptimizer$probePair == null) {
                this.ssoptimizer$probePair = pair.ssoptimizer$createProbe();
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

    @Unique
    private void ssoptimizer$decrementActiveCount(final CollisionEntity entity) {
        final int prev = this.ssoptimizer$activeCounts.getInt(entity);
        if (prev <= 1) {
            this.ssoptimizer$activeCounts.removeInt(entity);
        } else {
            this.ssoptimizer$activeCounts.put(entity, prev - 1);
        }
    }
}
