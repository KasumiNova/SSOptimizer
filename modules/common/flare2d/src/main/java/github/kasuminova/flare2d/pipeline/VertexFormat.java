package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * 顶点或实例属性的元素数据类型。
 */
@ExperimentalFlareApi
public enum VertexFormat {

    FLOAT(GL11.GL_FLOAT, Float.BYTES),
    UNSIGNED_BYTE(GL11.GL_UNSIGNED_BYTE, Byte.BYTES),
    UNSIGNED_SHORT(GL11.GL_UNSIGNED_SHORT, Short.BYTES),
    UNSIGNED_INT(GL11.GL_UNSIGNED_INT, Integer.BYTES);

    private final int glType;
    private final int byteSize;

    VertexFormat(final int glType, final int byteSize) {
        this.glType = glType;
        this.byteSize = byteSize;
    }

    public int glType() {
        return glType;
    }

    public int byteSize() {
        return byteSize;
    }

}
