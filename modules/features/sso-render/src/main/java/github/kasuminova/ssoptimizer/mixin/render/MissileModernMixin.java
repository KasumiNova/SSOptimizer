package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatUI;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.ship.ShipEngineController;
import com.fs.starfarer.combat.entities.ship.WeaponSpriteRenderer;
import com.fs.starfarer.loading.specs.MissileSpec;
import com.fs.starfarer.renderers.FfIndicator;
import com.fs.starfarer.renderers.JitterRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import com.fs.starfarer.renderers.damage.EmpArcRenderer;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.ValueShifter;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.engine.EngineBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineBridge;
import github.kasuminova.ssoptimizer.common.render.engine.ShipEngineRenderToggle;
import github.kasuminova.ssoptimizer.common.render.entity.JitterPrng;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernParallelEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.JitterRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipEngineControllerAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.awt.Color;

@Mixin(targets = GameClassNames.MISSILE_DOTTED, remap = false)
public abstract class MissileModernMixin implements ModernParallelEntity {

    @Shadow
    private MissileSpec spec;

    @Shadow
    private FfIndicator ffInd;

    @Shadow
    private Sprite sprite;

    @Shadow
    private float spriteAlphaOverride;

    @Shadow
    private float glowRadius;

    @Shadow
    private ShineRenderer shine;

    @Shadow
    private boolean renderGlowAbove;

    @Shadow
    private boolean mineHasNoSprite;

    @Shadow
    private float timeSinceFizzling;

    @Shadow
    private float fizzleTime;

    @Shadow
    private float noGlowTime;

    @Shadow
    private ShipEngineController engineController;

    @Shadow
    private WeaponSpriteRenderer.RecoilAnimator glowAnimator;

    @Shadow
    private boolean isMine;

    @Shadow
    private boolean isMinePrimed;

    @Shadow
    private Sprite glow;

    @Shadow
    private Color glowColor;

    @Shadow
    private boolean overloaded;

    @Shadow
    private EmpArcRenderer empDecal;

    @Shadow
    private JitterRenderer jitter;

    @Shadow
    private ColorShifter jitterEffectColorShifter;

    @Shadow
    private ValueShifter jitterEffectIntensityShifter;

    @Shadow
    private ValueShifter jitterCopiesShifter;

    @Shadow
    private ValueShifter jitterMinRangeShifter;

    @Shadow
    private ValueShifter jitterRangeShifter;

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        return ((Object) this).getClass() == Missile.class && this.sprite != null;
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        final Missile self = (Missile) (Object) this;
        if (!viewport.isNearViewport(self.getLocation(), self.getCollisionRadius() * 2.0f)) {
            return false;
        }
        if (layer != CombatEngineLayers.FF_INDICATORS_LAYER) {
            ModernSpriteGeometry.prepareAtlasRemap(this.sprite);
            ModernSpriteGeometry.prepareAtlasRemap(this.glow);
            ModernSpriteGeometry.prepareShineAtlasRemap(this.shine);
        }
        return true;
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        final Missile self = (Missile) (Object) this;
        final Vector2f loc = self.getLocation();
        if (layer == CombatEngineLayers.FF_INDICATORS_LAYER) {
            final CombatEngine engine = CombatEngine.getInstance();
            final CombatUI ui = engine != null ? engine.getCombatUI() : null;
            if ((ui != null && ui.isHideHud())
                    || this.ffInd == null
                    || this.ffInd.isFriendly()
                    || self.isFlare()
                    || this.spec == null
                    || !this.spec.isRenderTargetIndicator()) {
                return ModernRenderOutcome.SKIPPED;
            }
            return ModernSpriteGeometry.emitFfIndicator(encoder, this.ffInd, loc.x, loc.y, 1.0f, -1.0f);
        }

        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final float baseAlpha = self.getCurrentBaseAlpha();
        final float spriteAlpha = this.spriteAlphaOverride >= 0.0f ? this.spriteAlphaOverride : baseAlpha;
        final float facing = self.getFacing();
        final float rotDeg = facing - 90.0f;
        boolean encodedAny = false;

        final boolean glowUnder = this.glowRadius > 0.0f && this.shine != null && !this.renderGlowAbove;
        if (glowUnder) {
            final ModernRenderOutcome shineOut = ModernSpriteGeometry.emitShine(
                    encoder, this.shine, readyTexGen, loc.x, loc.y, spriteAlpha, this.mineHasNoSprite);
            if (shineOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= (shineOut == ModernRenderOutcome.ENCODED);
        }

        final SpriteUvAccessor spAcc = (SpriteUvAccessor) this.sprite;
        final int bodyAbgr = ModernSpriteGeometry.packColor(spAcc.ssoptimizer$getColor(), spriteAlpha);
        final BlendMode bodyBlend = glowUnder ? BlendMode.ADDITIVE : BlendMode.ALPHA;
        final ModernRenderOutcome bodyOut = ModernSpriteGeometry.emitSpriteAtCenter(
                encoder, pipeline, this.sprite, readyTexGen, loc.x, loc.y,
                -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                rotDeg, bodyAbgr, bodyBlend);
        if (bodyOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= (bodyOut == ModernRenderOutcome.ENCODED);

        if (this.glowRadius > 0.0f && this.shine != null && this.renderGlowAbove) {
            final ModernRenderOutcome shineOut = ModernSpriteGeometry.emitShine(
                    encoder, this.shine, readyTexGen, loc.x, loc.y, spriteAlpha, this.mineHasNoSprite);
            if (shineOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= (shineOut == ModernRenderOutcome.ENCODED);
        }

        if (this.timeSinceFizzling <= this.fizzleTime - this.noGlowTime && this.engineController != null) {
            final ShipEngineControllerAccessor ecAcc = (ShipEngineControllerAccessor) this.engineController;
            if (ecAcc.ssoptimizer$getState() != ShipEngineController.EngineControllerState.REPAIRING) {
                final Engine engineGlow = ecAcc.ssoptimizer$getEngineGlow();
                if (engineGlow != null) {
                    if (!(engineGlow instanceof EngineBridge bridge) || !ShipEngineRenderToggle.isEnabled()) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    final ModernRenderOutcome engOut = EngineBatch.getInstance().tryEncodeWorldSpace(
                            bridge, 1.0f, loc.x, loc.y, readyTexGen, encoder);
                    if (engOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= (engOut == ModernRenderOutcome.ENCODED);
                }
            }
        }

        if (this.glowAnimator != null && this.glow != null) {
            float glowAlpha = (this.glowAnimator.getRecoil() - 0.5f) * 2.0f;
            if (this.isMine && this.shine != null) {
                glowAlpha = this.shine.getAlphaMult() * 2.0f;
            } else if (this.isMinePrimed) {
                glowAlpha = 0.0f;
            }
            if (glowAlpha < 0.0f) {
                glowAlpha = 0.0f;
            } else if (glowAlpha > 1.0f) {
                glowAlpha = 1.0f;
            }
            final float finalGlowAlpha = glowAlpha * baseAlpha;
            final SpriteUvAccessor glowAcc = (SpriteUvAccessor) this.glow;
            final Color baseGlowColor = this.glowColor != null ? this.glowColor : glowAcc.ssoptimizer$getColor();
            final int glowAbgr = ModernSpriteGeometry.packColor(baseGlowColor, finalGlowAlpha);
            final ModernRenderOutcome glowOut = ModernSpriteGeometry.emitSpriteAtCenter(
                    encoder, pipeline, this.glow, readyTexGen, loc.x, loc.y,
                    -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    rotDeg, glowAbgr, null);
            if (glowOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= (glowOut == ModernRenderOutcome.ENCODED);

            if (this.isMine) {
                final float gw = glowAcc.ssoptimizer$getWidth() * 0.67f;
                final float gh = glowAcc.ssoptimizer$getHeight() * 0.67f;
                final int coreGlowAbgr = ModernSpriteGeometry.packColor(Color.WHITE, finalGlowAlpha * 0.5f);
                final ModernRenderOutcome mineCoreOut = ModernSpriteGeometry.emitSpriteAtCenter(
                        encoder, pipeline, this.glow, readyTexGen, loc.x, loc.y,
                        gw, gh, gw * 0.5f, gh * 0.5f, rotDeg, coreGlowAbgr, null);
                if (mineCoreOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= (mineCoreOut == ModernRenderOutcome.ENCODED);
            }
        }

        if (this.overloaded && this.empDecal != null) {
            final ModernRenderOutcome empOut = ModernSpriteGeometry.emitEmpArcOverlay(
                    encoder, this.empDecal, readyTexGen, loc.x, loc.y, facing);
            if (empOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= (empOut == ModernRenderOutcome.ENCODED);
        }

        if (this.jitter != null) {
            final Color jColor = this.jitterEffectColorShifter.getCurr();
            final float intensity = this.jitterEffectIntensityShifter.getCurr();
            int copies = (int) this.jitterCopiesShifter.getCurr();
            if (copies < 1 && this.jitterCopiesShifter.isShifted()) {
                copies = 1;
            }
            if (copies > 0 && intensity > 0.0f) {
                final float minRange = this.jitterMinRangeShifter.getCurr();
                final float maxRange = this.jitterRangeShifter.getCurr() * intensity;
                final JitterRendererAccessor jAcc = (JitterRendererAccessor) this.jitter;
                final Vector2f jDir = jAcc.ssoptimizer$getJitterDirection();
                final float jDirX = jDir != null ? jDir.x : 0.0f;
                final float jDirY = jDir != null ? jDir.y : 0.0f;
                final float jLen = jAcc.ssoptimizer$getJitterLength();
                final boolean circular = jAcc.ssoptimizer$isCircular();
                final JitterPrng prng = new JitterPrng(jAcc.ssoptimizer$getSeed());
                final float[] offset = new float[2];
                final int jitterAbgr = ModernSpriteGeometry.packColor(jColor, intensity);
                for (int c = 0; c < copies; c++) {
                    prng.nextJitterOffset(minRange, maxRange, circular, jDir != null, jDirX, jDirY, jLen, offset);
                    final ModernRenderOutcome jOut = ModernSpriteGeometry.emitSpriteAtCenter(
                            encoder, pipeline, this.sprite, readyTexGen,
                            loc.x + offset[0], loc.y + offset[1],
                            -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                            rotDeg, jitterAbgr, BlendMode.ADDITIVE);
                    if (jOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= (jOut == ModernRenderOutcome.ENCODED);
                }
            }
        }

        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

}
