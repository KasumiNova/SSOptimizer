package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.NebulaParticle;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.state.BlendEquation;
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

@Mixin(targets = GameClassNames.NEBULA_PARTICLE_DOTTED)
public abstract class NebulaParticleMixin implements ParticlePackable {

    @Shadow(remap = false, aliases = "texture")
    private TextureObject ssoptimizer$texture;

    @Shadow(remap = false, aliases = "color")
    private Color ssoptimizer$color;

    @Shadow(remap = false, aliases = "offsetX")
    private float ssoptimizer$offsetX;

    @Shadow(remap = false, aliases = "offsetY")
    private float ssoptimizer$offsetY;

    @Shadow(remap = false, aliases = "width")
    private float ssoptimizer$width;

    @Shadow(remap = false, aliases = "height")
    private float ssoptimizer$height;

    @Shadow(remap = false, aliases = "tileX")
    private int ssoptimizer$tileX;

    @Shadow(remap = false, aliases = "tileY")
    private int ssoptimizer$tileY;

    @Shadow(remap = false, aliases = "tileCols")
    private int ssoptimizer$tileCols;

    @Shadow(remap = false, aliases = "src")
    private int ssoptimizer$src;

    @Shadow(remap = false, aliases = "dst")
    private int ssoptimizer$dst;

    @Shadow(remap = false, aliases = "negative")
    private boolean ssoptimizer$negative;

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
        BridgeSupport.recordLegacyTextureBlend(
                true, true, null, null,
                ssoptimizer$negative ? BlendEquation.REVERSE_SUBTRACT : BlendEquation.INHERIT);
        ssoptimizer$texture.bind();
        ParticleBatchHelper.beginNebulaBatch(((Object) this).getClass() == NebulaParticle.class);
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$render(CallbackInfo ci) {
        if (!ParticleBatchHelper.isNebulaBatchActive()) {
            return;
        }
        BaseParticle base = (BaseParticle) (Object) this;
        float brightness = ssoptimizer$computeBrightness(base);
        final float tileFrac = ssoptimizer$tileCols == 2 ? 0.5f : 0.25f;
        final float u0 = ssoptimizer$tileX * tileFrac;
        final float v0 = ssoptimizer$tileY * tileFrac;

        ParticleBatchHelper.addNebulaParticle(
                ssoptimizer$packedRgba(brightness),
                ssoptimizer$src, ssoptimizer$dst,
                base.getX(), base.getY(), base.getAngle(),
                ssoptimizer$offsetX, ssoptimizer$offsetY,
                ssoptimizer$width, ssoptimizer$height,
                u0, v0, u0 + tileFrac, v0 + tileFrac);
        ci.cancel();
    }

    @Overwrite(remap = false)
    public void postBatch() {
        ParticleBatchHelper.flushNebulaBatch();
        BridgeSupport.recordLegacyTextureBlend(
                false, true, null, null,
                ssoptimizer$negative ? BlendEquation.ADD : BlendEquation.INHERIT);
    }

    @Override
    public Kind ssoptimizer$particleKind() {
        return Kind.NEBULA;
    }

    @Override
    public void ssoptimizer$packInto(ParticleChunkBuffer sink) {
        BaseParticle base = (BaseParticle) (Object) this;
        float brightness = ssoptimizer$computeBrightnessReadOnly(base);
        final float tileFrac = ssoptimizer$tileCols == 2 ? 0.5f : 0.25f;
        final float u0 = ssoptimizer$tileX * tileFrac;
        final float v0 = ssoptimizer$tileY * tileFrac;
        int argb = this.ssoptimizer$color.getRGB();
        int rgba = ((argb & 0x00FFFFFF) << 8) | (((int) (((argb >>> 24) & 255) * brightness)) & 255);

        sink.addNebula(
                rgba,
                ssoptimizer$src, ssoptimizer$dst,
                base.getX(), base.getY(), base.getAngle(),
                ssoptimizer$offsetX, ssoptimizer$offsetY,
                ssoptimizer$width, ssoptimizer$height,
                u0, v0, u0 + tileFrac, v0 + tileFrac);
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
            if (brightness <= ssoptimizer$fullBrightnessFraction) {
                brightness = 1.0f;
            } else {
                brightness = 1.0f - (brightness - ssoptimizer$fullBrightnessFraction)
                        / (1.0f - ssoptimizer$fullBrightnessFraction);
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
            if (brightness <= ssoptimizer$fullBrightnessFraction) {
                brightness = 1.0f;
            } else {
                brightness = 1.0f - (brightness - ssoptimizer$fullBrightnessFraction)
                        / (1.0f - ssoptimizer$fullBrightnessFraction);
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
