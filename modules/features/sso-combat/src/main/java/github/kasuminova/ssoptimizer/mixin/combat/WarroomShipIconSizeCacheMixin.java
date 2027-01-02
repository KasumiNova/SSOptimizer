package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.combat.ai.FighterWing;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.warroom.ShipIcon;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.ShipSpriteSpec;
import com.fs.starfarer.ui.FighterWingIconRenderer;
import github.kasuminova.ssoptimizer.common.combat.WarroomShipIconSizeState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ShipIcon.class, remap = false)
public abstract class WarroomShipIconSizeCacheMixin {

    @Shadow
    private FighterWing fighterWing;

    @Shadow
    private FighterWingIconRenderer shipIconRenderer;

    @Unique
    private @Nullable WarroomShipIconSizeState ssoptimizer$sizeState;

    @Inject(
            method = "computeIconSize(Lcom/fs/starfarer/combat/entities/Ship;F)F",
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$cachedComputeIconSize(final @Nullable Ship targetShip,
                                                   final float screenScale,
                                                   final CallbackInfoReturnable<Float> cir) {
        if (this.fighterWing != null) {
            cir.setReturnValue(270.0f * screenScale);
            return;
        }
        if (targetShip == null) {
            return;
        }
        final HullVariantSpec variant = targetShip.getVariant();
        final HullVariantSpec spec = targetShip.getSpec();
        if (variant == null || spec == null) {
            return;
        }
        final boolean isStation = targetShip.isStation();
        final boolean isStationModule = targetShip.isStationModule();
        if (!isStationModule && this.shipIconRenderer == null) {
            return;
        }
        final boolean alive = targetShip.isAlive();
        final int moduleSlotCount = isStation ? variant.getModuleSlots().size() : 0;
        final float collisionRadius = targetShip.getCollisionRadius();
        final int collisionRadiusBits = Float.floatToRawIntBits(collisionRadius);
        final float hullSizeScale = isStationModule ? 1.0f : this.shipIconRenderer.getHullSizeScale();
        final int hullSizeScaleBits = Float.floatToRawIntBits(hullSizeScale);

        WarroomShipIconSizeState state = this.ssoptimizer$sizeState;
        final float baseUnitSize;
        if (state != null
                && state.sizeCached
                && state.cachedShip == targetShip
                && state.cachedVariant == variant
                && state.cachedSpec == spec
                && state.cachedIsStation == isStation
                && state.cachedIsStationModule == isStationModule
                && state.cachedAlive == alive
                && state.cachedModuleSlotCount == moduleSlotCount
                && state.cachedCollisionRadiusBits == collisionRadiusBits
                && state.cachedHullSizeScaleBits == hullSizeScaleBits) {
            baseUnitSize = state.cachedBaseUnitSize;
        } else {
            if (isStation) {
                final ShipSpriteSpec sizeWithModules = variant.getSizeWithModules();
                baseUnitSize = Math.max(
                        Math.max(sizeWithModules.getWidth(), sizeWithModules.getHeight()) * 0.33f,
                        330.0f);
            } else {
                final ShipSpriteSpec spriteSpec = spec.getHullSpec().getSpriteSpec();
                final float w = spriteSpec.getWidth() * 0.67f;
                final float h = spriteSpec.getHeight() * 0.67f;
                float computed = Math.min(collisionRadius * 1.5f, (float) Math.sqrt(w * w + h * h));
                if (isStationModule) {
                    computed *= 0.5f;
                } else {
                    computed /= hullSizeScale;
                }
                baseUnitSize = computed;
            }
            if (state == null) {
                state = new WarroomShipIconSizeState();
                this.ssoptimizer$sizeState = state;
            }
            state.sizeCached = true;
            state.cachedShip = targetShip;
            state.cachedVariant = variant;
            state.cachedSpec = spec;
            state.cachedIsStation = isStation;
            state.cachedIsStationModule = isStationModule;
            state.cachedAlive = alive;
            state.cachedModuleSlotCount = moduleSlotCount;
            state.cachedCollisionRadiusBits = collisionRadiusBits;
            state.cachedHullSizeScaleBits = hullSizeScaleBits;
            state.cachedBaseUnitSize = baseUnitSize;
        }
        cir.setReturnValue(baseUnitSize * screenScale + 75.0f * screenScale);
    }

}
