package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.queue.FrameFence;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.queue.SignalFenceCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.WaitFenceCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareJfrEvents;
import github.kasuminova.flare2d.bridge.opengl.telemetry.FlareTelemetryContext;
import org.jspecify.annotations.Nullable;

import java.nio.IntBuffer;

public final class GL32 extends GL32Gen {

    private GL32() {
    }

    private static final long       AUX_WAIT_ATTACH_TIMEOUT_NANOS = 200_000_000L;
    private static volatile boolean auxWaitWithoutRealWarned;

    /**
     * 真实 sync 在信号序列点附着并刷新命令流，立即提交当前帧以便共享上下文 aux 线程等待；帧失败时队列仍完成 fence。
     */
    public static GLSync glFenceSync(int condition, int flags) {
        if (BridgeSupport.recordingContext().auxNative) {
            final Object real = BridgeSupport.callAuxSyncGl("glFenceSync", () -> {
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

    /**
     * 主线程在 fence 信号后追加真实 glWaitSync；aux 原生线程先有界等待主产 fence 附着后再执行服务端等待。
     */
    public static void glWaitSync(GLSync sync, int flags, long timeout) {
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
            BridgeSupport.runAuxSyncGl("glWaitSync", () -> BridgeSupport.syncOps().waitSync(syncHandle, flags, timeout));
            return;
        }
        BridgeSupport.enqueue(new WaitFenceCommand(sync.fence(), () -> {
            Object real = sync.realSync();
            if (real != null) {
                BridgeSupport.syncOps().waitSync(real, flags, timeout);
            }
        }));
    }

    public static void glDeleteSync(@Nullable GLSync sync) {
        if (sync == null) {
            return;
        }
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

    /**
     * latch 与真实 GPU 等待共用同一超时预算；零超时轮询不会阻塞，且在句柄已挂接时仍调用驱动查询真实完成状态。
     */
    public static int glClientWaitSync(GLSync sync, int flags, long timeout) {
        if (sync.isDeleted()) {
            return org.lwjgl.opengl.GL32.GL_WAIT_FAILED;
        }
        final FrameFence fence = sync.fence();
        final long waitStartNs = System.nanoTime();
        final boolean mightBlock = timeout != 0L && !fence.isSignaled();
        final FlareJfrEvents.FlareWaitEvent candidateEvent = mightBlock ? new FlareJfrEvents.FlareWaitEvent() : null;
        final FlareJfrEvents.FlareWaitEvent waitEvent = (candidateEvent != null && candidateEvent.isEnabled())
                ? candidateEvent
                : null;
        final long frameId = FlareTelemetryContext.currentFrameId();
        if (waitEvent != null) {
            waitEvent.reason = "GPU_FENCE";
            waitEvent.frameId = frameId;
            waitEvent.targetKind = "FENCE";
            waitEvent.targetId = FlareTelemetryContext.MISSING_ID;
            waitEvent.begin();
        }
        int status = org.lwjgl.opengl.GL32.GL_WAIT_FAILED;
        try {
            status = glClientWaitSyncInternal(sync, fence, flags, timeout, mightBlock);
            return status;
        } finally {
            if (mightBlock) {
                final long elapsedNs = Math.max(0L, System.nanoTime() - waitStartNs);
                FlareTelemetryContext.recordWaitTotal("FRAME", frameId, "GPU_FENCE", elapsedNs);
                if (waitEvent != null) {
                    waitEvent.result = switch (status) {
                        case org.lwjgl.opengl.GL32.GL_ALREADY_SIGNALED -> "ALREADY_SIGNALED";
                        case org.lwjgl.opengl.GL32.GL_CONDITION_SATISFIED -> "SATISFIED";
                        case org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED -> "TIMED_OUT";
                        default -> "WAIT_FAILED";
                    };
                    waitEvent.end();
                    if (waitEvent.shouldCommit()) {
                        waitEvent.commit();
                    }
                }
            }
        }
    }

    private static int glClientWaitSyncInternal(final GLSync sync,
                                                final FrameFence fence,
                                                final int flags,
                                                final long timeout,
                                                final boolean outerWaitRecorded) {
        final long driverTimeout;
        if (timeout == 0L) {
            if (!fence.isSignaled()) {
                if ((flags & org.lwjgl.opengl.GL32.GL_SYNC_FLUSH_COMMANDS_BIT) != 0) {
                    BridgeSupport.flushForFenceWait();
                }
                if (!fence.isSignaled()) {
                    return org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED;
                }
            }
            driverTimeout = 0L;
        } else if (timeout > 0L) {
            final long startNanos = System.nanoTime();
            if (!fence.isSignaled()) {
                BridgeSupport.flushForFenceWait();
                if (!fence.awaitSignaled(timeout)) {
                    return org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED;
                }
            }
            driverTimeout = Math.max(0L, timeout - (System.nanoTime() - startNanos));
        } else {
            // OpenGL timeout 为无符号 64 位整数，负值代表 GL_TIMEOUT_IGNORED 等极大超时。
            if (!fence.isSignaled()) {
                BridgeSupport.flushForFenceWait();
                if (!fence.awaitSignaled()) {
                    return org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED;
                }
            }
            driverTimeout = timeout;
        }

        if (sync.isDeleted()) {
            return org.lwjgl.opengl.GL32.GL_WAIT_FAILED;
        }
        final Object real = sync.realSync();
        if (real == null) {
            return org.lwjgl.opengl.GL32.GL_CONDITION_SATISFIED;
        }
        if (BridgeSupport.recordingContext().auxNative) {
            return BridgeSupport.callAuxSyncGl(
                    "glClientWaitSync",
                    () -> BridgeSupport.syncOps().clientWaitSync(real, flags, driverTimeout));
        }
        return outerWaitRecorded
                ? BridgeSupport.blockingGetResourceUnrecorded(
                        () -> BridgeSupport.syncOps().clientWaitSync(real, flags, driverTimeout))
                : BridgeSupport.blockingGetResource(
                        () -> BridgeSupport.syncOps().clientWaitSync(real, flags, driverTimeout));
    }

    /**
     * 查询同步对象属性；{@code GL_SYNC_STATUS} 仅在真实 GPU 同步对象已发出信号时返回 {@code GL_SIGNALED}。
     */
    public static int glGetSynci(GLSync sync, int pname) {
        switch (pname) {
            case org.lwjgl.opengl.GL32.GL_OBJECT_TYPE :
                return org.lwjgl.opengl.GL32.GL_SYNC_FENCE;
            case org.lwjgl.opengl.GL32.GL_SYNC_STATUS :
                if (sync.isDeleted() || !sync.fence().isSignaled()) {
                    return org.lwjgl.opengl.GL32.GL_UNSIGNALED;
                }
                final Object real = sync.realSync();
                if (real == null) {
                    return org.lwjgl.opengl.GL32.GL_SIGNALED;
                }
                if (BridgeSupport.recordingContext().auxNative) {
                    return BridgeSupport.callWithSharedContextLock(
                            () -> BridgeSupport.syncOps().getSyncStatus(real));
                }
                return BridgeSupport.blockingGetResource(
                        () -> BridgeSupport.syncOps().getSyncStatus(real));
            case org.lwjgl.opengl.GL32.GL_SYNC_CONDITION :
                return org.lwjgl.opengl.GL32.GL_SYNC_GPU_COMMANDS_COMPLETE;
            case org.lwjgl.opengl.GL32.GL_SYNC_FLAGS :
                return 0;
            default :
                throw new IllegalArgumentException("[SSOptimizer] 不支持的 glGetSynci pname: 0x"
                        + Integer.toHexString(pname));
        }
    }

    public static void glGetSync(GLSync sync, int pname, @Nullable IntBuffer length,
                                 IntBuffer values) {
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

    public static boolean glIsSync(@Nullable GLSync sync) {
        return sync != null && !sync.isDeleted();
    }

}
