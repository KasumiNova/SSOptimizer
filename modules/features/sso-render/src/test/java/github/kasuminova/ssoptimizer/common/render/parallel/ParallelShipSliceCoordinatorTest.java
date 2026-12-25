package github.kasuminova.ssoptimizer.common.render.parallel;

import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.ParallelRecordFallbackException;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;
import github.kasuminova.stride.JobScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParallelShipSliceCoordinatorTest {

    private RecordingRenderQueue queue;
    private JobScheduler scheduler;

    @BeforeEach
    void setUp() {
        queue = new RecordingRenderQueue();
        BridgeSupport.install(queue);
        scheduler = JobScheduler.builder()
                .name("Test-ParallelShip")
                .workerCount(4)
                .daemon(true)
                .build();
    }

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.close();
        }
        BridgeSupport.uninstall();
    }

    @Test
    void scatterGatherParallelizesAlternatingItemsInCustomLptOrderAndSplicesInOriginalOrder() {
        final int count = 16;
        final int[] itemToTaskSlot = new int[count];
        Arrays.fill(itemToTaskSlot, -1);
        final List<Integer> lptOrder = new ArrayList<>();
        // 即使奇偶完全交错（无任何连续 2 个并行项），所有偶数项也应按逆序（模拟 LPT）在单次批次内并行录制
        for (int i = count - 2; i >= 0; i -= 2) {
            itemToTaskSlot[i] = lptOrder.size();
            lptOrder.add(i);
        }
        final int[] dispatchOrder = lptOrder.stream().mapToInt(Integer::intValue).toArray();

        final List<String> executed = new ArrayList<>();
        ParallelShipSliceCoordinator.executeScatterGather(
                count,
                itemToTaskSlot,
                dispatchOrder,
                2,
                queue,
                scheduler,
                null,
                idx -> {
                    final boolean inSlice = BridgeSupport.isRecordingSecondarySlice();
                    BridgeSupport.enqueue(() -> executed.add("cmd-" + idx + "-" + (inSlice ? "P" : "S")));
                });
        BridgeSupport.flushVertexStream();

        queue.executeAll();
        assertEquals(count, executed.size());
        for (int i = 0; i < count; i++) {
            final String expectedTag = (i % 2 == 0) ? "P" : "S";
            assertEquals("cmd-" + i + "-" + expectedTag, executed.get(i));
        }
    }

    @Test
    void flushesPendingMainVertexStreamBeforeSplicingNextParallelSlice() {
        final int count = 4;
        final int[] itemToTaskSlot = {0, -1, 1, -1};
        final int[] dispatchOrder = {0, 2};
        final List<String> order = new ArrayList<>();

        ParallelShipSliceCoordinator.executeScatterGather(
                count,
                itemToTaskSlot,
                dispatchOrder,
                2,
                queue,
                scheduler,
                null,
                idx -> {
                    if (idx == 1) {
                        GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
                        GL11.glVertex2f(1.0f, 1.0f);
                        GL11.glEnd();
                    } else {
                        BridgeSupport.enqueue(() -> order.add("item-" + idx));
                    }
                });
        BridgeSupport.flushVertexStream();

        final List<String> rawKindOrder = queue.describeOrder();
        assertEquals(List.of("custom", "vertex-batch", "custom", "custom"), rawKindOrder);

        queue.executeAll();
        assertEquals(List.of("item-0", "item-2", "item-3"), order);
    }

    @Test
    void discardsPartialResourcesAndRerecordsFallbackShipInPlace() {
        final int count = 12;
        final int[] itemToTaskSlot = new int[count];
        final int[] dispatchOrder = new int[count];
        for (int i = 0; i < count; i++) {
            itemToTaskSlot[i] = i;
            dispatchOrder[i] = i;
        }

        final AtomicInteger discardedCount = new AtomicInteger();
        final AtomicInteger executedPartialCount = new AtomicInteger();
        final List<String> order = new ArrayList<>();
        final Thread mainThread = Thread.currentThread();

        ParallelShipSliceCoordinator.executeScatterGather(
                count,
                itemToTaskSlot,
                dispatchOrder,
                2,
                queue,
                scheduler,
                null,
                idx -> {
                    if (idx == 3 || idx == 7 || idx == 11) {
                        if (BridgeSupport.isRecordingSecondarySlice()) {
                            GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
                            GL11.glVertex2f(1.0f, 2.0f);
                            GL11.glEnd();
                            BridgeSupport.enqueue(new TrackingDiscardableCommand(executedPartialCount, discardedCount));
                            if (idx == 3) {
                                GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
                            } else if (idx == 7) {
                                GL11.glNewList(1, org.lwjgl.opengl.GL11.GL_COMPILE);
                            } else {
                                throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
                            }
                        } else {
                            assertEquals(mainThread, Thread.currentThread());
                            BridgeSupport.enqueue(() -> order.add("fallback-" + idx));
                        }
                        return;
                    }
                    BridgeSupport.enqueue(() -> order.add("parallel-" + idx));
                });

        assertFalse(BridgeSupport.isRecordingSecondarySlice());
        assertEquals(3, discardedCount.get());
        assertEquals(0, executedPartialCount.get());

        queue.executeAll();
        assertEquals(count, order.size());
        for (int i = 0; i < count; i++) {
            final String expected = (i == 3 || i == 7 || i == 11) ? ("fallback-" + i) : ("parallel-" + i);
            assertEquals(expected, order.get(i));
        }
    }

    @Test
    void isolatesMainRecordingContextWhenMainThreadParticipatesAndAborts() {
        GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
        GL11.glVertex2f(0.0f, 0.0f);
        GL11.glEnd();

        final int count = 8;
        final int[] itemToTaskSlot = new int[count];
        final int[] dispatchOrder = new int[count];
        for (int i = 0; i < count; i++) {
            itemToTaskSlot[i] = i;
            dispatchOrder[i] = i;
        }
        final List<Integer> order = new ArrayList<>();
        ParallelShipSliceCoordinator.executeScatterGather(
                count,
                itemToTaskSlot,
                dispatchOrder,
                2,
                queue,
                scheduler,
                null,
                idx -> {
                    if (BridgeSupport.isRecordingSecondarySlice() && idx == 0) {
                        GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
                        GL11.glVertex2f(10.0f, 20.0f);
                        BridgeSupport.blockingGet(() -> 42);
                    }
                    BridgeSupport.enqueue(() -> order.add(idx));
                });

        assertFalse(BridgeSupport.recordingContext().vertexStream.hasOpenSegment());
        assertTrue(BridgeSupport.recordingContext().vertexStream.isEmpty());

        queue.executeAll();
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7), order);
    }

    @Test
    void chunkedScatterGatherPreservesOrderAcrossInterleavedSerialItemsAndReplaysFailedChunk() {
        // 布局：[0..3] 微块 0，[4] 串行，[5..7] 微块 1（其中 6 触发回退），[8..9] 微块 2
        final int totalItems = 10;
        final int[] itemToTaskSlot = {0, -1, -1, -1, -1, 1, -1, -1, 2, -1};
        final int[] chunkLengths = {4, 0, 0, 0, 1, 3, 0, 0, 2, 0};
        final int[] taskStarts = {0, 5, 8};
        final int[] taskCounts = {4, 3, 2};
        final AtomicInteger discardedCount = new AtomicInteger();
        final AtomicInteger executedPartialCount = new AtomicInteger();
        final List<String> executed = new ArrayList<>();

        ParallelShipSliceCoordinator.executeChunkedScatterGather(
                totalItems,
                itemToTaskSlot,
                chunkLengths,
                taskStarts,
                taskCounts,
                2,
                queue,
                scheduler,
                null,
                idx -> {
                    final boolean inSlice = BridgeSupport.isRecordingSecondarySlice();
                    if (inSlice && idx == 5) {
                        BridgeSupport.enqueue(new TrackingDiscardableCommand(executedPartialCount, discardedCount));
                        return;
                    }
                    if (inSlice && idx == 6) {
                        throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
                    }
                    BridgeSupport.enqueue(() -> executed.add("item-" + idx + "-" + (inSlice ? "P" : "S")));
                });
        BridgeSupport.flushVertexStream();

        assertEquals(1, discardedCount.get());
        assertEquals(0, executedPartialCount.get());
        queue.executeAll();
        assertEquals(
                List.of(
                        "item-0-P", "item-1-P", "item-2-P", "item-3-P",
                        "item-4-S",
                        "item-5-S", "item-6-S", "item-7-S",
                        "item-8-P", "item-9-P"),
                executed);
    }

    private static final class TrackingDiscardableCommand implements DiscardableGlCommand {
        private final AtomicInteger executed;
        private final AtomicInteger discarded;

        private TrackingDiscardableCommand(final AtomicInteger executed, final AtomicInteger discarded) {
            this.executed = executed;
            this.discarded = discarded;
        }

        @Override
        public void execute() {
            executed.incrementAndGet();
        }

        @Override
        public void discard() {
            discarded.incrementAndGet();
        }
    }

    private static final class RecordingRenderQueue implements RenderQueue {
        private final RenderFrame frame = new RenderFrame();
        private final List<GlCommand> submitted = new ArrayList<>();

        @Override
        public RenderFrame currentFrame() {
            return frame;
        }

        @Override
        public synchronized void submit(final GlCommand command) {
            submitted.add(command);
            frame.add(command);
        }

        @Override
        public synchronized int submitAndGetSeq(final GlCommand command) {
            submitted.add(command);
            return frame.addAndGetSeq(command);
        }

        @Override
        public synchronized void submitBatch(final List<GlCommand> commands) {
            submitted.addAll(commands);
            for (final GlCommand command : commands) {
                frame.add(command);
            }
        }

        synchronized List<String> describeOrder() {
            final List<String> kinds = new ArrayList<>(submitted.size());
            for (final GlCommand command : submitted) {
                if (command instanceof DiscardableGlCommand && !(command instanceof TrackingDiscardableCommand)) {
                    kinds.add("vertex-batch");
                } else {
                    kinds.add("custom");
                }
            }
            return kinds;
        }

        void executeAll() {
            for (final GlCommand command : submitted) {
                // 测试用无 GL 环境跳过真实 VertexBatchCommand 执行，只归还其缓冲
                if (command instanceof DiscardableGlCommand discardable
                        && !(command instanceof TrackingDiscardableCommand)) {
                    discardable.discard();
                } else {
                    command.execute();
                }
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
