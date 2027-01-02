package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.particle.SmoothParticle;
import github.kasuminova.ssoptimizer.common.render.particle.ParticlePackable;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

import java.awt.Color;

@Mixin(targets = GameClassNames.SMOKE_PARTICLE_DOTTED)
public abstract class SmokeParticleMixin extends SmoothParticle implements ParticlePackable {

    protected SmokeParticleMixin(Color color, float size) {
        super(color, size);
    }

    @Override
    public boolean ssoptimizer$isSmoothAlphaBlend() {
        return true;
    }

    @Overwrite(remap = false)
    public void preBatch() {
        super.preBatch();
    }

}
