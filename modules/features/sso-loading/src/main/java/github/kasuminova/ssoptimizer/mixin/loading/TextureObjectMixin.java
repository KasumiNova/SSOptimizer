package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureBinding;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureFastState;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResidency;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.awt.Color;

@Mixin(targets = GameClassNames.TEXTURE_OBJECT_DOTTED)
public abstract class TextureObjectMixin implements TextureFastState, ResidentTextureState {

    @Shadow(remap = false)
    private int bindTarget;

    @Shadow(remap = false)
    private int textureId;

    @Shadow(remap = false)
    private Color averageColor;

    @Shadow(remap = false)
    private Color upperHalfColor;

    @Shadow(remap = false)
    private Color lowerHalfColor;

    @Unique
    private transient volatile long ssoptimizer$fastReadyContextGen = Long.MIN_VALUE;

    @Unique
    private transient String ssoptimizer$fastTrackedPath;

    @Override
    public long ssoptimizer$getFastReadyContextGen() {
        return ssoptimizer$fastReadyContextGen;
    }

    @Override
    public void ssoptimizer$setFastReadyContextGen(final long generation) {
        this.ssoptimizer$fastReadyContextGen = generation;
    }

    @Override
    public String ssoptimizer$getFastTrackedPath() {
        return ssoptimizer$fastTrackedPath;
    }

    @Override
    public void ssoptimizer$setFastTrackedPath(final String path) {
        this.ssoptimizer$fastTrackedPath = path;
    }

    @Override
    public int ssoptimizer$peekResidentTextureId(final long expectedContextGen) {
        if (expectedContextGen <= 0L) {
            return 0;
        }
        final int id = this.textureId;
        return (id > 0 && this.ssoptimizer$fastReadyContextGen == expectedContextGen) ? id : 0;
    }

    @Override
    public Color ssoptimizer$peekAverageColor() {
        return this.averageColor;
    }

    @Override
    public Color ssoptimizer$peekUpperHalfColor() {
        return this.upperHalfColor;
    }

    @Overwrite(remap = false)
    public void bind() {
        TextureBinding.bindTexture((com.fs.graphics.TextureObject) (Object) this, bindTarget);
    }

    @Overwrite(remap = false)
    public int getTextureId() {
        final int id = textureId;
        if (id > 0
                && ssoptimizer$fastReadyContextGen == TextureBinding.fastReadyGeneration()
                && TextureBinding.canUseGetTextureIdFastPath()) {
            return id;
        }
        return TextureBinding.getTextureId(
                (com.fs.graphics.TextureObject) (Object) this, bindTarget, id);
    }

    @Inject(method = "getAverageColor", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureAverageColor(final CallbackInfoReturnable<Color> cir) {
        if (this.averageColor == null) {
            TextureResidency.ensureColorsResolved((com.fs.graphics.TextureObject) (Object) this);
        }
    }

    @Inject(method = "getUpperHalfColor", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureUpperHalfColor(final CallbackInfoReturnable<Color> cir) {
        if (this.upperHalfColor == null) {
            TextureResidency.ensureColorsResolved((com.fs.graphics.TextureObject) (Object) this);
        }
    }

    @Inject(method = "getLowerHalfColor", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureLowerHalfColor(final CallbackInfoReturnable<Color> cir) {
        if (this.lowerHalfColor == null) {
            TextureResidency.ensureColorsResolved((com.fs.graphics.TextureObject) (Object) this);
        }
    }
}
