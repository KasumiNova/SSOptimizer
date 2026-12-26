package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

import java.nio.LongBuffer;

public final class NVBindlessTexture extends NVBindlessTextureGen {
    private NVBindlessTexture() {
    }

    public static long glGetTextureHandleNV(int texture) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.NVBindlessTexture.glGetTextureHandleNV(texture));
    }

    public static long glGetImageHandleNV(int texture, int level, boolean layered, int layer, int format) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.NVBindlessTexture
                .glGetImageHandleNV(texture, level, layered, layer, format));
    }

    public static boolean glIsTextureHandleResidentNV(long handle) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.NVBindlessTexture.glIsTextureHandleResidentNV(handle));
    }

    public static boolean glIsImageHandleResidentNV(long handle) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.NVBindlessTexture.glIsImageHandleResidentNV(handle));
    }

    public static void glProgramUniformHandleuNV(int program, int location, LongBuffer values) {
        BridgeSupport.enqueueSnapshot(values, snapshot ->
                org.lwjgl.opengl.NVBindlessTexture.glProgramUniformHandleuNV(
                        program, location, snapshot.asLongBuffer()));
    }
}
