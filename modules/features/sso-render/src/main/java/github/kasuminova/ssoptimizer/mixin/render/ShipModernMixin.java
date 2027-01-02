package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.ai.BasicShipAI;
import com.fs.starfarer.combat.ai.FighterAI;
import com.fs.starfarer.combat.ai.FighterWingLeaderAI;
import com.fs.starfarer.combat.ai.movement.maneuvers.TransferCommandAI;
import com.fs.starfarer.combat.ai.system.drones.DroneAI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.FluxTracker;
import com.fs.starfarer.combat.entities.ship.ShipSlotEntity;
import com.fs.starfarer.combat.systems.EmpSystem;
import com.fs.starfarer.combat.systems.ShipSystemBase;
import com.fs.starfarer.loading.specs.ShipSpriteSpec;
import com.fs.starfarer.renderers.JitterRenderer;
import com.fs.starfarer.renderers.damage.DecalRenderer;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.decal.DecalRendererState;
import github.kasuminova.ssoptimizer.common.render.entity.EmpArcModernEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernParallelEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.common.render.entity.ShipModernEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.ShipModernRenderState;
import github.kasuminova.ssoptimizer.common.render.entity.WeaponModernEncoder;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipAccessor;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.EnumSet;
import java.util.List;

/**
 * 为原版 {@link Ship} 接入无副作用现代并行渲染接口，不修改原版 {@code render} 方法。
 */
@Mixin(targets = GameClassNames.SHIP_DOTTED, remap = false)
public abstract class ShipModernMixin implements ModernParallelEntity {

    @Shadow
    private boolean visible;

    @Unique
    private transient @Nullable ShipModernRenderState ssoptimizer$renderState;

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_HEAVY;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        if (((Object) this).getClass() != Ship.class) {
            return false;
        }
        final ShipAccessor acc = (ShipAccessor) this;
        if (acc.ssoptimizer$isDoNotRender()) {
            return false;
        }
        if (acc.ssoptimizer$getCopyLocation() != null) {
            return false;
        }
        if (layer == CombatEngineLayers.FF_INDICATORS_LAYER) {
            return true;
        }
        if (acc.ssoptimizer$isAnimatedLaunch() && acc.ssoptimizer$getSinceLaunch() < 1.0f) {
            return false;
        }
        if (acc.ssoptimizer$isRenderBounds()) {
            return false;
        }
        if (ssoptimizer$hasActiveSystemLayer(acc.ssoptimizer$getPhaseCloak(), layer)
                || ssoptimizer$hasActiveSystemLayer(acc.ssoptimizer$getTravelDrive(), layer)) {
            return false;
        }
        final ShipSystemBase mainSys = acc.ssoptimizer$getSystem();
        final boolean activeEmpSystem = ssoptimizer$hasActiveSystemLayer(mainSys, layer)
                && mainSys.getClass() == EmpSystem.class;
        if (ssoptimizer$hasActiveSystemLayer(mainSys, layer) && !activeEmpSystem) {
            return false;
        }
        final EnumSet<CombatEngineLayers> shipLayers = acc.ssoptimizer$getLayers();
        final boolean hasStationWeapons = shipLayers != null
                && shipLayers.contains(CombatEngineLayers.STATION_WEAPONS_LAYER);
        final boolean renderBody = (layer != CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;
        final boolean renderWeapons = (layer == CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;

        if (layer == acc.ssoptimizer$getPrimaryLayer() && renderWeapons) {
            final AI ai = ((Ship) (Object) this).getAI();
            if (ai != null && !ssoptimizer$isNoOpStandardAi(ai)) {
                return false;
            }
        }
        if (activeEmpSystem) {
            return true;
        }

        if (renderBody) {
            final FluxTracker ft = acc.ssoptimizer$getFluxTracker();
            if (ft != null && ft.getEMPDisplayMult() > 0.0f) {
                if (!acc.ssoptimizer$isDoNotRenderVentingAnimation() && ft.isVenting()) {
                    return false;
                }
                if (!ft.isVenting() && !acc.ssoptimizer$isDoNotRenderSprite()
                        && acc.ssoptimizer$getEmpDecal() != null && acc.ssoptimizer$getVisualBounds() != null) {
                    return false;
                }
            }
        }
        if (renderWeapons && !acc.ssoptimizer$isDoNotRenderWeapons()) {
            final List<ShipSlotEntity> modules = acc.ssoptimizer$getModules();
            if (modules != null) {
                for (int i = 0, n = modules.size(); i < n; i++) {
                    if (!WeaponModernEncoder.canEncodeParallel(modules.get(i))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public String ssoptimizer$parallelFallbackReason(final CombatEngineLayers layer, final CombatViewport viewport) {
        if (((Object) this).getClass() != Ship.class) {
            return "ship:subclass:" + ((Object) this).getClass().getSimpleName();
        }
        final ShipAccessor acc = (ShipAccessor) this;
        if (acc.ssoptimizer$isDoNotRender()) {
            return "ship:doNotRender";
        }
        if (acc.ssoptimizer$getCopyLocation() != null) {
            return "ship:copyLocation";
        }
        if (acc.ssoptimizer$isAnimatedLaunch() && acc.ssoptimizer$getSinceLaunch() < 1.0f) {
            return "ship:animatedLaunch";
        }
        if (acc.ssoptimizer$isRenderBounds()) {
            return "ship:renderBounds";
        }
        final ShipSystemBase mainSys = acc.ssoptimizer$getSystem();
        if (ssoptimizer$hasActiveSystemLayer(mainSys, layer) && mainSys.getClass() != EmpSystem.class) {
            return "ship:system:" + mainSys.getClass().getSimpleName();
        }
        if (ssoptimizer$hasActiveSystemLayer(acc.ssoptimizer$getPhaseCloak(), layer)) {
            return "ship:phaseCloak:" + acc.ssoptimizer$getPhaseCloak().getClass().getSimpleName();
        }
        if (ssoptimizer$hasActiveSystemLayer(acc.ssoptimizer$getTravelDrive(), layer)) {
            return "ship:travelDrive";
        }
        final EnumSet<CombatEngineLayers> shipLayers = acc.ssoptimizer$getLayers();
        final boolean hasStationWeapons = shipLayers != null
                && shipLayers.contains(CombatEngineLayers.STATION_WEAPONS_LAYER);
        final boolean renderBody = (layer != CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;
        final boolean renderWeapons = (layer == CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;
        if (renderBody) {
            final FluxTracker ft = acc.ssoptimizer$getFluxTracker();
            if (ft != null && ft.getEMPDisplayMult() > 0.0f) {
                if (!acc.ssoptimizer$isDoNotRenderVentingAnimation() && ft.isVenting()) {
                    return "ship:venting";
                }
                if (!ft.isVenting() && !acc.ssoptimizer$isDoNotRenderSprite()
                        && acc.ssoptimizer$getEmpDecal() != null && acc.ssoptimizer$getVisualBounds() != null) {
                    return "ship:visualBoundsEmp";
                }
            }
        }
        if (layer == acc.ssoptimizer$getPrimaryLayer() && renderWeapons) {
            final AI ai = ((Ship) (Object) this).getAI();
            if (ai != null && !ssoptimizer$isNoOpStandardAi(ai)) {
                return "ship:ai:" + ai.getClass().getSimpleName();
            }
        }
        if (renderWeapons && !acc.ssoptimizer$isDoNotRenderWeapons()) {
            final List<ShipSlotEntity> modules = acc.ssoptimizer$getModules();
            if (modules != null) {
                for (int i = 0, n = modules.size(); i < n; i++) {
                    final ShipSlotEntity slot = modules.get(i);
                    if (!WeaponModernEncoder.canEncodeParallel(slot)) {
                        return "ship:" + WeaponModernEncoder.parallelFallbackReason(slot);
                    }
                }
            }
        }
        return "ship:unknown";
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        final Ship self = (Ship) (Object) this;
        final ShipAccessor acc = (ShipAccessor) this;
        if (acc.ssoptimizer$isDoNotRender()) {
            return false;
        }
        this.visible = false;

        final Ship launchingShip = acc.ssoptimizer$getLaunchingShip();
        final boolean nearLaunchingShip = acc.ssoptimizer$isAnimatedLaunch()
                && launchingShip != null
                && viewport.isNearViewport(launchingShip.getLocation(), launchingShip.getCollisionRadius() * 1.25f);
        float extraRange = 0.0f;
        final ShipSystemBase sys = acc.ssoptimizer$getSystem();
        if (sys != null) {
            extraRange = sys.getExtraRenderRange();
        }
        final ShipSystemBase cloak = acc.ssoptimizer$getPhaseCloak();
        if (cloak != null) {
            extraRange = Math.max(cloak.getExtraRenderRange(), extraRange);
        }
        final ShipSystemBase drive = acc.ssoptimizer$getTravelDrive();
        if (drive != null) {
            extraRange = Math.max(drive.getExtraRenderRange(), extraRange);
        }
        if (!nearLaunchingShip
                && !viewport.isNearViewport(self.getLocation(), self.getCollisionRadius() * 1.25f + 50.0f + extraRange)) {
            return false;
        }
        this.visible = true;
        ShipModernRenderState renderState = this.ssoptimizer$renderState;
        if (renderState == null || renderState.owner != this) {
            renderState = new ShipModernRenderState(this);
            this.ssoptimizer$renderState = renderState;
        }
        renderState.preparedLayer = layer;

        if (layer != CombatEngineLayers.FF_INDICATORS_LAYER) {
            final EnumSet<CombatEngineLayers> shipLayers = acc.ssoptimizer$getLayers();
            final boolean hasStationWeapons = shipLayers != null
                    && shipLayers.contains(CombatEngineLayers.STATION_WEAPONS_LAYER);
            final boolean renderBody = (layer != CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;
            final boolean renderWeapons = (layer == CombatEngineLayers.STATION_WEAPONS_LAYER) || !hasStationWeapons;

            final ShipSpriteSpec spriteSpec = acc.ssoptimizer$getSpec().getHullSpec().getSpriteSpec();
            final float hullW = spriteSpec.getWidth();
            final float hullH = spriteSpec.getHeight();
            final float hullAngle = self.getFacing() - 90.0f;

            float combinedAlpha = acc.ssoptimizer$getAlphaMult();
            if (acc.ssoptimizer$isAnimatedLaunch()) {
                final float sinceLaunch = acc.ssoptimizer$getSinceLaunch();
                if (sinceLaunch >= 1.0f && sinceLaunch < 4.0f) {
                    if (renderBody) {
                        final Sprite shadow = acc.ssoptimizer$getShadow();
                        if (shadow != null) {
                            ModernSpriteGeometry.prepareAtlasRemap(shadow);
                            if (launchingShip != null) {
                                final float shadowAlpha = sinceLaunch < 3.0f ? 1.0f : (1.0f - (sinceLaunch - 3.0f));
                                shadow.setAngle(hullAngle);
                                shadow.setSize(hullW, hullH);
                                shadow.setAlphaMult(shadowAlpha);
                            }
                        }
                        if (launchingShip != null) {
                            ModernSpriteGeometry.prepareAtlasRemap(((ShipAccessor) launchingShip).ssoptimizer$getSprite());
                        }
                    }
                    combinedAlpha = 1.0f;
                }
            }
            if (acc.ssoptimizer$isHulk()) {
                final Fader hulkFader = acc.ssoptimizer$getHulkFader();
                if (hulkFader != null) {
                    combinedAlpha *= hulkFader.getBrightness();
                }
            }
            combinedAlpha *= acc.ssoptimizer$getExtraAlphaMult() * acc.ssoptimizer$getExtraAlphaMult2();

            if (sys != null && sys.getClass() == EmpSystem.class && ssoptimizer$hasActiveSystemLayer(sys, layer)) {
                EmpArcModernEncoder.prepareEmpSystemMainThread((EmpSystem) sys);
                return true;
            }
            if (renderBody && !acc.ssoptimizer$isDoNotRenderSprite()) {
                final Sprite hullSprite = acc.ssoptimizer$getSprite();
                ModernSpriteGeometry.prepareAtlasRemap(hullSprite);
                if (hullSprite != null) {
                    hullSprite.setAlphaMult(combinedAlpha);
                    hullSprite.setSize(hullW, hullH);
                    hullSprite.setAngle(hullAngle);
                }
                final Sprite dHullOverlay = acc.ssoptimizer$getDHullOverlay();
                ModernSpriteGeometry.prepareAtlasRemap(dHullOverlay);
                if (dHullOverlay != null) {
                    dHullOverlay.setAlphaMult(combinedAlpha);
                    dHullOverlay.setAngle(hullAngle + acc.ssoptimizer$getDHullOverlayAngleOffset());
                }
                final Sprite extraOverlay = acc.ssoptimizer$getExtraOverlay();
                ModernSpriteGeometry.prepareAtlasRemap(extraOverlay);
                if (extraOverlay != null) {
                    extraOverlay.setAlphaMult(combinedAlpha);
                    extraOverlay.setAngle(hullAngle + acc.ssoptimizer$getExtraOverlayAngleOffset());
                }
                final DecalRenderer decalRenderer = acc.ssoptimizer$getDecalRenderer();
                if (decalRenderer != null) {
                    ((DecalRendererState) decalRenderer).ssoptimizer$prepareForRender();
                }
            }
            if (renderBody && acc.ssoptimizer$getVisualBounds() == null) {
                final List<?> afterimages = acc.ssoptimizer$getAfterimages();
                final JitterRenderer jitterUnder = acc.ssoptimizer$getJitterUnder();
                if (afterimages != null && !afterimages.isEmpty() && jitterUnder != null
                        && CombatEngine.hasInstance() && !CombatEngine.getInstance().isPaused()) {
                    jitterUnder.updateSeed();
                }
            }
            if (renderWeapons && !acc.ssoptimizer$isDoNotRenderWeapons()) {
                final List<ShipSlotEntity> modules = acc.ssoptimizer$getModules();
                if (modules != null) {
                    for (int i = 0, n = modules.size(); i < n; i++) {
                        WeaponModernEncoder.prepareMainThread(modules.get(i), combinedAlpha);
                    }
                }
            }
        }
        return true;
    }

    @Override
    public boolean ssoptimizer$areTexturesReady(final long readyTexGen) {
        final ShipAccessor acc = (ShipAccessor) this;
        final ShipSystemBase sys = acc.ssoptimizer$getSystem();
        final ShipModernRenderState renderState = this.ssoptimizer$renderState;
        final CombatEngineLayers preparedLayer = (renderState != null && renderState.owner == this)
                ? renderState.preparedLayer
                : null;
        if (sys != null && sys.getClass() == EmpSystem.class
                && ssoptimizer$hasActiveSystemLayer(sys, preparedLayer)) {
            return EmpArcModernEncoder.areEmpSystemTexturesReady((EmpSystem) sys, readyTexGen);
        }
        return true;
    }

    @Override
    public String ssoptimizer$textureFallbackReason(final long readyTexGen) {
        final ShipAccessor acc = (ShipAccessor) this;
        final ShipSystemBase sys = acc.ssoptimizer$getSystem();
        final ShipModernRenderState renderState = this.ssoptimizer$renderState;
        final CombatEngineLayers preparedLayer = (renderState != null && renderState.owner == this)
                ? renderState.preparedLayer
                : null;
        if (sys != null && sys.getClass() == EmpSystem.class
                && ssoptimizer$hasActiveSystemLayer(sys, preparedLayer)) {
            final String reason = EmpArcModernEncoder.empSystemTextureFallbackReason((EmpSystem) sys, readyTexGen);
            if (reason != null) {
                return reason;
            }
        }
        return "ship:texUnready";
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        return ShipModernEncoder.encode((Ship) (Object) this, layer, readyTexGen, encoder);
    }

    @Unique
    private static boolean ssoptimizer$hasActiveSystemLayer(final @Nullable ShipSystemBase system,
                                                            final @Nullable CombatEngineLayers layer) {
        if (system == null || layer == null) {
            return false;
        }
        final EnumSet<CombatEngineLayers> active = system.getActiveLayers();
        return active != null && active.contains(layer);
    }

    @Unique
    private static boolean ssoptimizer$isNoOpStandardAi(final AI ai) {
        final Class<?> cls = ai.getClass();
        return cls == BasicShipAI.class
                || cls == FighterAI.class
                || cls == FighterWingLeaderAI.class
                || cls == DroneAI.class
                || cls == TransferCommandAI.class
                || cls == Ship.ShipAIWrapper.class;
    }

}
