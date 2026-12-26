package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

import java.nio.LongBuffer;

public final class ARBBindlessTexture extends ARBBindlessTextureGen {
    private ARBBindlessTexture() {
    }

    public static long glGetTextureHandleARB(int texture) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.ARBBindlessTexture.glGetTextureHandleARB(texture));
    }

    public static long glGetImageHandleARB(int texture, int level, boolean layered, int layer, int format) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.ARBBindlessTexture
                .glGetImageHandleARB(texture, level, layered, layer, format));
    }

    public static boolean glIsTextureHandleResidentARB(long handle) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.ARBBindlessTexture.glIsTextureHandleResidentARB(handle));
    }

    public static boolean glIsImageHandleResidentARB(long handle) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.ARBBindlessTexture.glIsImageHandleResidentARB(handle));
    }

    public static void glProgramUniformHandleuARB(int program, int location, LongBuffer values) {
        BridgeSupport.enqueueSnapshot(values, snapshot ->
                org.lwjgl.opengl.ARBBindlessTexture.glProgramUniformHandleuARB(
                        program, location, snapshot.asLongBuffer()));
    }
}
