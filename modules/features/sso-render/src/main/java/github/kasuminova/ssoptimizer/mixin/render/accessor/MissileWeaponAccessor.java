package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.ComponentHealthTracker;
import com.fs.starfarer.combat.entities.ship.WeaponDamageEffect;
import com.fs.starfarer.combat.entities.ship.WeaponSpriteRenderer;
import com.fs.starfarer.combat.entities.ship.trackers.AimTracker;
import com.fs.starfarer.combat.entities.ship.trackers.AmmoTracker;
import com.fs.starfarer.combat.entities.ship.trackers.Animation;
import com.fs.starfarer.combat.entities.ship.trackers.BurstFireTracker;
import com.fs.starfarer.combat.entities.ship.trackers.MultiBarrelRecoilTracker;
import com.fs.starfarer.loading.specs.ProjectileWeaponSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;
import java.util.List;

@Mixin(targets = GameClassNames.MISSILE_WEAPON_DOTTED, remap = false)
public interface MissileWeaponAccessor {

    @Accessor("spec")
    ProjectileWeaponSpec ssoptimizer$getSpec();

    @Accessor("slot")
    WeaponSlot ssoptimizer$getSlot();

    @Accessor("ship")
    Ship ssoptimizer$getShip();

    @Accessor("aimTracker")
    AimTracker ssoptimizer$getAimTracker();

    @Accessor("burstFireTracker")
    BurstFireTracker ssoptimizer$getBurstFireTracker();

    @Accessor("ammoTracker")
    AmmoTracker ssoptimizer$getAmmoTracker();

    @Accessor("recoilAnimator")
    WeaponSpriteRenderer.RecoilAnimator ssoptimizer$getRecoilAnimator();

    @Accessor("hasRecoilAnimation")
    boolean ssoptimizer$hasRecoilAnimation();

    @Accessor("multiBarrelRecoilTracker")
    MultiBarrelRecoilTracker ssoptimizer$getMultiBarrelRecoilTracker();

    @Accessor("underSprite")
    Sprite ssoptimizer$getUnderSprite();

    @Accessor("barrelSprite")
    Sprite ssoptimizer$getBarrelSprite();

    @Accessor("glowSpriteAPI")
    Sprite ssoptimizer$getGlowSpriteAPI();

    @Accessor("glowSprite")
    Sprite ssoptimizer$getGlowSprite();

    @Accessor("renderBarrelBelow")
    boolean ssoptimizer$isRenderBarrelBelow();

    @Accessor("perBarrelFlash")
    boolean ssoptimizer$isPerBarrelFlash();

    @Accessor("missileRenderSprites")
    List<?> ssoptimizer$getMissileRenderSprites();

    @Accessor("currBarrelIndex")
    int ssoptimizer$getCurrBarrelIndex();

    @Accessor("isHidden")
    boolean ssoptimizer$isHidden();

    @Accessor("isAnimated")
    boolean ssoptimizer$isAnimated();

    @Accessor("animation")
    Animation ssoptimizer$getAnimation();

    @Accessor("animationFrames")
    Sprite[] ssoptimizer$getAnimationFrames();

    @Accessor("isAdditiveBlend")
    boolean ssoptimizer$isAdditiveBlend();

    @Accessor("isLoopAnimation")
    boolean ssoptimizer$isLoopAnimation();

    @Accessor("glowAmount")
    float ssoptimizer$getGlowAmount();

    @Accessor("glowColor")
    Color ssoptimizer$getGlowColor();

    @Accessor("selectionFlashFader")
    Fader ssoptimizer$getSelectionFlashFader();

    @Accessor("weaponDamageEffect")
    WeaponDamageEffect ssoptimizer$getWeaponDamageEffect();

    @Accessor("componentHealthTracker")
    ComponentHealthTracker ssoptimizer$getComponentHealthTracker();

    @Accessor("weaponGlowWidthMult")
    float ssoptimizer$getWeaponGlowWidthMult();

    @Accessor("outOfAmmoDelay")
    float ssoptimizer$getOutOfAmmoDelay();

}
