package github.kasuminova.ssoptimizer.common.render.particle;

public interface ParticlePackable {
    ParticleParameters.Kind ssoptimizer$particleKind();

    default boolean ssoptimizer$isAdditiveBlend() {
        return false;
    }

    void ssoptimizer$packInto(ParticleChunkBuffer sink);
}
