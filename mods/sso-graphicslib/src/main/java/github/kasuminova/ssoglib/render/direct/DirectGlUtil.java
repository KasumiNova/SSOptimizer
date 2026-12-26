package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.flare2d.backend.GlBackend;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL20;

import java.util.Arrays;
import java.util.List;

final class DirectGlUtil {
    private DirectGlUtil() {
    }

    static int compileAndLinkProgram(Logger logger, String vertSrc, String fragSrc,
                                     String label, String... fragOutputs) {
        GlBackend backend = GlBackend.lwjgl3();
        int vert = compileShader(logger, GL20.GL_VERTEX_SHADER, vertSrc, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(logger, GL20.GL_FRAGMENT_SHADER, fragSrc, label + "_FRAG");
        if (frag == 0) {
            backend.deleteShader(vert);
            return 0;
        }
        List<String> outputs = (fragOutputs == null || fragOutputs.length == 0)
                ? List.of()
                : Arrays.asList(fragOutputs);
        try {
            return backend.linkProgram(vert, frag, outputs);
        } catch (RuntimeException | Error failure) {
            logger.error("[SSO-GraphicsLib] 着色器程序链接失败 (" + label + "): " + failure.getMessage(), failure);
            return 0;
        } finally {
            backend.deleteShader(vert);
            backend.deleteShader(frag);
        }
    }

    static int compileShader(Logger logger, int type, String source, String label) {
        try {
            return GlBackend.lwjgl3().compileShader(type, source);
        } catch (RuntimeException | Error failure) {
            logger.error("[SSO-GraphicsLib] 着色器编译失败 (" + label + "): " + failure.getMessage(), failure);
            return 0;
        }
    }
}
