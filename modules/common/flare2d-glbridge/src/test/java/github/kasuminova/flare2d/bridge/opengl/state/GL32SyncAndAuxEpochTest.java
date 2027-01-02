package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.memory.RealSyncOps;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL32;
import github.kasuminova.flare2d.bridge.opengl.mirror.GLSync;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueueImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GL32SyncAndAuxEpochTest {

    private RenderQueueImpl queue;

    @BeforeEach
    void setUp() {
        queue = new RenderQueueImpl();
        BridgeSupport.install(queue);
        queue.swapFramesAndSync();
    }

    @AfterEach
    void tearDown() {
        try {
            queue.shutdown();
        } finally {
            BridgeSupport.uninstall();
        }
    }

    @Test
    void zeroTimeoutPollAndSyncStatusReflectRealGpuStateWithoutPrematureSignaled() {
        final AtomicBoolean gpuDone = new AtomicBoolean(false);
        final AtomicInteger waitCalls = new AtomicInteger();
        final AtomicInteger statusCalls = new AtomicInteger();
        final AtomicLong lastTimeout = new AtomicLong(-999L);

        BridgeSupport.syncOpsForTesting(new RealSyncOps() {

            @Override
            public Object fenceSync(final int condition, final int flags) {
                return 777L;
            }

            @Override
            public void waitSync(final Object sync, final int flags, final long timeout) {
            }

            @Override
            public int clientWaitSync(final Object sync, final int flags, final long timeout) {
                waitCalls.incrementAndGet();
                lastTimeout.set(timeout);
                return gpuDone.get()
                        ? org.lwjgl.opengl.GL32.GL_ALREADY_SIGNALED
                        : org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED;
            }

            @Override
            public int getSyncStatus(final Object sync) {
                statusCalls.incrementAndGet();
                return gpuDone.get()
                        ? org.lwjgl.opengl.GL32.GL_SIGNALED
                        : org.lwjgl.opengl.GL32.GL_UNSIGNALED;
            }

            @Override
            public void deleteSync(final Object sync) {
            }

            @Override
            public void memoryBarrier(final int barriers) {
            }

        });

        final GLSync sync = GL32.glFenceSync(org.lwjgl.opengl.GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        queue.wait(() -> {});

        assertEquals(org.lwjgl.opengl.GL32.GL_TIMEOUT_EXPIRED, GL32.glClientWaitSync(sync, 0, 0L));
        assertEquals(0L, lastTimeout.get());
        assertEquals(org.lwjgl.opengl.GL32.GL_UNSIGNALED, GL32.glGetSynci(sync, org.lwjgl.opengl.GL32.GL_SYNC_STATUS));

        gpuDone.set(true);
        assertEquals(org.lwjgl.opengl.GL32.GL_ALREADY_SIGNALED, GL32.glClientWaitSync(sync, 0, 0L));
        assertEquals(0L, lastTimeout.get());
        assertEquals(org.lwjgl.opengl.GL32.GL_SIGNALED, GL32.glGetSynci(sync, org.lwjgl.opengl.GL32.GL_SYNC_STATUS));
        assertEquals(org.lwjgl.opengl.GL32.GL_ALREADY_SIGNALED,
                GL32.glClientWaitSync(sync, 0, org.lwjgl.opengl.GL32.GL_TIMEOUT_IGNORED));
        assertEquals(org.lwjgl.opengl.GL32.GL_TIMEOUT_IGNORED, lastTimeout.get());
        assertEquals(3, waitCalls.get());
        assertEquals(2, statusCalls.get());

        GL32.glDeleteSync(sync);
        assertEquals(org.lwjgl.opengl.GL32.GL_UNSIGNALED, GL32.glGetSynci(sync, org.lwjgl.opengl.GL32.GL_SYNC_STATUS));
        assertEquals(org.lwjgl.opengl.GL32.GL_WAIT_FAILED, GL32.glClientWaitSync(sync, 0, 0L));
        assertEquals(3, waitCalls.get());
        assertEquals(2, statusCalls.get());
        BridgeSupport.swapFrames();
    }

    @Test
    void auxResyncObservesMultipleAuxWritesInSameSegmentAndConcurrentWritesDuringSnapshot() throws Exception {
        final AtomicInteger driverDepthFunc = new AtomicInteger(org.lwjgl.opengl.GL11.GL_LESS);
        final CountDownLatch snapshotEntered = new CountDownLatch(1);
        final CountDownLatch allowSnapshotReturn = new CountDownLatch(1);
        final AtomicInteger snapshotCount = new AtomicInteger();

        BridgeSupport.stateSnapshotSourceForTesting(() -> {
            final int call = snapshotCount.incrementAndGet();
            final GlStateSnapshot snap = new GlStateSnapshot();
            snap.depthFunc = driverDepthFunc.get();
            snap.activeTexture = org.lwjgl.opengl.GL13.GL_TEXTURE0;
            snap.matrixMode = org.lwjgl.opengl.GL11.GL_MODELVIEW;
            if (call == 2) {
                snapshotEntered.countDown();
                try {
                    assertTrue(allowSnapshotReturn.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return snap;
        });

        submitAuxDepthFunc(driverDepthFunc, org.lwjgl.opengl.GL11.GL_GREATER);
        assertEquals(org.lwjgl.opengl.GL11.GL_GREATER, GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC));

        submitAuxDepthFunc(driverDepthFunc, org.lwjgl.opengl.GL11.GL_LEQUAL);

        final Thread concurrentAux = new Thread(() -> {
            try {
                assertTrue(snapshotEntered.await(5, TimeUnit.SECONDS));
                queue.submit(() -> driverDepthFunc.set(org.lwjgl.opengl.GL11.GL_ALWAYS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                allowSnapshotReturn.countDown();
            }
        }, "aux-concurrent-writer");
        concurrentAux.start();

        assertEquals(org.lwjgl.opengl.GL11.GL_LEQUAL, GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC));
        concurrentAux.join(5_000L);

        assertEquals(org.lwjgl.opengl.GL11.GL_ALWAYS, GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC));
        assertEquals(3, snapshotCount.get());
    }

    private void submitAuxDepthFunc(final AtomicInteger driverDepthFunc, final int mode) throws InterruptedException {
        final Thread aux = new Thread(() -> queue.submit(() -> driverDepthFunc.set(mode)), "aux-writer");
        aux.start();
        aux.join(5_000L);
    }

}
