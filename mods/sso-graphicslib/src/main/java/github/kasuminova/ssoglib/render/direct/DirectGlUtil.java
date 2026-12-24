package github.kasuminova.ssoglib.render.direct;

import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

final class DirectGlUtil {
    private static final int INFO_LOG_MAX_LEN = 2048;

    private DirectGlUtil() {
    }

    static int compileAndLinkProgram(Logger logger, String vertSrc, String fragSrc,
                                     String label, String... fragOutputs) {
        int vert = compileShader(logger, GL20.GL_VERTEX_SHADER, vertSrc, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(logger, GL20.GL_FRAGMENT_SHADER, fragSrc, label + "_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vert);
        GL20.glAttachShader(program, frag);
        if (fragOutputs != null) {
            for (int i = 0; i < fragOutputs.length; i++) {
                String outName = fragOutputs[i];
                if (outName != null && !outName.isEmpty()) {
                    GL30.glBindFragDataLocation(program, i, outName);
                }
            }
        }
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            logger.error("[SSO-GraphicsLib] 着色器程序链接失败 (" + label + "): "
                    + GL20.glGetProgramInfoLog(program, INFO_LOG_MAX_LEN));
            GL20.glDeleteProgram(program);
            return 0;
        }
        return program;
    }

    static int compileShader(Logger logger, int type, String source, String label) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            logger.error("[SSO-GraphicsLib] 着色器编译失败 (" + label + "): "
                    + GL20.glGetShaderInfoLog(shader, INFO_LOG_MAX_LEN));
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }
}
