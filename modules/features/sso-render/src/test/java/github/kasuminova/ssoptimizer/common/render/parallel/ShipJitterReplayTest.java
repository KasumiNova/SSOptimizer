package github.kasuminova.ssoptimizer.common.render.parallel;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.bridge.batch.VertexSink;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStream;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;
import github.kasuminova.stride.JobScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShipJitterReplayTest {

    private CapturingQueue queue;

    @BeforeEach
    void setUp() {
        queue = new CapturingQueue();
        BridgeSupport.install(queue);
    }

    @AfterEach
    void tearDown() {
        queue.discardAll();
        BridgeSupport.uninstall();
    }

    @Test
    void capturesStreamSegmentOnceAndReplaysIdenticalInstructionsForSubsequentCopies() {
        GLListToken token = null;
        final AtomicInteger bodyExecutions = new AtomicInteger();

        for (int copy = 0; copy < 3; copy++) {
            GL11.glPushMatrix();
            GL11.glTranslatef(copy * 10.0f, 0.0f, 0.0f);
            if (!ShipJitterReplay.callList(token)) {
                token = ShipJitterReplay.beginList();
                assertTrue(ShipJitterReplay.isRecordingJitter());
                bodyExecutions.incrementAndGet();
                GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
                GL11.glVertex2f(1.0f, 2.0f);
                GL11.glVertex2f(3.0f, 4.0f);
                GL11.glVertex2f(5.0f, 6.0f);
                GL11.glEnd();
                ShipJitterReplay.endList();
                assertFalse(ShipJitterReplay.isRecordingJitter());
            }
            GL11.glPopMatrix();
        }
        BridgeSupport.flushVertexStream();

        assertNotNull(token);
        assertEquals(1, bodyExecutions.get());
        assertFalse(GLListManager.buildingList);

        final List<String> replayed = queue.decodeVertexEvents();
        assertEquals(List.of(
                "push", "tx=0.0", "begin", "v(1.0,2.0)", "v(3.0,4.0)", "v(5.0,6.0)", "end", "pop",
                "push", "tx=10.0", "begin", "v(1.0,2.0)", "v(3.0,4.0)", "v(5.0,6.0)", "end", "pop",
                "push", "tx=20.0", "begin", "v(1.0,2.0)", "v(3.0,4.0)", "v(5.0,6.0)", "end", "pop"
        ), replayed);
    }

    @Test
    void marksTokenUncacheableWhenNonStreamCommandOccursDuringCapture() {
        GLListToken token = null;
        final AtomicInteger bodyExecutions = new AtomicInteger();

        for (int copy = 0; copy < 2; copy++) {
            if (!ShipJitterReplay.callList(token)) {
                token = ShipJitterReplay.beginList();
                bodyExecutions.incrementAndGet();
                BridgeSupport.enqueue(() -> {
                });
                ShipJitterReplay.endList();
            }
        }

        assertEquals(2, bodyExecutions.get());
        assertFalse(ShipJitterReplay.isRecordingJitter());
    }

    @Test
    void clearsIncompleteCaptureStateAfterException() {
        ShipJitterReplay.beginList();
        assertTrue(ShipJitterReplay.isRecordingJitter());

        ShipJitterReplay.clearIncompleteCaptureIfActive();
        assertFalse(ShipJitterReplay.isRecordingJitter());
    }

    @Test
    void supportsConcurrentJitterCaptureAcrossParallelWorkerSlicesWithoutTouchingGlobalListManager() {
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-JitterParallel")
                .workerCount(4)
                .daemon(true)
                .build()) {
            final int count = 16;
            final int[] itemToTaskSlot = new int[count];
            final int[] dispatchOrder = new int[count];
            for (int i = 0; i < count; i++) {
                itemToTaskSlot[i] = i;
                dispatchOrder[i] = i;
            }

            ParallelShipSliceCoordinator.executeScatterGather(
                    count,
                    itemToTaskSlot,
                    dispatchOrder,
                    2,
                    queue,
                    scheduler,
                    null,
                    idx -> {
                        GLListToken token = null;
                        for (int copy = 0; copy < 3; copy++) {
                            GL11.glPushMatrix();
                            GL11.glTranslatef((float) idx, (float) copy, 0.0f);
                            if (!ShipJitterReplay.callList(token)) {
                                token = ShipJitterReplay.beginList();
                                GL11.glBegin(org.lwjgl.opengl.GL11.GL_LINES);
                                GL11.glVertex2f((float) idx, 0.0f);
                                GL11.glVertex2f((float) idx, 1.0f);
                                GL11.glEnd();
                                ShipJitterReplay.endList();
                            }
                            GL11.glPopMatrix();
                        }
                    });
            BridgeSupport.flushVertexStream();

            assertFalse(GLListManager.buildingList);
            final List<String> events = queue.decodeVertexEvents();
            int beginCount = 0;
            for (final String ev : events) {
                if ("begin".equals(ev)) {
                    beginCount++;
                }
            }
            assertEquals(count * 3, beginCount);
        }
    }

    private static final class CapturingQueue implements RenderQueue {
        private final RenderFrame frame = new RenderFrame();
        private final List<GlCommand> commands = new ArrayList<>();

        @Override
        public RenderFrame currentFrame() {
            return frame;
        }

        @Override
        public synchronized void submit(final GlCommand command) {
            commands.add(command);
            frame.add(command);
        }

        @Override
        public synchronized int submitAndGetSeq(final GlCommand command) {
            commands.add(command);
            return frame.addAndGetSeq(command);
        }

        @Override
        public synchronized void submitBatch(final List<GlCommand> batch) {
            commands.addAll(batch);
            for (final GlCommand command : batch) {
                frame.add(command);
            }
        }

        List<String> decodeVertexEvents() {
            final List<String> events = new ArrayList<>();
            final VertexSink sink = new VertexSink() {
                @Override public void begin(final int mode) { events.add("begin"); }
                @Override public void end() { events.add("end"); }
                @Override public void vertex2f(final float x, final float y) { events.add("v(" + x + "," + y + ")"); }
                @Override public void vertex3f(final float x, final float y, final float z) {}
                @Override public void vertex2d(final double x, final double y) {}
                @Override public void vertex3d(final double x, final double y, final double z) {}
                @Override public void texCoord2f(final float s, final float t) {}
                @Override public void texCoord2d(final double s, final double t) {}
                @Override public void color4ub(final byte r, final byte g, final byte b, final byte a) {}
                @Override public void color3ub(final byte r, final byte g, final byte b) {}
                @Override public void color3f(final float r, final float g, final float b) {}
                @Override public void color4f(final float r, final float g, final float b, final float a) {}
                @Override public void color3d(final double r, final double g, final double b) {}
                @Override public void normal3f(final float nx, final float ny, final float nz) {}
                @Override public void pushMatrix() { events.add("push"); }
                @Override public void popMatrix() { events.add("pop"); }
                @Override public void loadIdentity() {}
                @Override public void translatef(final float x, final float y, final float z) { events.add("tx=" + x); }
                @Override public void rotatef(final float angle, final float x, final float y, final float z) {}
                @Override public void scalef(final float x, final float y, final float z) {}
                @Override public void matrixMode(final int mode) {}
                @Override public void enable(final int cap) {}
                @Override public void disable(final int cap) {}
                @Override public void blendFunc(final int sfactor, final int dfactor) {}
                @Override public void bindTexture(final int texture) {}
                @Override public void stencilFunc(final int func, final int ref, final int mask) {}
                @Override public void stencilOp(final int fail, final int zfail, final int zpass) {}
                @Override public void colorMask(final int maskBits) {}
                @Override public void alphaFunc(final int func, final float ref) {}
                @Override public void uniform1i(final int location, final int v0) {}
                @Override public void uniform1f(final int location, final float v0) {}
                @Override public void uniform2f(final int location, final float v0, final float v1) {}
                @Override public void uniform3f(final int location, final float v0, final float v1, final float v2) {}
                @Override public void uniform4f(final int location, final float v0, final float v1, final float v2, final float v3) {}
                @Override public void spriteQuad(final float x0, final float y0, final float x1, final float y1,
                                                 final float x2, final float y2, final float x3, final float y3,
                                                 final float texX, final float texY, final float texWidth, final float texHeight) {}
                @Override public void sprite(final int flags, final int textureId, final int rgba,
                                             final int blendSrc, final int blendDest,
                                             final float x, final float y, final float width, final float height,
                                             final float centerX, final float centerY, final float angle,
                                             final float u, final float v, final float texWidth, final float texHeight) {}
            };
            for (final GlCommand command : commands) {
                if (command instanceof VertexBatchCommand batch && batch.data() != null) {
                    VertexStream.replayBody(batch.data(), batch.length(), sink);
                }
            }
            return events;
        }

        void discardAll() {
            for (final GlCommand command : commands) {
                if (command instanceof DiscardableGlCommand discardable) {
                    discardable.discard();
                }
            }
            commands.clear();
        }

        @Override public void swapFrames() {}
        @Override public void swapFramesAndSync() {}
        @Override public <T> T get(final Callable<T> getter) { throw new UnsupportedOperationException(); }
        @Override public void wait(final Runnable task) { task.run(); }
        @Override public boolean isRenderThread() { return false; }
    }
}
