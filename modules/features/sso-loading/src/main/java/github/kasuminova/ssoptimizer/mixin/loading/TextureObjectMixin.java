package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.ParallelRecordFallbackException;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureBinding;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureFastState;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResidency;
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
public abstract class TextureObjectMixin implements TextureFastState {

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
            if (BridgeSupport.isRecordingSecondarySlice()) {
                throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
            }
            TextureResidency.ensureColorsResolved((com.fs.graphics.TextureObject) (Object) this);
        }
    }

    @Inject(method = "getUpperHalfColor", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureUpperHalfColor(final CallbackInfoReturnable<Color> cir) {
        if (this.upperHalfColor == null) {
            if (BridgeSupport.isRecordingSecondarySlice()) {
                throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
            }
            TextureResidency.ensureColorsResolved((com.fs.graphics.TextureObject) (Object) this);
        }
    }

    @Inject(method = "getLowerHalfColor", at = @At("HEAD"), remap = false)
    private void ssoptimizer$ensureLowerHalfColor(final CallbackInfoReturnable<Color> cir) {
        if (this.lowerHalfColor == null) {
            if (BridgeSupport.isRecordingSecondarySlice()) {
                throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
            }
            TextureResidency.ensureColorsResolved((com.fs.graphics.TextureObject) (Object) this);
        }
    }
}
