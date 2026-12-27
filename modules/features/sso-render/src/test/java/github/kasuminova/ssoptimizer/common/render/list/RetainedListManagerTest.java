package github.kasuminova.ssoptimizer.common.render.list;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.bridge.opengl.state.SecondarySliceRecorder;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.GlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetainedListManagerTest {
    private RecordingRenderQueue queue;

    @BeforeEach
    void setUp() {
        GLListManager.suspend = false;
        GLListManager.buildingList = false;
        queue = new RecordingRenderQueue();
        BridgeSupport.install(queue);
        RetainedListManager.reset();
    }

    @AfterEach
    void tearDown() {
        RetainedListManager.clearIncompleteCaptureIfActive();
        GLListManager.suspend = false;
        GLListManager.buildingList = false;
        BridgeSupport.uninstall();
    }

    @Test
    void capturesPureGeometryWithoutStateMutationAndPreservesStateDedupOnReplay() {
        final RecordingContext ctx = BridgeSupport.recordingContext();
        final GLListToken token = RetainedListManager.beginList();
        assertNotNull(token);
        assertTrue(RetainedListManager.isRecordingList());
        assertTrue(GLListManager.buildingList);

        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUAD_STRIP);
        GL11.glVertex2f(1.0f, 2.0f);
        GL11.glVertex2f(3.0f, 4.0f);
        GL11.glEnd();
        final int lenAfterFirst = ctx.vertexStream.length();
        RetainedListManager.endList();

        assertFalse(RetainedListManager.isRecordingList());
        assertFalse(GLListManager.buildingList);

        // 重放纯几何列表不应增加 pendingUntrackedStateOps，并能完整复制字节段
        assertTrue(RetainedListManager.callList(token));
        assertEquals(lenAfterFirst * 2, ctx.vertexStream.length());
        assertFalse(ctx.vertexStream.hasPendingUntrackedStateOps());

        // 跨多帧后纯几何列表仍有效，直到显式 invalidateList 或 reset
        for (int i = 0; i < 10; i++) {
            RetainedListManager.nextFrame();
        }
        assertTrue(RetainedListManager.callList(token));
        RetainedListManager.invalidateList(token);
        assertFalse(RetainedListManager.callList(token));
    }

    @Test
    void invalidatesTexturedListOnDeleteTextureIdleFrameOrMaxAge() {
        final RecordingContext ctx = BridgeSupport.recordingContext();
        final GLListToken token = RetainedListManager.beginList();
        ctx.vertexStream.bindTexture(42);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glEnd();
        RetainedListManager.endList();

        assertTrue(RetainedListManager.callList(token));

        // 纹理被删除时含纹理的缓存列表立即失效
        BridgeSupport.onDeleteTexture(42);
        assertFalse(RetainedListManager.callList(token));

        // 连续两帧未调用（例如 UI 关闭）时含纹理列表失效
        final GLListToken idleToken = RetainedListManager.beginList();
        ctx.vertexStream.bindTexture(77);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glEnd();
        RetainedListManager.endList();

        RetainedListManager.nextFrame();
        assertTrue(RetainedListManager.callList(idleToken));
        RetainedListManager.nextFrame();
        RetainedListManager.nextFrame();
        assertFalse(RetainedListManager.callList(idleToken));

        // 达到最大帧龄时自动失效以刷新纹理使用时间
        final GLListToken agedToken = RetainedListManager.beginList();
        ctx.vertexStream.bindTexture(88);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glEnd();
        RetainedListManager.endList();

        for (int f = 1; f < RetainedListManager.TEXTURED_LIST_MAX_AGE_FRAMES; f++) {
            RetainedListManager.nextFrame();
            assertTrue(RetainedListManager.callList(agedToken));
        }
        RetainedListManager.nextFrame();
        assertFalse(RetainedListManager.callList(agedToken));
    }

    @Test
    void propagatesTextureEmbeddingAndInvalidatesSimulatedMatricesOnReplay() {
        final RecordingContext ctx = BridgeSupport.recordingContext();

        // 内层列表含纹理与矩阵改动
        final GLListToken inner = RetainedListManager.beginList();
        ctx.vertexStream.bindTexture(99);
        ctx.vertexStream.translatef(10.0f, 20.0f, 0.0f);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glEnd();
        RetainedListManager.endList();

        // 外层列表仅通过 callList 复用内层，自身未再显式绑定纹理
        final GLListToken outer = RetainedListManager.beginList();
        assertTrue(RetainedListManager.callList(inner));
        RetainedListManager.endList();

        // 回放仅含平移改动的外层列表后，MODELVIEW 矩阵应失效，未触碰的矩阵模式与纹理矩阵保持有效
        ctx.simulatedState.onMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
        ctx.simulatedState.onLoadIdentity();
        assertEquals(org.lwjgl.opengl.GL11.GL_MODELVIEW,
                ctx.simulatedState.getInteger(org.lwjgl.opengl.GL11.GL_MATRIX_MODE));
        assertTrue(RetainedListManager.callList(outer));
        assertEquals(org.lwjgl.opengl.GL11.GL_MODELVIEW,
                ctx.simulatedState.getInteger(org.lwjgl.opengl.GL11.GL_MATRIX_MODE));
        final java.nio.FloatBuffer matBuf = java.nio.FloatBuffer.allocate(16);
        assertFalse(ctx.simulatedState.getFloat(org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, matBuf));
        matBuf.clear();
        assertTrue(ctx.simulatedState.getFloat(org.lwjgl.opengl.GL11.GL_TEXTURE_MATRIX, matBuf));

        // 纹理被删除时，仅经由内层间接引用纹理的外层列表也必须立即失效
        BridgeSupport.onDeleteTexture(99);
        assertFalse(RetainedListManager.callList(outer));
    }

    @Test
    void capturesLineWidthAndHintWithoutInvalidatingRetainedList() {
        final RecordingContext ctx = BridgeSupport.recordingContext();
        final GLListToken token = RetainedListManager.beginList();
        assertNotNull(token);

        GL11.glHint(org.lwjgl.opengl.GL11.GL_LINE_SMOOTH_HINT, org.lwjgl.opengl.GL11.GL_NICEST);
        GL11.glLineWidth(2.0f);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_LINES);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glVertex2f(10.0f, 10.0f);
        GL11.glEnd();
        final int capturedBytes = ctx.vertexStream.length();
        assertFalse(ctx.vertexStream.hasPendingUntrackedStateOps());
        RetainedListManager.endList();

        assertTrue(capturedBytes > 0);
        assertTrue(RetainedListManager.callList(token));
        assertEquals(capturedBytes * 2, ctx.vertexStream.length());
        assertTrue(ctx.vertexStream.hasPendingUntrackedStateOps());
    }

    @Test
    void marksUncacheableWhenNonStreamCommandFlushesMidCapture() {
        final GLListToken token = RetainedListManager.beginList();
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
        GL11.glVertex2f(1.0f, 2.0f);
        GL11.glEnd();
        BridgeSupport.enqueue(() -> {
        });
        RetainedListManager.endList();

        assertFalse(RetainedListManager.callList(token));
    }

    @Test
    void rejectsNestedBeginListAndHonorsSuspendAndReset() {
        final GLListToken outer = RetainedListManager.beginList();
        assertThrows(RuntimeException.class, RetainedListManager::beginList);
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_LINES);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glVertex2f(1.0f, 1.0f);
        GL11.glEnd();
        RetainedListManager.endList();

        assertTrue(RetainedListManager.callList(outer));
        GLListManager.suspend = true;
        assertNull(RetainedListManager.beginList());
        assertFalse(RetainedListManager.callList(outer));
        GLListManager.suspend = false;
        assertTrue(RetainedListManager.callList(outer));

        RetainedListManager.reset();
        assertFalse(RetainedListManager.callList(outer));
    }

    @Test
    void supportsConcurrentWorkerCaptureAndReplayWithoutTouchingGlobalBuildingFlag() throws Exception {
        final int threads = 4;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch go = new CountDownLatch(1);
        final List<Future<Integer>> futures = new ArrayList<>();
        BridgeSupport.enterParallelRenderPhase();
        try {
            for (int t = 0; t < threads; t++) {
                final int workerId = t;
                futures.add(pool.submit(() -> {
                    final SecondarySliceRecorder slice = new SecondarySliceRecorder();
                    BridgeSupport.beginSecondarySlice(slice);
                    try {
                        ready.countDown();
                        go.await();
                        final GLListToken token = RetainedListManager.beginList();
                        assertNotNull(token);
                        assertTrue(RetainedListManager.isRecordingList());
                        assertFalse(GLListManager.buildingList);

                        GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
                        GL11.glVertex2f(workerId, 1.0f);
                        GL11.glEnd();
                        RetainedListManager.endList();
                        assertFalse(RetainedListManager.isRecordingList());

                        int hits = 0;
                        for (int i = 0; i < 4; i++) {
                            if (RetainedListManager.callList(token)) {
                                hits++;
                            }
                        }
                        BridgeSupport.flushVertexStream();
                        return hits;
                    } finally {
                        BridgeSupport.endSecondarySlice();
                        slice.discardRecordedCommands();
                    }
                }));
            }
            ready.await();
            go.countDown();
            for (final Future<Integer> f : futures) {
                assertEquals(4, f.get());
            }
        } finally {
            BridgeSupport.exitParallelRenderPhase();
            pool.shutdownNow();
        }
    }

    private static final class RecordingRenderQueue implements RenderQueue {
        private final RenderFrame frame = new RenderFrame();

        @Override
        public RenderFrame currentFrame() {
            return frame;
        }

        @Override
        public void submit(final GlCommand command) {
            discardIfOwned(command);
        }

        @Override
        public int submitAndGetSeq(final GlCommand command) {
            discardIfOwned(command);
            return frame.addAndGetSeq(() -> {
            });
        }

        @Override
        public void submitBatch(final List<GlCommand> commands) {
            for (final GlCommand cmd : commands) {
                discardIfOwned(cmd);
            }
        }

        private void discardIfOwned(final GlCommand command) {
            if (command instanceof DiscardableGlCommand discardable) {
                discardable.discard();
            }
        }

        @Override
        public void swapFrames() {
        }

        @Override
        public void swapFramesAndSync() {
        }

        @Override
        public <T> T get(final Callable<T> getter) {
            try {
                return getter.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void wait(final Runnable task) {
            task.run();
        }

        @Override
        public boolean isRenderThread() {
            return false;
        }
    }
}
