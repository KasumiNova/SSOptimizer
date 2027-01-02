package github.kasuminova.ssoptimizer.common.render.particle;

import org.jspecify.annotations.Nullable;

public interface ParticleGroupAccess {

    @Nullable
    ParticleRingBuffer ssoptimizer$getRingForParallel();

    boolean ssoptimizer$isExternalListExposed();

}
