package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.WeaponDamageEffect;
import com.fs.starfarer.combat.entities.ship.WeaponSpriteRenderer;
import com.fs.starfarer.combat.entities.ship.trackers.AimTracker;
import com.fs.starfarer.combat.entities.ship.trackers.Animation;
import com.fs.starfarer.combat.entities.ship.trackers.BeamFireTracker;
import com.fs.starfarer.loading.specs.BeamWeaponSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = GameClassNames.BEAM_WEAPON_DOTTED, remap = false)
public interface BeamWeaponAccessor {

    @Accessor("spec")
    BeamWeaponSpec ssoptimizer$getSpec();

    @Accessor("slot")
    WeaponSlot ssoptimizer$getSlot();

    @Accessor("ship")
    Ship ssoptimizer$getShip();

    @Accessor("underSprite")
    Sprite ssoptimizer$getUnderSprite();

    @Accessor("barrelSprite")
    Sprite ssoptimizer$getBarrelSprite();

    @Accessor("glowSpriteCopy")
    Sprite ssoptimizer$getGlowSpriteCopy();

    @Accessor("glowSprite")
    Sprite ssoptimizer$getGlowSprite();

    @Accessor("beamFireTracker")
    BeamFireTracker ssoptimizer$getBeamFireTracker();

    @Accessor("aimTracker")
    AimTracker ssoptimizer$getAimTracker();

    @Accessor("recoilAnimator")
    WeaponSpriteRenderer.RecoilAnimator ssoptimizer$getRecoilAnimator();

    @Accessor("numBarrels")
    int ssoptimizer$getNumBarrels();

    @Accessor("glowFader")
    Fader ssoptimizer$getGlowFader();

    @Accessor("convergeOnPoint")
    boolean ssoptimizer$isConvergeOnPoint();

    @Accessor("isHidden")
    boolean ssoptimizer$isHidden();

    @Accessor("weaponDamageEffect")
    WeaponDamageEffect ssoptimizer$getWeaponDamageEffect();

    @Accessor("isAnimated")
    boolean ssoptimizer$isAnimated();

    @Accessor("animation")
    Animation ssoptimizer$getAnimation();

    @Accessor("animationFrames")
    Sprite[] ssoptimizer$getAnimationFrames();

    @Accessor("isAdditiveBlend")
    boolean ssoptimizer$isAdditiveBlend();

    @Accessor("glowAmount")
    float ssoptimizer$getGlowAmount();

    @Accessor("glowColor")
    Color ssoptimizer$getGlowColor();

    @Accessor("renderOffsetForDecorativeBeamWeaponsOnly")
    Vector2f ssoptimizer$getRenderOffsetForDecorativeBeamWeaponsOnly();

    @Accessor("weaponGlowWidthMult")
    float ssoptimizer$getWeaponGlowWidthMult();

    @Accessor("weaponGlowHeightMult")
    float ssoptimizer$getWeaponGlowHeightMult();

}
