package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator;
import github.kasuminova.flare2d.bridge.opengl.memory.RealMappingRegistry;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

public final class GL15 extends GL15Gen {

    private GL15() {
    }

    public static void glBindBuffer(int target, int buffer) {
        BufferMapEmulator.onBindBuffer(target, buffer);
        BridgeSupport.simulatedState().onBindBuffer(target, buffer);
        final String recordThread;
        if (target == org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER) {
            BridgeSupport.pointerState().setArrayBufferBinding(buffer);
            recordThread = Thread.currentThread().getName();
        } else {
            recordThread = "";
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL15.glBindBuffer(target, buffer);
            if (target == org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER) {
                BridgeSupport.executedArrayBufferBinding(buffer, "GL15", recordThread);
            } else if (target == org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER) {
                BridgeSupport.onExecutedBindElementArrayBuffer(buffer);
            } else if (target == org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER
                    || target == org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER) {
                BridgeSupport.onExecutedBindGenericBuffer(target, buffer);
            }
        });
    }

    public static int glGenBuffers() {
        return BridgeSupport.acquireBufferId();
    }

    public static void glGenBuffers(IntBuffer buffers) {
        BridgeSupport.acquireBufferIds(buffers, buffers.position(), buffers.remaining());
    }

    public static void glBufferData(int target, long size, int usage) {
        BufferMapEmulator.onBufferData(target, size);
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL15.glBufferData(target, size, usage));
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glBufferData 的 Buffer 参数标注 @Nullable，需保留原版传 null 的兼容语义。
    public static void glBufferData(int target, @Nullable ByteBuffer data, int usage) {
        if (data == null) {
            BufferMapEmulator.onBufferData(target, 0L);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL15.glBufferData(target, (ByteBuffer) null, usage));
        } else {
            BufferMapEmulator.onBufferData(target, data.remaining());
            BridgeSupport.enqueueSnapshot(data, snapshot -> org.lwjgl.opengl.GL15.glBufferData(target, snapshot, usage));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glBufferData 的 Buffer 参数标注 @Nullable，需保留原版传 null 的兼容语义。
    public static void glBufferData(int target, @Nullable DoubleBuffer data, int usage) {
        if (data == null) {
            BufferMapEmulator.onBufferData(target, 0L);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL15.glBufferData(target, (DoubleBuffer) null, usage));
        } else {
            BufferMapEmulator.onBufferData(target, (long) data.remaining() << 3);
            BridgeSupport.enqueueSnapshot(data, snapshot -> org.lwjgl.opengl.GL15.glBufferData(target, snapshot.asDoubleBuffer(), usage));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glBufferData 的 Buffer 参数标注 @Nullable，需保留原版传 null 的兼容语义。
    public static void glBufferData(int target, @Nullable FloatBuffer data, int usage) {
        if (data == null) {
            BufferMapEmulator.onBufferData(target, 0L);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL15.glBufferData(target, (FloatBuffer) null, usage));
        } else {
            BufferMapEmulator.onBufferData(target, (long) data.remaining() << 2);
            BridgeSupport.enqueueSnapshot(data, snapshot -> org.lwjgl.opengl.GL15.glBufferData(target, snapshot.asFloatBuffer(), usage));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glBufferData 的 Buffer 参数标注 @Nullable，需保留原版传 null 的兼容语义。
    public static void glBufferData(int target, @Nullable IntBuffer data, int usage) {
        if (data == null) {
            BufferMapEmulator.onBufferData(target, 0L);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL15.glBufferData(target, (IntBuffer) null, usage));
        } else {
            BufferMapEmulator.onBufferData(target, (long) data.remaining() << 2);
            BridgeSupport.enqueueSnapshot(data, snapshot -> org.lwjgl.opengl.GL15.glBufferData(target, snapshot.asIntBuffer(), usage));
        }
    }

    @SuppressWarnings("NullAway") // LWJGL 3 签名未对 glBufferData 的 Buffer 参数标注 @Nullable，需保留原版传 null 的兼容语义。
    public static void glBufferData(int target, @Nullable ShortBuffer data, int usage) {
        if (data == null) {
            BufferMapEmulator.onBufferData(target, 0L);
            BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL15.glBufferData(target, (ShortBuffer) null, usage));
        } else {
            BufferMapEmulator.onBufferData(target, (long) data.remaining() << 1);
            BridgeSupport.enqueueSnapshot(data, snapshot -> org.lwjgl.opengl.GL15.glBufferData(target, snapshot.asShortBuffer(), usage));
        }
    }

    public static void glDeleteBuffers(int buffer) {
        BufferMapEmulator.onDeleteBuffer(buffer);
        BridgeSupport.simulatedState().onDeleteBuffer(buffer);
        BridgeSupport.pointerState().onDeleteBuffer(buffer);
        final String recordThread = Thread.currentThread().getName();
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL15.glDeleteBuffers(buffer);
            if (BridgeSupport.executedArrayBufferBinding() == buffer) {
                BridgeSupport.executedArrayBufferBinding(0, "GL15.glDeleteBuffers", recordThread);
            }
            BridgeSupport.onExecutedDeleteBuffer(buffer);
        });
    }

    public static void glDeleteBuffers(IntBuffer buffers) {
        for (int i = buffers.position(), lim = buffers.limit(); i < lim; i++) {
            final int id = buffers.get(i);
            BufferMapEmulator.onDeleteBuffer(id);
            BridgeSupport.simulatedState().onDeleteBuffer(id);
            BridgeSupport.pointerState().onDeleteBuffer(id);
        }
        final String recordThread = Thread.currentThread().getName();
        BridgeSupport.enqueueSnapshot(buffers, snapshot -> {
            final IntBuffer view = snapshot.asIntBuffer();
            final int count = view.remaining();
            org.lwjgl.opengl.GL15.glDeleteBuffers(view);
            for (int i = 0; i < count; i++) {
                final int id = view.get(i);
                if (BridgeSupport.executedArrayBufferBinding() == id) {
                    BridgeSupport.executedArrayBufferBinding(0, "GL15.glDeleteBuffers", recordThread);
                }
                BridgeSupport.onExecutedDeleteBuffer(id);
            }
        });
    }

    /**
     * 仿真映射在此快照上传；真实映射先失效令牌再阻塞解除，防止延迟写入访问已释放内存。
     */
    public static boolean glUnmapBuffer(int target) {
        BufferMapEmulator.PendingUpload upload = BufferMapEmulator.pollEmulatedUnmap(target);
        if (upload != null) {
            BufferMapEmulator.enqueueUpload(upload);
            return true;
        }
        RealMappingRegistry.invalidateBuffer(BufferMapEmulator.boundBufferForCurrentThread(target));
        return BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL15.glUnmapBuffer(target));
    }

    public static void glGetBufferSubData(int target, long offset, ByteBuffer data) {
        BridgeSupport.blockingWait(() -> org.lwjgl.opengl.GL15.glGetBufferSubData(target, offset, data));
    }

    public static void glGetBufferSubData(int target, long offset, DoubleBuffer data) {
        BridgeSupport.blockingWait(() -> org.lwjgl.opengl.GL15.glGetBufferSubData(target, offset, data));
    }

    public static void glGetBufferSubData(int target, long offset, FloatBuffer data) {
        BridgeSupport.blockingWait(() -> org.lwjgl.opengl.GL15.glGetBufferSubData(target, offset, data));
    }

    public static void glGetBufferSubData(int target, long offset, IntBuffer data) {
        BridgeSupport.blockingWait(() -> org.lwjgl.opengl.GL15.glGetBufferSubData(target, offset, data));
    }

}
