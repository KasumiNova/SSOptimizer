package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.batch.DrawCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

public final class GL12 extends GL12Gen {

    private GL12() {
    }

    public static void glTexImage3D(int target, int level, int internalFormat,
                                    int width, int height, int depth,
                                    int border, int format, int type, @Nullable ByteBuffer pixels) {
        if (pixels == null) {
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL12.glTexImage3D(target, level,
                    internalFormat, width, height, depth, border, format, type, (ByteBuffer) null));
        } else {
            BridgeSupport.enqueueSnapshot(pixels, snapshot -> org.lwjgl.opengl.GL12.glTexImage3D(target, level, internalFormat,
                    width, height, depth, border, format, type, snapshot));
        }
    }

    public static void glDrawRangeElements(int mode, int start, int end, ByteBuffer indices) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawRangeElementsSnapshot(mode, start, end, BridgeSupport.pool().snapshot(indices),
                DrawCommand.VIEW_BYTE, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawRangeElements(int mode, int start, int end, IntBuffer indices) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawRangeElementsSnapshot(mode, start, end, BridgeSupport.pool().snapshot(indices),
                DrawCommand.VIEW_INT, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawRangeElements(int mode, int start, int end, ShortBuffer indices) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawRangeElementsSnapshot(mode, start, end, BridgeSupport.pool().snapshot(indices),
                DrawCommand.VIEW_SHORT, BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

    public static void glDrawRangeElements(int mode, int start, int end, int count, int type, long offset) {
        DrawCommand command = BridgeSupport.acquireDrawCommand();
        command.setDrawRangeElementsOffset(mode, start, end, count, type, offset,
                BridgeSupport.pointerState().capture());
        BridgeSupport.enqueue(command);
    }

}
