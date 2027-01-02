package github.kasuminova.ssoptimizer.common.render.particle;

public interface ParticlePackable {

    ParticleParameters.Kind ssoptimizer$particleKind();

    default boolean ssoptimizer$isAdditiveBlend() {
        return false;
    }

    default boolean ssoptimizer$isSmoothAlphaBlend() {
        return false;
    }

    void ssoptimizer$packInto(ParticleChunkBuffer sink);

    /**
     * 在粒子入队或模拟推进阶段同步跨帧持久状态，避免并行渲染打包阶段写入活粒子字段。
     */
    default void ssoptimizer$syncPostAdvanceState() {
    }

}
