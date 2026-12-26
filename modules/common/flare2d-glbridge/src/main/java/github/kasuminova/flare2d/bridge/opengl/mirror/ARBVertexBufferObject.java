package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.ParallelRecordFallbackException;

import java.nio.IntBuffer;

public final class ARBVertexBufferObject extends ARBVertexBufferObjectGen {
    private ARBVertexBufferObject() {
    }

    public static int glGenBuffersARB() {
        return BridgeSupport.acquireBufferId();
    }

    public static void glDeleteBuffersARB(IntBuffer buffers) {
        if (BridgeSupport.isRecordingSecondarySlice()) {
            throw ParallelRecordFallbackException.RESOURCE_DELETE;
        }
        for (int i = buffers.position(), lim = buffers.limit(); i < lim; i++) {
            final int id = buffers.get(i);
            BridgeSupport.simulatedState().onDeleteBuffer(id);
            if (BridgeSupport.pointerState().arrayBufferBinding() == id) {
                BridgeSupport.pointerState().setArrayBufferBinding(0);
            }
        }
        final String recordThread = Thread.currentThread().getName();
        BridgeSupport.enqueueSnapshot(buffers, snapshot -> {
            final IntBuffer view = snapshot.asIntBuffer();
            final int count = view.remaining();
            org.lwjgl.opengl.ARBVertexBufferObject.glDeleteBuffersARB(view);
            for (int i = 0; i < count; i++) {
                final int id = view.get(i);
                if (BridgeSupport.executedArrayBufferBinding() == id) {
                    BridgeSupport.executedArrayBufferBinding(
                            0, "ARBVertexBufferObject.glDeleteBuffersARB", recordThread);
                }
                BridgeSupport.onExecutedDeleteBuffer(id);
            }
        });
    }
}
