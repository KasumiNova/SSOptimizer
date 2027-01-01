package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;

import java.nio.IntBuffer;

public final class GL20 extends GL20Gen {
    private GL20() {
    }

    public static void glShaderSource(int shader, CharSequence source) {
        String snapshot = source.toString();
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glShaderSource(shader, snapshot));
    }

    public static void glShaderSource(int shader, CharSequence[] sources) {
        String[] snapshot = new String[sources.length];
        for (int i = 0; i < sources.length; i++) {
            snapshot[i] = sources[i].toString();
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glShaderSource(shader, snapshot));
    }

    public static void glUseProgram(int program) {
        if (program > 0) {
            BridgeSupport.onSharedProgramCreated(program);
        }
        BridgeSupport.simulatedState().onUseProgram(program, BridgeSupport::onSharedProgramDeleted);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL20.glUseProgram(program);
            BridgeSupport.onExecutedUseProgram(program);
        });
    }

    public static void glUniform1i(int location, int v0) {
        if (location == -1) {
            return;
        }
        if (BridgeSupport.tryStreamUniform1i(location, v0)) {
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glUniform1i(location, v0));
    }

    public static void glUniform1f(int location, float v0) {
        if (location == -1) {
            return;
        }
        if (BridgeSupport.tryStreamUniform1f(location, v0)) {
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glUniform1f(location, v0));
    }

    public static void glUniform2f(int location, float v0, float v1) {
        if (location == -1) {
            return;
        }
        if (BridgeSupport.tryStreamUniform2f(location, v0, v1)) {
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glUniform2f(location, v0, v1));
    }

    public static void glUniform3f(int location, float v0, float v1, float v2) {
        if (location == -1) {
            return;
        }
        if (BridgeSupport.tryStreamUniform3f(location, v0, v1, v2)) {
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glUniform3f(location, v0, v1, v2));
    }

    public static void glUniform4f(int location, float v0, float v1, float v2, float v3) {
        if (location == -1) {
            return;
        }
        if (BridgeSupport.tryStreamUniform4f(location, v0, v1, v2, v3)) {
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glUniform4f(location, v0, v1, v2, v3));
    }

    public static int glGetShaderi(int shader, int pname) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL20.glGetShaderi(shader, pname));
    }

    public static int glGetProgrami(int program, int pname) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL20.glGetProgrami(program, pname));
    }

    public static String glGetShaderInfoLog(int shader, int maxLength) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL20.glGetShaderInfoLog(shader, maxLength));
    }

    public static String glGetProgramInfoLog(int program, int maxLength) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL20.glGetProgramInfoLog(program, maxLength));
    }

    public static int glCreateProgram() {
        final int program = GL20Gen.glCreateProgram();
        BridgeSupport.simulatedState().onCreateProgram(program);
        BridgeSupport.onSharedProgramCreated(program);
        return program;
    }

    public static void glDeleteProgram(int program) {
        final SimulatedGlState sim = BridgeSupport.simulatedState();
        sim.onDeleteProgram(program);
        if (!sim.isProgram(program)) {
            BridgeSupport.onSharedProgramDeleted(program);
        }
        GL20Gen.glDeleteProgram(program);
    }

    public static void glDrawBuffers(int buffer) {
        BridgeSupport.simulatedState().onDrawBuffer(buffer);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glDrawBuffers(buffer));
    }

    public static void glDrawBuffers(IntBuffer buffers) {
        if (buffers.remaining() >= 1) {
            BridgeSupport.simulatedState().onDrawBuffers(buffers.get(buffers.position()));
        }
        BridgeSupport.enqueueSnapshot(buffers, snapshot ->
                org.lwjgl.opengl.GL20.glDrawBuffers(snapshot.asIntBuffer()));
    }

    public static void glGetAttachedShaders(int program, IntBuffer count, IntBuffer shaders) {
        BridgeSupport.blockingWaitResource(() ->
                org.lwjgl.opengl.GL20.glGetAttachedShaders(program, count, shaders));
    }

    public static void glBindAttribLocation(int program, int index, CharSequence name) {
        String nameStr = name.toString();
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL20.glBindAttribLocation(program, index, nameStr));
    }

    public static int glGetAttribLocation(int program, CharSequence name) {
        String nameStr = name.toString();
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL20.glGetAttribLocation(program, nameStr));
    }

    public static boolean glIsProgram(int program) {
        return BridgeSupport.queryIsProgram(program);
    }

    public static void glStencilFuncSeparate(int face, int func, int ref, int mask) {
        BridgeSupport.simulatedState().onStencilFuncSeparate(face, func, ref, mask);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL20.glStencilFuncSeparate(face, func, ref, mask);
            BridgeSupport.onExecutedStencilFuncSeparate(face, func, ref, mask);
        });
    }

    public static void glStencilMaskSeparate(int face, int mask) {
        BridgeSupport.simulatedState().onStencilMaskSeparate(face, mask);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL20.glStencilMaskSeparate(face, mask);
            BridgeSupport.onExecutedStencilMaskSeparate(face, mask);
        });
    }

    public static void glStencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        BridgeSupport.simulatedState().onStencilOpSeparate(face, sfail, dpfail, dppass);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL20.glStencilOpSeparate(face, sfail, dpfail, dppass);
            BridgeSupport.onExecutedStencilOpSeparate(face, sfail, dpfail, dppass);
        });
    }
}
