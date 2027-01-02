package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.loading.specs.ProjectileSpec;
import com.fs.starfarer.renderers.ProjectileRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.common.render.entity.MovingRayModernEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.MovingRayModernEntity;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "com.fs.starfarer.combat.entities.MovingRay", remap = false)
public abstract class MovingRayModernMixin implements MovingRayModernEntity {

    @Shadow
    private ProjectileSpec spec;

    @Shadow
    private ProjectileRenderer.ProjectileAnimator projAnimator;

    @Shadow
    private ShineRenderer shine;

    @Shadow
    private float maxPulseLength;

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        final MovingRay self = (MovingRay) (Object) this;
        return self.getClass() == MovingRay.class
                && this.spec != null
                && this.projAnimator != null
                && this.spec.getFringeColor() != null
                && this.spec.getCoreColor() != null
                && MovingRayModernEncoder.isSupportedSpawnType(this.spec.getSpawnType());
    }

    @Override
    public String ssoptimizer$parallelFallbackReason(final CombatEngineLayers layer, final CombatViewport viewport) {
        if (this.spec == null || this.projAnimator == null) {
            return "movingray:nullField";
        }
        if (this.spec.getFringeColor() == null || this.spec.getCoreColor() == null) {
            return "movingray:nullColor";
        }
        if (!MovingRayModernEncoder.isSupportedSpawnType(this.spec.getSpawnType())) {
            return "movingray:spawnType:" + this.spec.getSpawnType();
        }
        return "movingray:ineligible";
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        final MovingRay self = (MovingRay) (Object) this;
        final Vector2f from = self.getFrom();
        final Vector2f to = self.getTo();
        if (from == null || to == null) {
            return false;
        }
        if (!viewport.isNearViewport(from, 100.0f) || !viewport.isNearViewport(to, 100.0f)) {
            return false;
        }
        if (!MovingRayModernEncoder.hasVisibleColor(this.spec.getFringeColor(), this.spec.getCoreColor())) {
            return false;
        }
        ModernSpriteGeometry.prepareShineAtlasRemap(this.shine);
        return true;
    }

    @Override
    public boolean ssoptimizer$areTexturesReady(final long readyTexGen) {
        return MovingRayModernEncoder.areTexturesReady(this.shine, this.projAnimator, readyTexGen);
    }

    @Override
    public String ssoptimizer$textureFallbackReason(final long readyTexGen) {
        return readyTexGen <= 0L ? "movingray:gen0" : "movingray:unready";
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        final MovingRay self = (MovingRay) (Object) this;
        return MovingRayModernEncoder.encode(
                encoder,
                this.projAnimator,
                self.getVelocity(),
                this.spec.getFringeColor(),
                this.spec.getCoreColor(),
                self.getFrom(),
                self.getTo(),
                this.spec.getWidth(),
                this.spec.getCoreWidthMult(),
                self.getBrightness(),
                this.maxPulseLength,
                this.shine,
                readyTexGen);
    }

}
