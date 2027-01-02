package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.ship.ComponentHealthTracker;
import com.fs.starfarer.combat.systems.Weapon;
import com.fs.starfarer.renderers.damage.DamageDecal;
import com.fs.starfarer.renderers.fx.HitGlowEmitter;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.WEAPON_DAMAGE_EFFECT_DOTTED, remap = false)
public interface WeaponDamageEffectAccessor {

    @Accessor("decals")
    DamageDecal[] ssoptimizer$getDecals();

    @Accessor("decalSize")
    float ssoptimizer$getDecalSize();

    @Accessor("healthTracker")
    ComponentHealthTracker ssoptimizer$getHealthTracker();

    @Accessor("weapon")
    Weapon ssoptimizer$getWeapon();

    @Accessor("fader")
    Fader ssoptimizer$getFader();

    @Accessor("hitGlowEmitter")
    HitGlowEmitter ssoptimizer$getHitGlowEmitter();

    @Accessor("glowOffset")
    Vector2f ssoptimizer$getGlowOffset();

    @Accessor("forceShowDamage")
    void ssoptimizer$setForceShowDamage(boolean value);

}
