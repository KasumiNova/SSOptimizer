package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.anim.Animation;
import com.fs.graphics.anim.AnimationManager;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParallelCoordinator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;

@Mixin(AnimationManager.class)
public abstract class AnimationManagerMixin {

    @Shadow(remap = false)
    private List<Animation> animations;

    @Shadow(remap = false)
    private List<Animation> added;

    @Shadow(remap = false)
    private List<Animation> removing;

    @Shadow(remap = false)
    private List<Animation> starting;

    @Shadow(remap = false)
    private boolean paused;

    @Overwrite(remap = false)
    public void advanceAll(float amount) {
        if (this.paused) {
            return;
        }
        ParticleParallelCoordinator.advanceAnimationManager(
                this.animations, this.added, this.removing, this.starting, amount);
    }

}
