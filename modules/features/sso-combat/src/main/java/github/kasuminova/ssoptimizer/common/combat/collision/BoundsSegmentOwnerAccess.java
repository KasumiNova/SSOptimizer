package github.kasuminova.ssoptimizer.common.combat.collision;

import org.jspecify.annotations.Nullable;

/**
 * 挂接在 {@code Bounds$BoundsSegment} 上的内部接口，用于绑定所属 {@link BoundsFastAccess} 并在修改坐标时触发失效。
 */
public interface BoundsSegmentOwnerAccess { void ssoptimizer$setOwner(@Nullable BoundsFastAccess owner); }
