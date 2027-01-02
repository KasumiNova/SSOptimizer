package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureBinding;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureFastState;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResidency;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureTrackState;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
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
    private @Nullable Color averageColor;

    @Shadow(remap = false)
    private @Nullable Color upperHalfColor;

    @Shadow(remap = false)
    private @Nullable Color lowerHalfColor;

    @Unique
    private transient volatile @Nullable TextureTrackState ssoptimizer$trackState = new TextureTrackState();

    @Unique
    private TextureTrackState ssoptimizer$ensureTrackState() {
        TextureTrackState state = this.ssoptimizer$trackState;
        if (state == null) {
            synchronized (this) {
                state = this.ssoptimizer$trackState;
                if (state == null) {
                    state = new TextureTrackState();
                    this.ssoptimizer$trackState = state;
                }
            }
        }
        return state;
    }

    @Override
    public long ssoptimizer$getFastReadyContextGen() {
        final TextureTrackState state = this.ssoptimizer$trackState;
        return state != null ? state.fastReadyContextGen : Long.MIN_VALUE;
    }

    @Override
    public void ssoptimizer$setFastReadyContextGen(final long generation) {
        ssoptimizer$ensureTrackState().fastReadyContextGen = generation;
    }

    @Override
    public @Nullable String ssoptimizer$getFastTrackedPath() {
        final TextureTrackState state = this.ssoptimizer$trackState;
        return state != null ? state.fastTrackedPath : null;
    }

    @Override
    public void ssoptimizer$setFastTrackedPath(final @Nullable String path) {
        ssoptimizer$ensureTrackState().fastTrackedPath = path;
    }

    @Override
    public int ssoptimizer$peekResidentTextureId(final long expectedContextGen) {
        if (expectedContextGen <= 0L) {
            return 0;
        }
        final int id = this.textureId;
        final TextureTrackState state = this.ssoptimizer$trackState;
        return (id > 0 && state != null && state.fastReadyContextGen == expectedContextGen) ? id : 0;
    }

    @Override
    public @Nullable Color ssoptimizer$peekAverageColor() {
        return this.averageColor;
    }

    @Override
    public @Nullable Color ssoptimizer$peekUpperHalfColor() {
        return this.upperHalfColor;
    }

    @Overwrite(remap = false)
    public void bind() {
        TextureBinding.bindTexture((com.fs.graphics.TextureObject) (Object) this, bindTarget);
    }

    @Overwrite(remap = false)
    public int getTextureId() {
        final int id = textureId;
        final TextureTrackState state = this.ssoptimizer$trackState;
        if (id > 0
                && state != null
                && state.fastReadyContextGen == TextureBinding.fastReadyGeneration()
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
