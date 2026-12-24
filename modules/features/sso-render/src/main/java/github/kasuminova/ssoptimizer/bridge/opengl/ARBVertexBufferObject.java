package github.kasuminova.ssoptimizer.bridge.opengl;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;

import java.nio.IntBuffer;

public final class ARBVertexBufferObject extends ARBVertexBufferObjectGen {
    private ARBVertexBufferObject() {
    }

    public static int glGenBuffersARB() {
        return BridgeSupport.acquireBufferId();
    }

    public static void glDeleteBuffersARB(IntBuffer buffers) {
        for (int i = buffers.position(), lim = buffers.limit(); i < lim; i++) {
            if (BridgeSupport.pointerState().arrayBufferBinding() == buffers.get(i)) {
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
