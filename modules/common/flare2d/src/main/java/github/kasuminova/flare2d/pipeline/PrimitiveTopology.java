package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * 声明式图元拓扑类型，替代业务模块对 OpenGL 图元常量的直接引用。
 */
@ExperimentalFlareApi
public enum PrimitiveTopology {

    TRIANGLES(GL11.GL_TRIANGLES),
    TRIANGLE_STRIP(GL11.GL_TRIANGLE_STRIP),
    TRIANGLE_FAN(GL11.GL_TRIANGLE_FAN),
    LINES(GL11.GL_LINES),
    LINE_STRIP(GL11.GL_LINE_STRIP),
    LINE_LOOP(GL11.GL_LINE_LOOP),
    QUADS(GL11.GL_QUADS);

    private final int glMode;

    PrimitiveTopology(final int glMode) {
        this.glMode = glMode;
    }

    public int glMode() {
        return glMode;
    }

}
