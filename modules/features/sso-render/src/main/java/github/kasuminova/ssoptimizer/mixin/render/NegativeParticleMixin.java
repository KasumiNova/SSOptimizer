package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.NegativeParticle;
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

@Mixin(targets = GameClassNames.NEGATIVE_PARTICLE_DOTTED)
public abstract class NegativeParticleMixin implements ParticlePackable {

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
    private transient int ssoptimizer$cachedRgb;

    @Unique
    private transient int ssoptimizer$cachedAlpha;

    @Overwrite(remap = false)
    public void preBatch() {
        BridgeSupport.recordLegacyTextureBlend(
                true, true, BlendFactor.SRC_ALPHA, BlendFactor.ONE, BlendEquation.REVERSE_SUBTRACT);
        if (ssoptimizer$override != null) {
            ssoptimizer$override.bind();
        } else {
            ssoptimizer$texture.bind();
        }
        if (!ParticleBatchHelper.beginNegativeBatch(((Object) this).getClass() == NegativeParticle.class)) {
            BridgeSupport.recordLegacyBeginQuads();
        }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$render(CallbackInfo ci) {
        if (!ParticleBatchHelper.isNegativeBatchActive()) {
            return;
        }
        BaseParticle base = (BaseParticle) (Object) this;
        ParticleBatchHelper.addNegativeParticle(
                ssoptimizer$packedRgba(base.getBrightness()),
                base.getX(), base.getY(), ssoptimizer$offsetX, ssoptimizer$offsetY, ssoptimizer$size);
        ci.cancel();
    }

    @Overwrite(remap = false)
    public void postBatch() {
        boolean hadModernBatch = ParticleBatchHelper.isNegativeBatchActive()
                || ParticleBatchHelper.hasPendingNegativeBatch();
        if (ParticleBatchHelper.flushNegativeBatch()
                || (!hadModernBatch && BridgeSupport.hasOpenRecordingPrimitive())) {
            BridgeSupport.recordLegacyEndQuads();
        }
        BridgeSupport.recordLegacyTextureBlend(false, true, null, null, BlendEquation.ADD);
    }

    @Override
    public Kind ssoptimizer$particleKind() {
        return Kind.NEGATIVE;
    }

    @Override
    public void ssoptimizer$packInto(ParticleChunkBuffer sink) {
        BaseParticle base = (BaseParticle) (Object) this;
        int argb = this.ssoptimizer$color.getRGB();
        int rgba = ((argb & 0x00FFFFFF) << 8) | (((int) (((argb >>> 24) & 255) * base.getBrightness())) & 255);
        sink.addNegative(
                rgba,
                base.getX() + ssoptimizer$offsetX, base.getY() + ssoptimizer$offsetY, ssoptimizer$size);
    }

    @Unique
    private int ssoptimizer$packedRgba(float brightness) {
        Color current = this.ssoptimizer$color;
        if (current != this.ssoptimizer$cachedColor) {
            int argb = current.getRGB();
            this.ssoptimizer$cachedRgb = (argb & 0x00FFFFFF) << 8;
            this.ssoptimizer$cachedAlpha = (argb >>> 24) & 255;
            this.ssoptimizer$cachedColor = current;
        }
        return this.ssoptimizer$cachedRgb | (((int) (this.ssoptimizer$cachedAlpha * brightness)) & 255);
    }
}
