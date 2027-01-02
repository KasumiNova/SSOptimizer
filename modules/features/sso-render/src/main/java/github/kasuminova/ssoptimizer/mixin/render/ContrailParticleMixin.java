package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.common.render.particle.ParticlePackable;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.awt.Color;

@Mixin(targets = GameClassNames.CONTRAIL_PARTICLE_DOTTED)
public abstract class ContrailParticleMixin extends SmoothParticle implements ParticlePackable {

    @Shadow(remap = false, aliases = "mode")
    private EngineSlot.BlendMode ssoptimizer$mode;

    protected ContrailParticleMixin(Color color, float size) {
        super(color, size);
    }

    @Override
    public boolean ssoptimizer$isSmoothAlphaBlend() {
        return this.ssoptimizer$mode == EngineSlot.BlendMode.SMOKE;
    }

    @Overwrite(remap = false)
    public void preBatch() {
        super.preBatch();
    }

}
