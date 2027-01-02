package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.FluxTracker;
import com.fs.starfarer.combat.entities.ship.ShipEngineController;
import com.fs.starfarer.combat.entities.ship.ShipSlotEntity;
import com.fs.starfarer.combat.systems.Shield;
import com.fs.starfarer.combat.systems.ShipSystemBase;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.renderers.FfIndicator;
import com.fs.starfarer.renderers.JitterRenderer;
import com.fs.starfarer.renderers.VentingAnimation;
import com.fs.starfarer.renderers.damage.DecalRenderer;
import com.fs.starfarer.renderers.damage.EmpArcRenderer;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.ValueShifter;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.EnumSet;
import java.util.List;

@Mixin(targets = GameClassNames.SHIP_DOTTED, remap = false)
public interface ShipAccessor {

    @Invoker("getSystem")
    ShipSystemBase ssoptimizer$getSystem();

    @Accessor("spec")
    HullVariantSpec ssoptimizer$getSpec();

    @Accessor("sprite")
    Sprite ssoptimizer$getSprite();

    @Accessor("shadow")
    Sprite ssoptimizer$getShadow();

    @Accessor("ffInd")
    FfIndicator ssoptimizer$getFfInd();

    @Accessor("isPiece")
    boolean ssoptimizer$isPiece();

    @Accessor("layers")
    EnumSet<CombatEngineLayers> ssoptimizer$getLayers();

    @Accessor("layer")
    CombatEngineLayers ssoptimizer$getPrimaryLayer();

    @Accessor("alphaMult")
    float ssoptimizer$getAlphaMult();

    @Accessor("extraAlphaMult")
    float ssoptimizer$getExtraAlphaMult();

    @Accessor("extraAlphaMult2")
    float ssoptimizer$getExtraAlphaMult2();

    @Accessor("applyExtraAlphaToEngines")
    boolean ssoptimizer$isApplyExtraAlphaToEngines();

    @Accessor("isHulk")
    boolean ssoptimizer$isHulk();

    @Accessor("hulkFader")
    Fader ssoptimizer$getHulkFader();

    @Accessor("fluxTracker")
    FluxTracker ssoptimizer$getFluxTracker();

    @Accessor("phaseCloak")
    ShipSystemBase ssoptimizer$getPhaseCloak();

    @Accessor("travelDrive")
    ShipSystemBase ssoptimizer$getTravelDrive();

    @Accessor("renderEngines")
    boolean ssoptimizer$isRenderEngines();

    @Accessor("renderEnginesUnder")
    boolean ssoptimizer$isRenderEnginesUnder();

    @Accessor("engineController")
    ShipEngineController ssoptimizer$getEngineController();

    @Accessor("doNotRender")
    boolean ssoptimizer$isDoNotRender();

    @Accessor("doNotRenderSprite")
    boolean ssoptimizer$isDoNotRenderSprite();

    @Accessor("doNotRenderWeapons")
    boolean ssoptimizer$isDoNotRenderWeapons();

    @Accessor("doNotRenderShield")
    boolean ssoptimizer$isDoNotRenderShield();

    @Accessor("doNotRenderVentingAnimation")
    boolean ssoptimizer$isDoNotRenderVentingAnimation();

    @Accessor("renderBounds")
    boolean ssoptimizer$isRenderBounds();

    @Accessor("refitMode")
    boolean ssoptimizer$isRefitMode();

    @Accessor("visualBounds")
    Bounds ssoptimizer$getVisualBounds();

    @Accessor("renderOffset")
    Vector2f ssoptimizer$getRenderOffset();

    @Accessor("modules")
    List<ShipSlotEntity> ssoptimizer$getModules();

    @Accessor("decalRenderer")
    DecalRenderer ssoptimizer$getDecalRenderer();

    @Accessor("empDecal")
    EmpArcRenderer ssoptimizer$getEmpDecal();

    @Accessor("ventingAnimation")
    VentingAnimation ssoptimizer$getVentingAnimation();

    @Accessor("shield")
    Shield ssoptimizer$getShield();

    @Accessor("dHullOverlay")
    Sprite ssoptimizer$getDHullOverlay();

    @Accessor("dHullOverlaySize")
    float ssoptimizer$getDHullOverlaySize();

    @Accessor("dHullOverlayAngleOffset")
    float ssoptimizer$getDHullOverlayAngleOffset();

    @Accessor("extraOverlay")
    Sprite ssoptimizer$getExtraOverlay();

    @Accessor("extraOverlaySize")
    float ssoptimizer$getExtraOverlaySize();

    @Accessor("extraOverlayAngleOffset")
    float ssoptimizer$getExtraOverlayAngleOffset();

    @Accessor("extraOverlayShadowOpacity")
    float ssoptimizer$getExtraOverlayShadowOpacity();

    @Accessor("extraOverlayMatchHullColor")
    boolean ssoptimizer$isExtraOverlayMatchHullColor();

    @Accessor("afterimages")
    List<?> ssoptimizer$getAfterimages();

    @Accessor("jitter")
    JitterRenderer ssoptimizer$getJitter();

    @Accessor("jitterShields")
    boolean ssoptimizer$isJitterShields();

    @Accessor("jitterEffectColorShifter")
    ColorShifter ssoptimizer$getJitterEffectColorShifter();

    @Accessor("jitterEffectIntensityShifter")
    ValueShifter ssoptimizer$getJitterEffectIntensityShifter();

    @Accessor("jitterCopiesShifter")
    ValueShifter ssoptimizer$getJitterCopiesShifter();

    @Accessor("jitterMinRangeShifter")
    ValueShifter ssoptimizer$getJitterMinRangeShifter();

    @Accessor("jitterRangeShifter")
    ValueShifter ssoptimizer$getJitterRangeShifter();

    @Accessor("jitterUnder")
    JitterRenderer ssoptimizer$getJitterUnder();

    @Accessor("showModuleJitterUnder")
    boolean ssoptimizer$isShowModuleJitterUnder();

    @Accessor("jitterUnderEffectColorShifter")
    ColorShifter ssoptimizer$getJitterUnderEffectColorShifter();

    @Accessor("jitterUnderEffectIntensityShifter")
    ValueShifter ssoptimizer$getJitterUnderEffectIntensityShifter();

    @Accessor("jitterUnderCopiesShifter")
    ValueShifter ssoptimizer$getJitterUnderCopiesShifter();

    @Accessor("jitterUnderMinRangeShifter")
    ValueShifter ssoptimizer$getJitterUnderMinRangeShifter();

    @Accessor("jitterUnderRangeShifter")
    ValueShifter ssoptimizer$getJitterUnderRangeShifter();

    @Accessor("smallT")
    Sprite ssoptimizer$getSmallT();

    @Accessor("smallH")
    Sprite ssoptimizer$getSmallH();

    @Accessor("mediumT")
    Sprite ssoptimizer$getMediumT();

    @Accessor("mediumH")
    Sprite ssoptimizer$getMediumH();

    @Accessor("largeT")
    Sprite ssoptimizer$getLargeT();

    @Accessor("largeH")
    Sprite ssoptimizer$getLargeH();

    @Accessor("isAnimatedLaunch")
    boolean ssoptimizer$isAnimatedLaunch();

    @Accessor("launchingShip")
    Ship ssoptimizer$getLaunchingShip();

    @Accessor("sinceLaunch")
    float ssoptimizer$getSinceLaunch();

    @Accessor("copyLocation")
    Vector2f ssoptimizer$getCopyLocation();

}
