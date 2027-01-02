package github.kasuminova.flare2d.bridge.opengl.queue;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.CommandSink;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.memory.RingSliceView;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderPassScope;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.StencilMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RenderQueueReplaySessionTest {

    private static CommandSegment namedSegment(final String name) {
        return namedSegment(name, null);
    }

    private static CommandSegment namedSegment(final String name, final @Nullable AtomicInteger releaseCount) {
        return new CommandSegment() {

            private final AtomicBoolean released = new AtomicBoolean();

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public int entryCount() {
                return 1;
            }

            @Override
            public void replay(final CommandSink sink) {
            }

            @Override
            public void release() {
                if (released.compareAndSet(false, true) && releaseCount != null) {
                    releaseCount.incrementAndGet();
                }
            }

            @Override
            public String toString() {
                return name;
            }

        };
    }

    private static final class RecordingMergedCommand implements MergedBatchCommand {

        private final String       tag;
        private final List<String> events;

        RecordingMergedCommand(final String tag, final List<String> events) {
            this.tag = tag;
            this.events = events;
        }

        @Override
        public void executeMerged(final boolean runHead, final boolean runTail) {
            events.add(tag + "(H=" + runHead + ",T=" + runTail + ")");
        }

    }

    private static final class TrackingDiscardableCommand implements DiscardableGlCommand {

        private final String       tag;
        private final List<String> events;
        final AtomicInteger        executeCount = new AtomicInteger();
        final AtomicInteger        discardCount = new AtomicInteger();

        TrackingDiscardableCommand(final String tag, final List<String> events) {
            this.tag = tag;
            this.events = events;
        }

        @Override
        public void execute() {
            executeCount.incrementAndGet();
            events.add("exec:" + tag);
        }

        @Override
        public void discard() {
            discardCount.incrementAndGet();
            events.add("discard:" + tag);
        }

    }

    private static final class RecordingReplaySession implements ReplaySession {

        final List<String> events = Collections.synchronizedList(new ArrayList<>());

        volatile @Nullable RuntimeException failOnExecute;
        volatile @Nullable RuntimeException failOnEnsureLegacy;

        @Override
        public void executeSegment(final CommandSegment segment) {
            events.add("seg:" + segment);
            try {
                if (failOnExecute != null) {
                    throw failOnExecute;
                }
            } finally {
                segment.release();
            }
        }

        @Override
        public void executeSegments(final List<CommandSegment> segments) {
            for (CommandSegment segment : segments) {
                executeSegment(segment);
            }
        }

        @Override
        public void flushOpenBatch() {
            events.add("flush");
        }

        @Override
        public RenderPassScope beginRenderPass(final RenderPassDescriptor descriptor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean hasActiveRenderPass() {
            return false;
        }

        @Override
        public void preparePipeline(final RenderPipeline pipeline, final int vertexBufferId, final long baseByteOffset) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void submitInstanced(final RenderPipeline pipeline, final RingSliceView slice,
                                    final @Nullable BlendMode blend, final @Nullable StencilMode stencil,
                                    final @Nullable AlphaTestMode alphaTest, final int @Nullable [] textures,
                                    final int textureCount, final int instanceCount, final boolean useBaseInstance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void submitIndexed(final RenderPipeline pipeline, final RingSliceView slice, final int elementBufferId,
                                  final int indexCount, final int indexType, final long indicesOffset,
                                  final int vertexOffsetInSlice, final boolean useBaseVertex,
                                  final @Nullable BlendMode blend, final @Nullable StencilMode stencil,
                                  final @Nullable AlphaTestMode alphaTest, final int @Nullable [] textures,
                                  final int textureCount) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void ensureLegacy() {
            events.add("ensureLegacy");
            if (failOnEnsureLegacy != null) {
                throw failOnEnsureLegacy;
            }
        }

    }

    @Test
    void consecutiveModernSegmentsStayInSessionAndRestoreOnlyAtLegacyBoundaryAndFrameEnd() {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final RecordingReplaySession session = new RecordingReplaySession();
        queue.setReplaySession(session);
        try {
            queue.submitSegment(namedSegment("A"));
            queue.submitSegment(namedSegment("B"));
            queue.submit(() -> session.events.add("legacy:1"));
            queue.submitSegment(namedSegment("C"));
            queue.submitSegment(namedSegment("D"));
            queue.swapFrames();
            queue.waitUncounted(() -> {});

            assertEquals(
                    List.of(
                            "seg:A",
                            "seg:B",
                            "ensureLegacy",
                            "legacy:1",
                            "seg:C",
                            "seg:D",
                            "ensureLegacy",
                            // waitUncounted 提交 SyncTask 前也确保兼容域状态
                            "ensureLegacy"),
                    new ArrayList<>(session.events));
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void suspendedLegacyCommandRestoresSessionBeforeRequeueAndResumesTrailingSegments() throws InterruptedException {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final RecordingReplaySession session = new RecordingReplaySession();
        queue.setReplaySession(session);
        try {
            final AtomicInteger attempts = new AtomicInteger();
            final CountDownLatch finished = new CountDownLatch(1);
            queue.submitSegment(namedSegment("head"));
            queue.submit(() -> {
                if (attempts.getAndIncrement() == 0) {
                    session.events.add("suspend");
                    throw SuspendFrameException.INSTANCE;
                }
                session.events.add("resumed");
            });
            queue.submitSegment(namedSegment("tail"));
            queue.submit(() -> {
                session.events.add("done");
                finished.countDown();
            });
            queue.swapFrames();
            assertTrue(finished.await(5, TimeUnit.SECONDS));

            assertEquals(
                    List.of(
                            "seg:head",
                            "ensureLegacy",
                            "suspend",
                            "resumed",
                            "seg:tail",
                            "ensureLegacy",
                            "done"),
                    new ArrayList<>(session.events));
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void failedModernSegmentStillCallsEnsureLegacyAndPreservesPrimaryFailure() {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final RecordingReplaySession session = new RecordingReplaySession();
        final RuntimeException primary = new IllegalStateException("segment boom");
        final RuntimeException cleanup = new IllegalArgumentException("cleanup boom");
        session.failOnExecute = primary;
        session.failOnEnsureLegacy = cleanup;
        queue.setReplaySession(session);
        try {
            queue.submitSegment(namedSegment("broken"));
            queue.swapFramesAndSync();
            final IllegalStateException thrown = assertThrows(IllegalStateException.class, queue::swapFramesAndSync);
            assertEquals(primary, thrown.getCause());
            assertEquals(1, primary.getSuppressed().length);
            assertInstanceOf(IllegalArgumentException.class, primary.getSuppressed()[0]);
            assertEquals(List.of("seg:broken", "ensureLegacy"), new ArrayList<>(session.events));
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void mergesAdjacentBatchCommandsAndModernSegmentsAcrossCompositeSegmentsWithoutFlattening() {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final RecordingReplaySession session = new RecordingReplaySession();
        queue.setReplaySession(session);
        try {
            final List<String> mergedEvents = Collections.synchronizedList(new ArrayList<>());
            final AtomicInteger recycledCount = new AtomicInteger();
            final AtomicInteger segARelease = new AtomicInteger();
            final AtomicInteger segBRelease = new AtomicInteger();

            final CommandEncoder enc1 = CommandEncoder.create();
            enc1.recordExternal(new RecordingMergedCommand("c1_0", mergedEvents), RenderQueueReplaySessionTest::discardCommand);
            enc1.recordExternal(new RecordingMergedCommand("c1_1", mergedEvents), RenderQueueReplaySessionTest::discardCommand);
            final CommandSegment seg1 = enc1.seal(recycledCount::incrementAndGet);

            final CommandSegment emptySeg = CommandEncoder.create().seal(recycledCount::incrementAndGet);

            final CommandEncoder enc2 = CommandEncoder.create();
            enc2.recordExternal(new RecordingMergedCommand("c2_0", mergedEvents), RenderQueueReplaySessionTest::discardCommand);
            enc2.appendSegment(namedSegment("chunkSegA", segARelease));
            final CommandSegment seg2 = enc2.seal(recycledCount::incrementAndGet);

            final CommandEncoder enc3 = CommandEncoder.create();
            enc3.appendSegment(namedSegment("chunkSegB", segBRelease));
            enc3.recordExternal(new RecordingMergedCommand("c3_0", mergedEvents), RenderQueueReplaySessionTest::discardCommand);
            final CommandSegment seg3 = enc3.seal(recycledCount::incrementAndGet);

            queue.submitSegment(seg1);
            queue.submitSegment(emptySeg);
            queue.submitSegment(seg2);
            queue.submitSegment(seg3);
            // 验证 RenderFrame 仅按引用保存非空命令段，未把内部命令展平拷贝进 entries。
            assertEquals(3, queue.currentFrame().commandCount());

            queue.swapFramesAndSync();
            queue.swapFramesAndSync();

            assertEquals(
                    List.of(
                            "c1_0(H=true,T=false)",
                            "c1_1(H=false,T=false)",
                            "c2_0(H=false,T=true)",
                            "c3_0(H=true,T=true)"),
                    new ArrayList<>(mergedEvents));
            assertEquals(
                    List.of("seg:chunkSegA", "seg:chunkSegB", "ensureLegacy"),
                    new ArrayList<>(session.events));
            assertEquals(1, segARelease.get());
            assertEquals(1, segBRelease.get());
            assertEquals(4, recycledCount.get());
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void continuationOwnsCompletionAndDetachesFromRecycledFrameAcrossMultipleSuspends() throws Exception {
        // 容量为 1 的帧池迫使挂起归还后的 RenderFrame 立即被下一帧复用，验证续跑绝不读取回池帧数据。
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(1), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final RecordingReplaySession session = new RecordingReplaySession();
        queue.setReplaySession(session);
        try {
            final FrameFence fence = new FrameFence();
            final CountDownLatch firstAttemptEntered = new CountDownLatch(1);
            final AtomicInteger preCount = new AtomicInteger();
            final AtomicInteger suspendCount = new AtomicInteger();
            final AtomicInteger tailSegRelease = new AtomicInteger();
            final AtomicInteger segReleased = new AtomicInteger();

            final CommandEncoder encoder = CommandEncoder.create();
            encoder.recordExternal((GlCommand) () -> {
                preCount.incrementAndGet();
                session.events.add("f0:pre");
            }, RenderQueueReplaySessionTest::discardCommand);
            encoder.recordExternal((GlCommand) () -> {
                final int attempt = suspendCount.incrementAndGet();
                firstAttemptEntered.countDown();
                if (attempt <= 2 || !fence.isSignaled()) {
                    throw SuspendFrameException.INSTANCE;
                }
                session.events.add("f0:resumed");
            }, RenderQueueReplaySessionTest::discardCommand);
            encoder.appendSegment(namedSegment("f0:tailSeg", tailSegRelease));
            encoder.recordExternal((GlCommand) () -> session.events.add("f0:tailCmd"),
                    RenderQueueReplaySessionTest::discardCommand);
            final CommandSegment compositeSeg = encoder.seal(segReleased::incrementAndGet);
            queue.submitSegment(compositeSeg);
            final CompletableFuture<@Nullable Void> frame0Completion = queue.currentFrame().completionFuture();
            queue.swapFrames();

            assertTrue(firstAttemptEntered.await(5, TimeUnit.SECONDS));
            // 挂起期间原帧 completion 不得提前完成。
            assertFalse(frame0Completion.isDone());

            // 立即录制并提交新一帧，迫使 FramePool 复用刚归还的 RenderFrame，并等待新一帧确定执行完毕。
            final CountDownLatch frame1Executed = new CountDownLatch(1);
            queue.submit(() -> {
                session.events.add("f1:cmd");
                frame1Executed.countDown();
            });
            queue.swapFrames();
            assertTrue(frame1Executed.await(5, TimeUnit.SECONDS));
            assertFalse(frame0Completion.isDone());

            fence.signal();
            frame0Completion.get(5, TimeUnit.SECONDS);

            assertEquals(1, preCount.get());
            assertTrue(suspendCount.get() >= 3);
            assertEquals(1, tailSegRelease.get());
            assertEquals(1, segReleased.get());
            assertTrue(session.events.contains("f0:pre"));
            assertTrue(session.events.contains("f0:resumed"));
            assertTrue(session.events.contains("seg:f0:tailSeg"));
            assertTrue(session.events.contains("f0:tailCmd"));
            assertTrue(session.events.contains("f1:cmd"));
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void continuationTailFailurePropagatesToSwapSyncAndDiscardsRemainingResourcesExactlyOnce() throws Exception {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final RecordingReplaySession session = new RecordingReplaySession();
        queue.setReplaySession(session);
        try {
            final FrameFence fence = new FrameFence();
            final FrameFence attachedFence = new FrameFence();
            final CountDownLatch suspended = new CountDownLatch(1);
            final List<String> events = Collections.synchronizedList(new ArrayList<>());
            final TrackingDiscardableCommand beforeSuspend = new TrackingDiscardableCommand("before", events);
            final TrackingDiscardableCommand afterFailInSeg = new TrackingDiscardableCommand("afterInSeg", events);
            final AtomicInteger tailSegRelease = new AtomicInteger();
            final AtomicInteger segReleased = new AtomicInteger();
            final RuntimeException tailFailure = new IllegalStateException("continuation tail boom");

            final CommandEncoder encoder = CommandEncoder.create();
            encoder.recordExternal(beforeSuspend, RenderQueueReplaySessionTest::discardCommand);
            encoder.recordExternal((GlCommand) () -> {
                suspended.countDown();
                if (!fence.isSignaled()) {
                    throw SuspendFrameException.INSTANCE;
                }
            }, RenderQueueReplaySessionTest::discardCommand);
            encoder.recordExternal((GlCommand) () -> {
                throw tailFailure;
            }, RenderQueueReplaySessionTest::discardCommand);
            encoder.recordExternal(afterFailInSeg, RenderQueueReplaySessionTest::discardCommand);
            final CommandSegment compositeSeg = encoder.seal(segReleased::incrementAndGet);
            queue.currentFrame().addFence(attachedFence);
            queue.submitSegment(compositeSeg);
            queue.submitSegment(namedSegment("neverRunSeg", tailSegRelease));
            queue.swapFramesAndSync();

            assertTrue(suspended.await(5, TimeUnit.SECONDS));
            fence.signal();

            final IllegalStateException thrown = assertThrows(IllegalStateException.class, queue::swapFramesAndSync);
            assertEquals(tailFailure, thrown.getCause());
            assertTrue(attachedFence.isSignaled());
            assertEquals(1, beforeSuspend.executeCount.get());
            assertEquals(0, beforeSuspend.discardCount.get());
            assertEquals(0, afterFailInSeg.executeCount.get());
            assertEquals(1, afterFailInSeg.discardCount.get());
            assertEquals(1, tailSegRelease.get());
            assertEquals(1, segReleased.get());
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void shutdownDiscardsSuspendedContinuationRemainingItemsAndFailsCompletion() throws Exception {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch suspended = new CountDownLatch(1);
        final FrameFence attachedFence = new FrameFence();
        final TrackingDiscardableCommand preCmd = new TrackingDiscardableCommand("pre", events);
        final TrackingDiscardableCommand postCmd = new TrackingDiscardableCommand("post", events);
        final AtomicInteger postSegRelease = new AtomicInteger();
        final AtomicInteger segReleased = new AtomicInteger();

        final CommandEncoder encoder = CommandEncoder.create();
        encoder.recordExternal(preCmd, RenderQueueReplaySessionTest::discardCommand);
        encoder.recordExternal((GlCommand) () -> {
            suspended.countDown();
            throw SuspendFrameException.INSTANCE;
        }, RenderQueueReplaySessionTest::discardCommand);
        encoder.recordExternal(postCmd, RenderQueueReplaySessionTest::discardCommand);
        encoder.appendSegment(namedSegment("postSeg", postSegRelease));
        final CommandSegment compositeSeg = encoder.seal(segReleased::incrementAndGet);
        queue.currentFrame().addFence(attachedFence);
        queue.submitSegment(compositeSeg);
        final CompletableFuture<@Nullable Void> completion = queue.currentFrame().completionFuture();
        queue.swapFrames();

        assertTrue(suspended.await(5, TimeUnit.SECONDS));
        queue.shutdown();

        assertThrows(Exception.class, () -> completion.get(5, TimeUnit.SECONDS));
        assertTrue(attachedFence.isSignaled());
        assertEquals(1, preCmd.executeCount.get());
        assertEquals(0, preCmd.discardCount.get());
        assertEquals(0, postCmd.executeCount.get());
        assertEquals(1, postCmd.discardCount.get());
        assertEquals(1, postSegRelease.get());
        assertEquals(1, segReleased.get());
    }

    @Test
    void subsumesRedundantFlushBeforePresentationFenceOrDuplicateFlush() {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        final FlushGlCommand flush = new FlushGlCommand(() -> events.add("flush"));
        final GlCommand present = new GlCommand() {

            @Override
            public void execute() {
                events.add("present");
            }

            @Override
            public boolean subsumesPrecedingFlush() {
                return true;
            }

        };
        try {
            queue.submit(() -> events.add("draw1"));
            queue.submit(flush);
            queue.submit(flush);
            queue.submit(() -> events.add("draw2"));
            queue.submit(flush);
            queue.submit(new SignalFenceCommand(new FrameFence(), () -> events.add("fenceFlush")));
            queue.submit(() -> events.add("draw3"));
            queue.submit(flush);
            queue.submit(present);
            queue.swapFramesAndSync();

            queue.submit(() -> events.add("midDraw"));
            queue.submit(flush);
            queue.flushFrameSegment();
            queue.waitUncounted(() -> {});

            assertEquals(List.of(
                    "draw1",
                    "flush",
                    "draw2",
                    "fenceFlush",
                    "draw3",
                    "present",
                    "midDraw",
                    "flush"), events);
        } finally {
            queue.shutdown();
        }
    }

    @Test
    void yieldsFairExecutionLockBetweenFrameCommandsForQueuedAuxThread() throws Exception {
        final RenderQueueImpl queue = new RenderQueueImpl(
                new FramePool(4), new StallDetector(), RenderQueueImpl.GlErrorProbe.OFF, () -> 0);
        final ReentrantLock fairLock = new ReentrantLock(true);
        queue.setExecutionLock(fairLock);

        final CountDownLatch firstCommandEntered = new CountDownLatch(1);
        final CountDownLatch auxQueued = new CountDownLatch(1);
        final CountDownLatch auxAcquiredBeforeSecondCommand = new CountDownLatch(1);
        final AtomicBoolean auxRanMidFrame = new AtomicBoolean();
        final Thread auxThread = new Thread(() -> {
            try {
                if (!firstCommandEntered.await(5, TimeUnit.SECONDS)) {
                    return;
                }
                auxQueued.countDown();
                fairLock.lock();
                try {
                    auxRanMidFrame.set(true);
                    auxAcquiredBeforeSecondCommand.countDown();
                } finally {
                    fairLock.unlock();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "aux-lock-test");
        auxThread.start();
        try {
            queue.submit(() -> {
                firstCommandEntered.countDown();
                try {
                    auxQueued.await(5, TimeUnit.SECONDS);
                    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (!fairLock.hasQueuedThreads() && System.nanoTime() < deadline) {
                        Thread.onSpinWait();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            queue.submit(() -> {
                try {
                    assertTrue(auxAcquiredBeforeSecondCommand.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            queue.swapFramesAndSync();
            auxThread.join(5_000L);
            assertTrue(auxRanMidFrame.get());
        } finally {
            queue.shutdown();
        }
    }

    private static void discardCommand(final Object payload) {
        if (payload instanceof DiscardableGlCommand owned) {
            owned.discard();
        }
    }

}
