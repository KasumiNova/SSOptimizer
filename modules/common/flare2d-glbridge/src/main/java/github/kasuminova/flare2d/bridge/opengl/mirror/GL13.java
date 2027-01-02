package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public final class GL13 extends GL13Gen {

    private GL13() {
    }

    public static void glActiveTexture(int texture) {
        BridgeSupport.simulatedState().onActiveTexture(texture);
        BridgeSupport.enqueueActiveTexture(texture, () -> {
            org.lwjgl.opengl.GL13.glActiveTexture(texture);
            BridgeSupport.onExecutedActiveTexture(texture);
        });
    }

    public static void glClientActiveTexture(int texture) {
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL13.glClientActiveTexture(texture);
            BridgeSupport.onExecutedClientActiveTexture(texture);
        });
    }

    public static void glMultiTexCoord1f(int target, float s) {
        BridgeSupport.enqueueMultiTexCoord1f(target, s);
    }

    public static void glMultiTexCoord2f(int target, float s, float t) {
        BridgeSupport.enqueueMultiTexCoord2f(target, s, t);
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glCompressedTexImage2D 的 data 参数标注 @Nullable，需保留原版传 null 的兼容语义。
    public static void glCompressedTexImage2D(int target, int level, int internalformat, int width, int height,
                                              int border, @Nullable ByteBuffer data) {
        BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
        if (data == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL13.glCompressedTexImage2D(
                    target, level, internalformat, width, height, border, (ByteBuffer) null));
        } else {
            BridgeSupport.enqueueSnapshot(data, snapshot -> org.lwjgl.opengl.GL13.glCompressedTexImage2D(
                    target, level, internalformat, width, height, border, snapshot));
        }
    }

    public static void glCompressedTexImage2D(int target, int level, int internalformat, int width, int height,
                                              int border, int imageSize, long dataOffset) {
        BridgeSupport.simulatedState().onTexImage2D(target, level, internalformat, width, height);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL13.glCompressedTexImage2D(
                target, level, internalformat, width, height, border, imageSize, dataOffset));
    }

    public static void glGetCompressedTexImage(int target, int level, ByteBuffer data) {
        BridgeSupport.blockingWait(() -> org.lwjgl.opengl.GL13.glGetCompressedTexImage(target, level, data));
    }

    public static void glGetCompressedTexImage(int target, int level, long dataOffset) {
        BridgeSupport.blockingWait(() -> org.lwjgl.opengl.GL13.glGetCompressedTexImage(target, level, dataOffset));
    }

}
