package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * 2D 纹理采样过滤模式。
 */
@ExperimentalFlareApi
public enum TextureFilter {

    NEAREST(GL11.GL_NEAREST),
    LINEAR(GL11.GL_LINEAR),
    LINEAR_MIPMAP_LINEAR(GL11.GL_LINEAR_MIPMAP_LINEAR);

    private final int glFilter;

    TextureFilter(final int glFilter) {
        this.glFilter = glFilter;
    }

    public int glFilter() {
        return glFilter;
    }

}
