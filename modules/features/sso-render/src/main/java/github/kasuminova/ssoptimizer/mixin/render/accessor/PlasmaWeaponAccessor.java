package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.PlasmaShot;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.WeaponDamageEffect;
import com.fs.starfarer.combat.entities.ship.WeaponSpriteRenderer;
import com.fs.starfarer.combat.entities.ship.trackers.AimTracker;
import com.fs.starfarer.combat.entities.ship.trackers.ChargeFireTracker;
import com.fs.starfarer.loading.specs.PulseWeaponSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;

@Mixin(targets = GameClassNames.PLASMA_WEAPON_DOTTED, remap = false)
public interface PlasmaWeaponAccessor {

    @Accessor("spec")
    PulseWeaponSpec ssoptimizer$getSpec();

    @Accessor("slot")
    WeaponSlot ssoptimizer$getSlot();

    @Accessor("ship")
    Ship ssoptimizer$getShip();

    @Accessor("aimTracker")
    AimTracker ssoptimizer$getAimTracker();

    @Accessor("chargeFireTracker")
    ChargeFireTracker ssoptimizer$getChargeFireTracker();

    @Accessor("recoilAnimator")
    WeaponSpriteRenderer.RecoilAnimator ssoptimizer$getRecoilAnimator();

    @Accessor("underSprite")
    Sprite ssoptimizer$getUnderSprite();

    @Accessor("barrelSprite")
    Sprite ssoptimizer$getBarrelSprite();

    @Accessor("chargeSprite")
    Sprite ssoptimizer$getChargeSprite();

    @Accessor("glowSprite")
    Sprite ssoptimizer$getGlowSprite();

    @Accessor("hidden")
    boolean ssoptimizer$isHidden();

    @Accessor("isPlasma")
    boolean ssoptimizer$isPlasma();

    @Accessor("plasmaShotCount")
    int ssoptimizer$getPlasmaShotCount();

    @Accessor("plasmaShots")
    PlasmaShot[] ssoptimizer$getPlasmaShots();

    @Accessor("selectionFlashFader")
    Fader ssoptimizer$getSelectionFlashFader();

    @Accessor("damageEffect")
    WeaponDamageEffect ssoptimizer$getDamageEffect();

    @Accessor("glowAmount")
    float ssoptimizer$getGlowAmount();

    @Accessor("glowColor")
    Color ssoptimizer$getGlowColor();

}
