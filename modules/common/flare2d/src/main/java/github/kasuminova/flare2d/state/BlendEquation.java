package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL14;

/**
 * 声明式混合方程。
 */
@ExperimentalFlareApi
public enum BlendEquation {

    ADD(GL14.GL_FUNC_ADD),
    SUBTRACT(GL14.GL_FUNC_SUBTRACT),
    REVERSE_SUBTRACT(GL14.GL_FUNC_REVERSE_SUBTRACT),
    INHERIT(BlendMode.INHERIT_EQUATION);

    private final int glEquation;

    BlendEquation(final int glEquation) {
        this.glEquation = glEquation;
    }

    public int glEquation() {
        return glEquation;
    }

}
