package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.SpriteBatch;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMixinTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * 允许 BatchQuad 在脱离 VBO SpriteBatch（batch == null）时安全维护脏标志。
 */
@Mixin(targets = DecalMixinTargets.BATCH_QUAD_DOTTED)
public abstract class BatchQuadMixin {

    @Shadow(remap = false)
    private SpriteBatch batch;

    @Shadow(remap = false)
    private boolean verticesDirty;

    @Shadow(remap = false)
    private boolean colorsDirty;

    @Shadow(remap = false)
    private boolean uvsDirty;

    @Overwrite(remap = false)
    public void setDirtyFlags(final boolean vertices, final boolean colors, final boolean uvs) {
        this.verticesDirty = vertices;
        this.colorsDirty = colors;
        this.uvsDirty = uvs;
        if (this.batch != null) {
            this.batch.addPendingQuad((SpriteBatch.BatchQuad) (Object) this);
        }
    }

    @Overwrite(remap = false)
    public void setUvsDirty(final boolean dirty) {
        this.uvsDirty = dirty;
        if (this.batch != null) {
            this.batch.addPendingQuad((SpriteBatch.BatchQuad) (Object) this);
        }
    }

    @Overwrite(remap = false)
    public void setVerticesDirty(final boolean dirty) {
        this.verticesDirty = dirty;
        if (this.batch != null) {
            this.batch.addPendingQuad((SpriteBatch.BatchQuad) (Object) this);
        }
    }

    @Overwrite(remap = false)
    public void setColorsDirty(final boolean dirty) {
        this.colorsDirty = dirty;
        if (this.batch != null) {
            this.batch.addPendingQuad((SpriteBatch.BatchQuad) (Object) this);
        }
    }

}
