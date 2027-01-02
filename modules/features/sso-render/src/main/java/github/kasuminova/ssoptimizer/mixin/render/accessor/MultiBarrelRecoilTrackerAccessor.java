package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.starfarer.loading.specs.ProjectileWeaponSpec;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(targets = GameClassNames.MULTI_BARREL_RECOIL_TRACKER_DOTTED, remap = false)
public interface MultiBarrelRecoilTrackerAccessor {

    @Accessor("recoilSprite")
    Sprite ssoptimizer$getRecoilSprite();

    @Accessor("barrelPositions")
    float[] ssoptimizer$getBarrelPositions();

    @Accessor("barrelCount")
    int ssoptimizer$getBarrelCount();

    @Accessor("baseCenterY")
    float ssoptimizer$getBaseCenterY();

    @Accessor("weaponSpec")
    ProjectileWeaponSpec ssoptimizer$getWeaponSpec();

    @Invoker("getBarrelRecoil")
    float ssoptimizer$getBarrelRecoil(int barrelIndex);

}
