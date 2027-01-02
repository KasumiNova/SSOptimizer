package github.kasuminova.ssoptimizer.mixin.render.accessor;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.fs.starfarer.combat.entities.PlasmaShot$PlasmaParticle")
public interface PlasmaParticleAccessor {

    @Accessor(value = "angle", remap = false)
    float ssoptimizer$getAngle();

    @Accessor(value = "size", remap = false)
    float ssoptimizer$getSize();

}
