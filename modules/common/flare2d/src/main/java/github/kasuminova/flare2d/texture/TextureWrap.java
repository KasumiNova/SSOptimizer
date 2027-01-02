package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * 2D 纹理坐标环绕模式。
 */
@ExperimentalFlareApi
public enum TextureWrap {

    CLAMP_TO_EDGE(GL12.GL_CLAMP_TO_EDGE),
    REPEAT(GL11.GL_REPEAT);

    private final int glWrap;

    TextureWrap(final int glWrap) {
        this.glWrap = glWrap;
    }

    public int glWrap() {
        return glWrap;
    }

}
