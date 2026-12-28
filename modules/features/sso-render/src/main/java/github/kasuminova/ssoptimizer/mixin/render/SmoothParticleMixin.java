package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.SmokeParticle;
import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.combat.entities.ContrailParticle;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleBatchHelper;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleChunkBuffer;
import github.kasuminova.ssoptimizer.common.render.particle.ParticlePackable;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;

@Mixin(targets = GameClassNames.SMOOTH_PARTICLE_DOTTED)
public abstract class SmoothParticleMixin implements ParticlePackable {

    @Shadow(remap = false, aliases = "color")
    private Color ssoptimizer$color;

    @Shadow(remap = false, aliases = "size")
    private float ssoptimizer$size;

    @Shadow(remap = false, aliases = "offsetX")
    private float ssoptimizer$offsetX;

    @Shadow(remap = false, aliases = "offsetY")
    private float ssoptimizer$offsetY;

    @Shadow(remap = false, aliases = "override")
    private TextureObject ssoptimizer$override;

    @Shadow(remap = false, aliases = "texture")
    private static TextureObject ssoptimizer$texture;

    @Unique
    private transient Color ssoptimizer$cachedColor;

    @Unique
    private transient int ssoptimizer$cachedArgb;

    @Overwrite(remap = false)
    public void preBatch() {
        ssoptimizer$configureBatch();
        if (!ParticleBatchHelper.beginSmoothBatch(ssoptimizer$isKnownSmoothClass())) {
            BridgeSupport.recordLegacyBeginQuads();
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$render(CallbackInfo ci) {
        if (!ParticleBatchHelper.isSmoothBatchActive()) {
            return;
        }
        BaseParticle base = (BaseParticle) (Object) this;
        if (base.getBrightnessOverride() != 0.0f && base.getBrightnessMult() != 0.0f) {
            ParticleBatchHelper.addSmoothParticle(
                    ssoptimizer$packedBrightnessRgba(base.getBrightness()),
                    base.getX(), base.getY(), ssoptimizer$offsetX, ssoptimizer$offsetY, ssoptimizer$size);
        }
        ci.cancel();
    }

    @Overwrite(remap = false)
    public void postBatch() {
        boolean hadModernBatch = ParticleBatchHelper.isSmoothBatchActive()
                || ParticleBatchHelper.hasPendingSmoothBatch();
        if (ParticleBatchHelper.hasPendingSmoothBatch()) {
            ssoptimizer$configureBatch();
        }
        if (ParticleBatchHelper.flushSmoothBatch()
                || (!hadModernBatch && BridgeSupport.hasOpenRecordingPrimitive())) {
            BridgeSupport.recordLegacyEndQuads();
        }
        BridgeSupport.recordLegacyTextureBlend(false, true, null, null, BlendEquation.INHERIT);
    }

    @Override
    public Kind ssoptimizer$particleKind() {
        return Kind.SMOOTH;
    }

    @Override
    public void ssoptimizer$packInto(ParticleChunkBuffer sink) {
        BaseParticle base = (BaseParticle) (Object) this;
        if (base.getBrightnessOverride() == 0.0f || base.getBrightnessMult() == 0.0f) {
            return;
        }
        Color current = this.ssoptimizer$color;
        int rgba = current == null ? 0
                : ParticleBatchHelper.brightnessRgbaFromArgb(current.getRGB(), base.getBrightness());
        sink.addSmooth(
                rgba,
                base.getX() + ssoptimizer$offsetX, base.getY() + ssoptimizer$offsetY, ssoptimizer$size);
    }

    @Unique
    private int ssoptimizer$packedBrightnessRgba(float brightness) {
        Color current = this.ssoptimizer$color;
        if (current == null) {
            return 0;
        }
        if (current != this.ssoptimizer$cachedColor) {
            this.ssoptimizer$cachedArgb = current.getRGB();
            this.ssoptimizer$cachedColor = current;
        }
        return ParticleBatchHelper.brightnessRgbaFromArgb(this.ssoptimizer$cachedArgb, brightness);
    }

    @Unique
    private boolean ssoptimizer$isKnownSmoothClass() {
        Class<?> cls = ((Object) this).getClass();
        return cls == SmoothParticle.class
                || cls == SmokeParticle.class
                || cls == ContrailParticle.class;
    }

    @Unique
    private void ssoptimizer$configureBatch() {
        BlendFactor destinationBlend = ssoptimizer$isSmoothAlphaBlend()
                ? BlendFactor.ONE_MINUS_SRC_ALPHA
                : BlendFactor.ONE;
        BridgeSupport.recordLegacyTextureBlend(
                true, true, BlendFactor.SRC_ALPHA, destinationBlend, BlendEquation.INHERIT);
        TextureObject texture = ssoptimizer$override != null ? ssoptimizer$override : ssoptimizer$texture;
        texture.bind();
    }
}
