package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.renderers.damage.ExplosionParticleSystem;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParallelCoordinator;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleSystemAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ExplosionParticleSystem.class)
public abstract class ExplosionParticleSystemMixin implements ParticleSystemAccess {

    @Shadow(remap = false)
    private DynamicParticleGroup[] groups;

    @Shadow(remap = false)
    private CombatViewport viewport;

    @Overwrite(remap = false)
    public void render(float dx, float dy) {
        ParticleParallelCoordinator.renderParticleGroups(this.groups, dx, dy);
    }

    @Override
    public void ssoptimizer$ensureViewportInitialized() {
        if (this.viewport == null) {
            this.viewport = CombatEngine.getInstance().getViewport();
        }
    }

    @Override
    public DynamicParticleGroup[] ssoptimizer$particleGroups() {
        return this.groups;
    }

}
