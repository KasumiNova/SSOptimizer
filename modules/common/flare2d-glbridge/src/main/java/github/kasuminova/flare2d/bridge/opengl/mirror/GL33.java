package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GetBufferFill;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

public final class GL33 extends GL33Gen {
    private GL33() {
    }

    public static void glBindFragDataLocationIndexed(int program, int colorNumber, int index, CharSequence name) {
        String snapshot = name.toString();
        BridgeSupport.enqueue(() ->
                org.lwjgl.opengl.GL33.glBindFragDataLocationIndexed(program, colorNumber, index, snapshot));
    }

    public static int glGetFragDataIndex(int program, ByteBuffer name) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL33.glGetFragDataIndex(program, name));
    }

    public static int glGetFragDataIndex(int program, CharSequence name) {
        String snapshot = name.toString();
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL33.glGetFragDataIndex(program, snapshot));
    }

    public static void glGetSamplerParameter(int sampler, int pname, IntBuffer params) {
        BridgeSupport.blockingWaitResource(() -> GetBufferFill.fillInts(params, 4,
                buf -> org.lwjgl.opengl.GL33.glGetSamplerParameter(sampler, pname, buf)));
    }

    public static void glGetSamplerParameter(int sampler, int pname, FloatBuffer params) {
        BridgeSupport.blockingWaitResource(() -> GetBufferFill.fillFloats(params, 4,
                buf -> org.lwjgl.opengl.GL33.glGetSamplerParameter(sampler, pname, buf)));
    }

    public static void glGetSamplerParameterI(int sampler, int pname, IntBuffer params) {
        BridgeSupport.blockingWaitResource(() -> GetBufferFill.fillInts(params, 4,
                buf -> org.lwjgl.opengl.GL33.glGetSamplerParameterI(sampler, pname, buf)));
    }

    public static void glGetSamplerParameterIu(int sampler, int pname, IntBuffer params) {
        BridgeSupport.blockingWaitResource(() -> GetBufferFill.fillInts(params, 4,
                buf -> org.lwjgl.opengl.GL33.glGetSamplerParameterIu(sampler, pname, buf)));
    }

    public static void glGetQueryObject(int id, int pname, LongBuffer params) {
        BridgeSupport.blockingWaitResource(() -> org.lwjgl.opengl.GL33.glGetQueryObject(id, pname, params));
    }

    public static void glGetQueryObjectu(int id, int pname, LongBuffer params) {
        BridgeSupport.blockingWaitResource(() -> org.lwjgl.opengl.GL33.glGetQueryObjectu(id, pname, params));
    }
}
