package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.GenericTextureParticle;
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

@Mixin(targets = GameClassNames.GENERIC_TEXTURE_PARTICLE_DOTTED)
public abstract class GenericTextureParticleMixin implements ParticlePackable {

    @Shadow(remap = false, aliases = "texture")
    private TextureObject ssoptimizer$texture;

    @Shadow(remap = false, aliases = "color")
    private Color ssoptimizer$color;

    @Shadow(remap = false, aliases = "src")
    private int ssoptimizer$src;

    @Shadow(remap = false, aliases = "dst")
    private int ssoptimizer$dst;

    @Shadow(remap = false, aliases = "offsetX")
    private float ssoptimizer$offsetX;

    @Shadow(remap = false, aliases = "offsetY")
    private float ssoptimizer$offsetY;

    @Shadow(remap = false, aliases = "width")
    private float ssoptimizer$width;

    @Shadow(remap = false, aliases = "height")
    private float ssoptimizer$height;

    @Shadow(remap = false, aliases = "tw")
    private float ssoptimizer$tw;

    @Shadow(remap = false, aliases = "th")
    private float ssoptimizer$th;

    @Shadow(remap = false, aliases = "renderCount")
    private int ssoptimizer$renderCount;

    @Shadow(remap = false)
    boolean fullyFadedIn;

    @Shadow(remap = false, aliases = "fullBrightnessFraction")
    private float ssoptimizer$fullBrightnessFraction;

    @Unique
    private transient Color ssoptimizer$cachedColor;

    @Unique
    private transient int ssoptimizer$cachedRgb;

    @Unique
    private transient int ssoptimizer$cachedAlpha;

    @Overwrite(remap = false)
    public void preBatch() {
        BridgeSupport.recordLegacyTextureBlend(true, true, null, null, BlendEquation.INHERIT);
        ssoptimizer$texture.bind();
        ParticleBatchHelper.beginGenericTextureBatch(((Object) this).getClass() == GenericTextureParticle.class);
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$render(CallbackInfo ci) {
        if (!ParticleBatchHelper.isGenericTextureBatchActive()) {
            return;
        }
        BaseParticle base = (BaseParticle) (Object) this;
        float brightness = ssoptimizer$computeBrightness(base);
        ParticleBatchHelper.addGenericTextureParticle(
                ssoptimizer$packedRgba(brightness),
                ssoptimizer$src, ssoptimizer$dst,
                base.getX(), base.getY(), base.getAngle(),
                ssoptimizer$offsetX, ssoptimizer$offsetY,
                ssoptimizer$width, ssoptimizer$height,
                ssoptimizer$tw, ssoptimizer$th,
                ssoptimizer$renderCount);
        ci.cancel();
    }

    @Overwrite(remap = false)
    public void postBatch() {
        ParticleBatchHelper.flushGenericTextureBatch();
        BridgeSupport.recordLegacyTextureBlend(false, true, null, null, BlendEquation.INHERIT);
    }

    @Override
    public Kind ssoptimizer$particleKind() {
        return Kind.GENERIC;
    }

    @Override
    public boolean ssoptimizer$isAdditiveBlend() {
        return ssoptimizer$dst == BlendFactor.ONE.glFactor();
    }

    @Override
    public void ssoptimizer$packInto(ParticleChunkBuffer sink) {
        BaseParticle base = (BaseParticle) (Object) this;
        float brightness = ssoptimizer$computeBrightnessReadOnly(base);
        int argb = this.ssoptimizer$color.getRGB();
        int rgba = ((argb & 0x00FFFFFF) << 8) | (((int) (((argb >>> 24) & 255) * brightness)) & 255);
        sink.addGeneric(
                rgba,
                ssoptimizer$src, ssoptimizer$dst,
                base.getX(), base.getY(), base.getAngle(),
                ssoptimizer$offsetX, ssoptimizer$offsetY,
                ssoptimizer$width, ssoptimizer$height,
                ssoptimizer$tw, ssoptimizer$th,
                ssoptimizer$renderCount);
    }

    @Override
    public void ssoptimizer$syncPostAdvanceState() {
        if (!fullyFadedIn && ((BaseParticle) (Object) this).getBrightness() >= 1.0f) {
            fullyFadedIn = true;
        }
    }

    @Unique
    private float ssoptimizer$computeBrightnessReadOnly(BaseParticle base) {
        float brightness = base.getBrightness();
        boolean faded = fullyFadedIn || brightness >= 1.0f;
        if (faded && ssoptimizer$fullBrightnessFraction > 0.0f) {
            brightness = base.getAge() / base.getMaxAge();
            if (brightness > ssoptimizer$fullBrightnessFraction) {
                brightness = 1.0f - (brightness - ssoptimizer$fullBrightnessFraction)
                        / (1.0f - ssoptimizer$fullBrightnessFraction);
            } else {
                brightness = 1.0f;
            }
        }
        return brightness;
    }

    @Unique
    private float ssoptimizer$computeBrightness(BaseParticle base) {
        float brightness = base.getBrightness();
        if (brightness >= 1.0f) {
            fullyFadedIn = true;
        }
        if (fullyFadedIn && ssoptimizer$fullBrightnessFraction > 0.0f) {
            brightness = base.getAge() / base.getMaxAge();
            if (brightness > ssoptimizer$fullBrightnessFraction) {
                brightness = 1.0f - (brightness - ssoptimizer$fullBrightnessFraction)
                        / (1.0f - ssoptimizer$fullBrightnessFraction);
            } else {
                brightness = 1.0f;
            }
        }
        return brightness;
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
