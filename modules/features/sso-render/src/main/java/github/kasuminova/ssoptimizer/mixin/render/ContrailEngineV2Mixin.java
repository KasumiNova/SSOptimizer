package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureManager;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.loading.specs.EngineSlot;
import com.fs.starfarer.prototype.Utils;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailAdvanceHelper;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailBatchHelper;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignContrailPointCap;
import github.kasuminova.ssoptimizer.common.render.campaign.ContrailEngineDirectBridge;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.util.List;
import java.util.Map;

@Mixin(ContrailEngineV2.class)
public abstract class ContrailEngineV2Mixin implements ContrailEngineDirectBridge {

    @Shadow(remap = false)
    private Map<Object, ContrailEngineV2.Contrail> contrails;

    @Unique
    private transient int ssoptimizer$removalGeneration;

    @Inject(method = "render(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderContrails(float alphaMult, CallbackInfo ci) {
        if (CampaignContrailBatchHelper.tryRenderContrails(contrails, alphaMult)) {
            ci.cancel();
        }
    }

    @Overwrite(remap = false)
    public void advance(float amount) {
        if (CampaignContrailAdvanceHelper.advance(contrails, amount)) {
            this.ssoptimizer$removalGeneration++;
        }
    }

    @Inject(method = "clear()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$bumpGenerationOnClear(final CallbackInfo ci) {
        this.ssoptimizer$removalGeneration++;
    }

    @Inject(method = "removeContrail(Ljava/lang/Object;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$bumpGenerationOnRemove(final Object source, final CallbackInfo ci) {
        this.ssoptimizer$removalGeneration++;
    }

    @Inject(method = "addPoint", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$capContrailPoints(final Object source,
                                               final Vector2f point,
                                               final Vector2f vel,
                                               final float brightness,
                                               final CallbackInfo ci) {
        if (CampaignContrailPointCap.isContrailPointCapReached(
                contrails.get(source), CampaignContrailPointCap.maxPoints())) {
            ci.cancel();
        }
    }

    @Override
    public int ssoptimizer$getRemovalGeneration() {
        return this.ssoptimizer$removalGeneration;
    }

    @Override
    public ContrailEngineV2.Contrail ssoptimizer$initContrailDirect(
            final Object source,
            final Color color,
            final float width,
            final float duration,
            final float minSegLength,
            final float maxSegLength,
            final float widthMultiplier,
            final ContrailEngine.ContrailWidthMode mode,
            final EngineSlot.BlendMode blendMode,
            final boolean autoCleanup) {
        final ContrailEngineV2.Contrail contrail = new ContrailEngineV2.Contrail();
        contrail.source = source;
        contrail.tex = TextureManager.getTexture("graphics/fx/contrail64b.png");
        contrail.blendMode = blendMode;
        contrail.color = color;
        contrail.width = width;
        contrail.minSegLength = minSegLength;
        contrail.maxSegLength = maxSegLength;
        contrail.duration = duration;
        contrail.mode = mode;
        contrail.widthMultiplier = widthMultiplier;
        contrail.autoCleanup = autoCleanup;
        this.contrails.put(source, contrail);
        return contrail;
    }

    @Override
    public void ssoptimizer$addPointDirect(final ContrailEngineV2.Contrail contrail,
                                           final Vector2f point,
                                           final Vector2f vel,
                                           final float brightness) {
        if (contrail == null
                || CampaignContrailPointCap.isContrailPointCapReached(
                        contrail, CampaignContrailPointCap.maxPoints())) {
            return;
        }
        final List<ContrailEngineV2.ContrailPoint> points = contrail.points;
        final int size = points.size();
        if (size > 0) {
            final ContrailEngineV2.ContrailPoint tail = points.get(size - 1);
            final float dx = point.x - tail.point.x;
            final float dy = point.y - tail.point.y;
            final float distSq = dx * dx + dy * dy;
            final float minSeg = contrail.minSegLength;
            if (distSq < minSeg * minSeg) {
                return;
            }
        }

        final Vector2f prevLastPoint = contrail.lastPoint != null ? new Vector2f(contrail.lastPoint) : null;
        contrail.lastPoint = new Vector2f(point);

        final ContrailEngineV2.ContrailPoint next = new ContrailEngineV2.ContrailPoint();
        next.point = new Vector2f(point);
        next.width = contrail.width;
        next.maxWidth = contrail.width;
        next.maxBrightness = brightness;
        next.vel = vel;
        next.duration = contrail.duration;

        if (size == 0) {
            next.perp = new Vector2f(0.0F, 1.0F);
            next.maxBrightness = 0.0F;
            next.distToPrev = 0.0F;
            next.texCoord = 0.0F;
            contrail.addPoint(next);
            return;
        }

        final ContrailEngineV2.ContrailPoint prev = points.get(size - 1);
        final float dx = point.x - prev.point.x;
        final float dy = point.y - prev.point.y;
        final float dist = (float) Math.sqrt(dx * dx + dy * dy);
        if (size >= 2 && dist < contrail.minSegLength) {
            return;
        }

        final Vector2f dir = new Vector2f(dx, dy);
        next.distToPrev = dist;
        Utils.normalise(dir);
        final Vector2f perp = Utils.getPerpendicular(dir);
        prev.dirToNext = dir;
        next.perp = perp;
        next.texCoord = prev.texCoord + dist / 256.0F;

        if (size == 1) {
            next.maxBrightness = 0.0F;
            contrail.addPoint(next);
            return;
        }

        if (dist > contrail.maxSegLength) {
            if (prevLastPoint != null) {
                final ContrailEngineV2.ContrailPoint bridgePrev = new ContrailEngineV2.ContrailPoint();
                bridgePrev.point = new Vector2f(prevLastPoint);
                bridgePrev.width = prev.width * 0.5F;
                bridgePrev.maxWidth = prev.width * 0.5F;
                bridgePrev.maxBrightness = 0.0F;
                bridgePrev.vel = new Vector2f(prev.vel);
                bridgePrev.duration = prev.duration;
                bridgePrev.distToPrev = 0.0F;
                bridgePrev.perp = new Vector2f(prev.perp);
                bridgePrev.dirToNext = new Vector2f(prev.dirToNext);
                bridgePrev.texCoord = prev.texCoord;
                contrail.addPoint(bridgePrev);
            }

            final ContrailEngineV2.ContrailPoint bridgeNext = new ContrailEngineV2.ContrailPoint();
            bridgeNext.point = new Vector2f(point);
            bridgeNext.width = contrail.width;
            bridgeNext.maxWidth = contrail.width;
            bridgeNext.maxBrightness = 0.0F;
            bridgeNext.vel = new Vector2f(prev.vel);
            bridgeNext.duration = contrail.duration;
            bridgeNext.distToPrev = 0.0F;
            bridgeNext.perp = new Vector2f(perp);
            bridgeNext.dirToNext = new Vector2f(prev.dirToNext);
            contrail.addPoint(bridgeNext);
        }

        contrail.addPoint(next);
    }

}
