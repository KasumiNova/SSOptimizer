package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.BallisticProjectile;
import com.fs.starfarer.combat.entities.TrailExtender;
import com.fs.starfarer.loading.specs.ProjectileSpec;
import com.fs.starfarer.renderers.ProjectileRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.BallisticProjectileEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.BallisticProjectileModernEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernParallelEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShineRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = GameClassNames.BALLISTIC_PROJECTILE_DOTTED, remap = false)
public abstract class BallisticProjectileModernMixin implements BallisticProjectileModernEntity {
    @Shadow
    private ProjectileSpec spec;

    @Shadow
    private ProjectileRenderer.ProjectileAnimator projAnimator;

    @Shadow
    private TrailExtender trailExtender;

    @Shadow
    private ShineRenderer shine;

    @Override
    public ProjectileSpec ssoptimizer$ballisticSpec() {
        return this.spec;
    }

    @Override
    public ProjectileRenderer.ProjectileAnimator ssoptimizer$ballisticAnimator() {
        return this.projAnimator;
    }

    @Override
    public TrailExtender ssoptimizer$ballisticTrailExtender() {
        return this.trailExtender;
    }

    @Override
    public ShineRenderer ssoptimizer$ballisticShine() {
        return this.shine;
    }

    @Override
    public Vector2f ssoptimizer$ballisticLocation() {
        return ((BallisticProjectile) (Object) this).getLocation();
    }

    @Override
    public Vector2f ssoptimizer$ballisticVelocity() {
        return ((BallisticProjectile) (Object) this).getVelocity();
    }

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        return ((Object) this).getClass() == BallisticProjectile.class
                && this.spec != null
                && this.trailExtender != null
                && this.projAnimator != null;
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        final BallisticProjectile self = (BallisticProjectile) (Object) this;
        if (!viewport.isNearViewport(self.getLocation(), this.spec.getLength() * 1.5f)) {
            return false;
        }
        ModernSpriteGeometry.prepareShineAtlasRemap(this.shine);
        return true;
    }

    @Override
    public boolean ssoptimizer$areTexturesReady(final long readyTexGen) {
        if (this.shine != null) {
            final Sprite glow = ((ShineRendererAccessor) this.shine).ssoptimizer$getGlowSprite();
            if (glow != null) {
                if (((SpriteUvAccessor) glow).ssoptimizer$isTexClamp()
                        || ModernSpriteGeometry.peekSpriteTextureId(glow, readyTexGen) < 0) {
                    return false;
                }
            }
        }
        return BallisticProjectileEncoder.areTexturesReady(this.projAnimator, readyTexGen);
    }

    @Override
    public String ssoptimizer$textureFallbackReason(final long readyTexGen) {
        if (this.shine != null) {
            final Sprite glow = ((ShineRendererAccessor) this.shine).ssoptimizer$getGlowSprite();
            if (glow != null) {
                if (((SpriteUvAccessor) glow).ssoptimizer$isTexClamp()) {
                    return "ballistic:shine:texClamp";
                }
                if (ModernSpriteGeometry.peekSpriteTextureId(glow, readyTexGen) < 0) {
                    return readyTexGen <= 0L ? "ballistic:shine:gen0" : "ballistic:shine:unready";
                }
            }
        }
        return BallisticProjectileEncoder.describeUnreadyTexture(this.projAnimator, readyTexGen);
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        final BallisticProjectile self = (BallisticProjectile) (Object) this;
        final Vector2f loc = self.getLocation();
        final Vector2f tailPos = this.trailExtender.getTailPos();
        final float brightnessMult = this.trailExtender.getBrightnessMult();
        boolean encodedAny = false;

        if (this.shine != null) {
            final ModernRenderOutcome shineOut = ModernSpriteGeometry.emitShine(
                    encoder, this.shine, readyTexGen, loc.x, loc.y, brightnessMult, false);
            if (shineOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (shineOut == ModernRenderOutcome.ENCODED) {
                encodedAny = true;
            }
        }

        final ModernRenderOutcome bodyOut = BallisticProjectileEncoder.encode(
                encoder,
                this.projAnimator,
                self.getVelocity(),
                this.spec.getFringeColor(),
                this.spec.getCoreColor(),
                loc,
                tailPos,
                this.spec.getWidth(),
                this.spec.getCoreWidthMult(),
                brightnessMult,
                readyTexGen
        );
        if (bodyOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        return (encodedAny || bodyOut == ModernRenderOutcome.ENCODED)
                ? ModernRenderOutcome.ENCODED
                : ModernRenderOutcome.SKIPPED;
    }
}
