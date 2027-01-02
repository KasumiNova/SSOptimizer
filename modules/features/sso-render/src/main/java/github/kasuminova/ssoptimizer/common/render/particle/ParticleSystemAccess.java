package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.DynamicParticleGroup;

public interface ParticleSystemAccess {

    void ssoptimizer$ensureViewportInitialized();

    DynamicParticleGroup[] ssoptimizer$particleGroups();

}
