package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * 模板测试动作。
 */
@ExperimentalFlareApi
public enum StencilOp {

    KEEP(GL11.GL_KEEP),
    ZERO(GL11.GL_ZERO),
    REPLACE(GL11.GL_REPLACE),
    INCR(GL11.GL_INCR),
    DECR(GL11.GL_DECR),
    INVERT(GL11.GL_INVERT);

    private final int glOp;

    StencilOp(final int glOp) {
        this.glOp = glOp;
    }

    public int glOp() {
        return glOp;
    }

}
