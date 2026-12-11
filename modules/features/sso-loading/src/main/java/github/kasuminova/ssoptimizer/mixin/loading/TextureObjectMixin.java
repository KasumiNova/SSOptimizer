package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.texture.residency.LazyTextureManager;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureFastState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(targets = GameClassNames.TEXTURE_OBJECT_DOTTED)
public abstract class TextureObjectMixin implements TextureFastState {

    @Shadow(remap = false, aliases = "bindTarget")
    private int ssoptimizer$bindTarget;

    @Shadow(remap = false, aliases = "textureId")
    private int ssoptimizer$textureId;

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
        LazyTextureManager.bindTexture((com.fs.graphics.TextureObject) (Object) this, ssoptimizer$bindTarget);
    }

    @Overwrite(remap = false)
    public int getTextureId() {
        final int id = ssoptimizer$textureId;
        if (id > 0
                && ssoptimizer$fastReadyContextGen == LazyTextureManager.fastReadyContextGeneration()
                && LazyTextureManager.canUseGetTextureIdFastPath()) {
            return id;
        }
        return LazyTextureManager.getTextureId(
                (com.fs.graphics.TextureObject) (Object) this, ssoptimizer$bindTarget, id);
    }
}
