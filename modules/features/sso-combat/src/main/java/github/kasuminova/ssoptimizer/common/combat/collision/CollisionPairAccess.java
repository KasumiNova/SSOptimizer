package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.combat.CollisionEntity;
import org.jspecify.annotations.Nullable;

/**
 * 挂接在包私有类 {@code CollisionHandlerImpl$CollisionPair} 上的内部接口，
 * 避免使用反射直接读写活跃碰撞对状态及创建复用探针实例。
 */
public interface CollisionPairAccess {

    @Nullable
    CollisionEntity ssoptimizer$getOne();

    @Nullable
    CollisionEntity ssoptimizer$getTwo();

    void ssoptimizer$setEntities(@Nullable CollisionEntity one, @Nullable CollisionEntity two);

    boolean ssoptimizer$isHandledThisFrame();

    void ssoptimizer$setHandledThisFrame(boolean handled);

    float ssoptimizer$getCollisionDuration();

    void ssoptimizer$markExisting(float dt);

    /**
     * 通过 {@code Object.clone()} 克隆一个清空实体的同类探针实例，供查表复用。
     */
    CollisionPairAccess ssoptimizer$createProbe();

}
