package github.kasuminova.ssoptimizer.mixin.render.accessor;

import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.CONTRAIL_SEGMENT_DOTTED)
public interface ContrailSegmentAccessor {

    @Accessor(value = "position", remap = false)
    @Nullable
    Vector2f ssoptimizer$getPosition();

    // 映射字段名为 dir，实际存储垂直于轨迹方向的展宽单位向量（原版 render 用于左右顶点偏移）。
    @Accessor(value = "dir", remap = false)
    @Nullable
    Vector2f ssoptimizer$getPerp();

    @Accessor(value = "vel", remap = false)
    Vector2f ssoptimizer$getVel();

    @Accessor(value = "width", remap = false)
    float ssoptimizer$getWidth();

    @Accessor(value = "width", remap = false)
    void ssoptimizer$setWidth(float width);

    @Accessor(value = "baseWidth", remap = false)
    float ssoptimizer$getBaseWidth();

    @Accessor(value = "maxAge", remap = false)
    float ssoptimizer$getMaxAge();

    @Accessor(value = "progress", remap = false)
    float ssoptimizer$getProgress();

    @Accessor(value = "progress", remap = false)
    void ssoptimizer$setProgress(float progress);

    @Accessor(value = "alphaMult", remap = false)
    float ssoptimizer$getAlphaMult();

    @Accessor(value = "alphaMult", remap = false)
    void ssoptimizer$setAlphaMult(float alphaMult);

    @Accessor(value = "length", remap = false)
    float ssoptimizer$getLength();

    @Accessor(value = "length", remap = false)
    void ssoptimizer$setLength(float length);

    // 映射字段名为 texU，实际存储段存活时间（仅用于 advance 与过期移除）。
    @Accessor(value = "texU", remap = false)
    float ssoptimizer$getAge();

    @Accessor(value = "texU", remap = false)
    void ssoptimizer$setAge(float age);

    @Accessor(value = "textureOffset", remap = false)
    float ssoptimizer$getTextureOffset();

}
