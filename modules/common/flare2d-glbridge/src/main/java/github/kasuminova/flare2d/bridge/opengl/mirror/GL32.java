package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.ParallelRecordFallbackException;
import github.kasuminova.flare2d.bridge.opengl.queue.FrameFence;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.queue.SignalFenceCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.WaitFenceCommand;

public final class GL32 extends GL32Gen {
    private GL32() {
    }

    private static final long AUX_WAIT_ATTACH_TIMEOUT_NANOS = 200_000_000L;
    private static volatile boolean auxWaitWithoutRealWarned;

    /** 真实 sync 在信号序列点附着并刷新命令流，立即提交当前帧以便共享上下文 aux 线程等待；帧失败时队列仍完成 fence。 */
    public static GLSync glFenceSync(int condition, int flags) {
        if (BridgeSupport.isRecordingSecondarySlice()) {
            throw ParallelRecordFallbackException.BLOCKING_GL_CALL;
        }
        if (BridgeSupport.recordingContext().auxNative) {
            final Object real = BridgeSupport.callWithSharedContextLock(() -> {
                final Object created = BridgeSupport.syncOps().fenceSync(condition, flags);
                BridgeSupport.syncOps().flush();
                return created;
            });
            FrameFence fence = new FrameFence();
            fence.signal();
            return new GLSync(fence, real);
        }
        FrameFence fence = new FrameFence();
        GLSync handle = new GLSync(fence);
        RenderQueue queue = BridgeSupport.queue();
        BridgeSupport.flushVertexStream();
        queue.currentFrame().addFence(fence);
        queue.submit(new SignalFenceCommand(fence, () -> {
            Object real = BridgeSupport.syncOps().fenceSync(condition, flags);
            if (handle.isDeleted()) {
                handle.attachReal(real);
                BridgeSupport.syncOps().deleteSync(real);
                return;
            }
            // 按 OpenGL 3.2 规范在跨上下文共享前刷新产生端命令流，确保服务端 glWaitSync 立即可见。
            BridgeSupport.syncOps().flush();
            handle.attachReal(real);
        }));
        if (!queue.isRenderThread()) {
            BridgeSupport.flushFrameSegment();
            BridgeSupport.markMainStreamFlushed(BridgeSupport.recordingContext());
        }
        return handle;
    }

    /** 主线程在 fence 信号后追加真实 glWaitSync；aux 原生线程先有界等待主产 fence 附着后再执行服务端等待。 */
    public static void glWaitSync(GLSync sync, int flags, long timeout) {
        if (BridgeSupport.isRecordingSecondarySlice()) {
            throw ParallelRecordFallbackException.BLOCKING_GL_CALL;
        }
        if (BridgeSupport.recordingContext().auxNative) {
            Object real = sync.realSync();
            if (real == null) {
                final long waitNanos = (timeout > 0L && timeout < AUX_WAIT_ATTACH_TIMEOUT_NANOS)
                        ? timeout
                        : AUX_WAIT_ATTACH_TIMEOUT_NANOS;
                sync.fence().awaitSignaled(waitNanos);
                real = sync.realSync();
            }
            if (real == null) {
                if (!auxWaitWithoutRealWarned) {
                    auxWaitWithoutRealWarned = true;
                    org.apache.log4j.Logger.getLogger(GL32.class).warn(
                            "[SSOptimizer] aux 线程 glWaitSync 等待主产 fence 附着超时或源帧失败，"
                                    + "本次服务端等待跳过（恢复路径，稳态不应出现）");
                }
                return;
            }
            final Object syncHandle = real;
            BridgeSupport.runWithSharedContextLock(() -> BridgeSupport.syncOps().waitSync(syncHandle, flags, timeout));
            return;
        }
        BridgeSupport.enqueue(new WaitFenceCommand(sync.fence(), () -> {
            Object real = sync.realSync();
            if (real != null) {
                BridgeSupport.syncOps().waitSync(real, flags, timeout);
            }
        }));
    }

    public static void glDeleteSync(GLSync sync) {
        sync.markDeleted();
        final Object real = sync.realSync();
        if (real == null) {
            return;
        }
        if (BridgeSupport.recordingContext().auxNative) {
            BridgeSupport.runWithSharedContextLock(() -> BridgeSupport.syncOps().deleteSync(real));
            return;
        }
        BridgeSupport.enqueue(() -> BridgeSupport.syncOps().deleteSync(real));
    }

    /** latch 与真实等待共用同一超时预算；主线程的真实等待在渲染线程执行。 */
    public static int glClientWaitSync(GLSync sync, int flags, long timeout) {
        FrameFence fence = sync.fence();
        BridgeSupport.flushForFenceWait();
        final long deadline = System.nanoTime() + timeout;
        while (!fence.isSignaled()) {
            if (System.nanoTime() - deadline >= 0) {
                return org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED;
            }
            Thread.onSpinWait();
        }
        final Object real = sync.realSync();
        if (real == null) {
            return org.lwjgl.opengl.GL32.GL_CONDITION_SATISFIED;
        }
        final long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            return org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED;
        }
        if (BridgeSupport.recordingContext().auxNative) {
            return BridgeSupport.callWithSharedContextLock(
                    () -> BridgeSupport.syncOps().clientWaitSync(real, flags, remaining));
        }
        final int[] result = new int[1];
        BridgeSupport.blockingWaitResource(
                () -> result[0] = BridgeSupport.syncOps().clientWaitSync(real, flags, remaining));
        return result[0];
    }

    /** GL_SYNC_STATUS 仅表示命令流已到达，不表示 GPU 已完成。 */
    public static int glGetSynci(GLSync sync, int pname) {
        switch (pname) {
            case org.lwjgl.opengl.GL32.GL_OBJECT_TYPE:
                return org.lwjgl.opengl.GL32.GL_SYNC_FENCE;
            case org.lwjgl.opengl.GL32.GL_SYNC_STATUS:
                return sync.fence().isSignaled()
                        ? org.lwjgl.opengl.GL32.GL_SIGNALED : org.lwjgl.opengl.GL32.GL_UNSIGNALED;
            case org.lwjgl.opengl.GL32.GL_SYNC_CONDITION:
                return org.lwjgl.opengl.GL32.GL_SYNC_GPU_COMMANDS_COMPLETE;
            case org.lwjgl.opengl.GL32.GL_SYNC_FLAGS:
                return 0;
            default:
                throw new IllegalArgumentException("[SSOptimizer] 不支持的 glGetSynci pname: 0x"
                        + Integer.toHexString(pname));
        }
    }

    public static void glGetSync(GLSync sync, int pname, java.nio.IntBuffer length,
                                 java.nio.IntBuffer values) {
        if (values == null || values.remaining() < 1) {
            throw new IllegalArgumentException("[SSOptimizer] glGetSync values 缓冲容量不足: "
                    + (values == null ? "null" : values.remaining()));
        }
        if (length != null && length.remaining() < 1) {
            throw new IllegalArgumentException("[SSOptimizer] glGetSync length 缓冲容量不足: "
                    + length.remaining());
        }
        values.put(values.position(), glGetSynci(sync, pname));
        if (length != null) {
            length.put(length.position(), 1);
        }
    }

    public static int glGetSync(GLSync sync, int pname) {
        return glGetSynci(sync, pname);
    }

    public static boolean glIsSync(GLSync sync) {
        return !sync.isDeleted();
    }
}
