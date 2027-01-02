package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * 未压缩 2D 纹理的像素存储格式。
 */
@ExperimentalFlareApi
public enum PixelFormat {

    RGBA8(GL11.GL_RGBA, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE),
    RGB8(GL11.GL_RGB, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE);

    private final int glInternalFormat;
    private final int glFormat;
    private final int glType;

    PixelFormat(final int glInternalFormat, final int glFormat, final int glType) {
        this.glInternalFormat = glInternalFormat;
        this.glFormat = glFormat;
        this.glType = glType;
    }

    public int glInternalFormat() {
        return glInternalFormat;
    }

    public int glFormat() {
        return glFormat;
    }

    public int glType() {
        return glType;
    }

}
