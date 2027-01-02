package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * 模板或深度测试比较函数。
 */
@ExperimentalFlareApi
public enum CompareFunc {

    NEVER(GL11.GL_NEVER),
    LESS(GL11.GL_LESS),
    EQUAL(GL11.GL_EQUAL),
    LEQUAL(GL11.GL_LEQUAL),
    GREATER(GL11.GL_GREATER),
    NOTEQUAL(GL11.GL_NOTEQUAL),
    GEQUAL(GL11.GL_GEQUAL),
    ALWAYS(GL11.GL_ALWAYS);

    private final int glFunc;

    CompareFunc(final int glFunc) {
        this.glFunc = glFunc;
    }

    public int glFunc() {
        return glFunc;
    }

}
