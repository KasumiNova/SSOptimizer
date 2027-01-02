package github.kasuminova.flare2d;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.parallel.FrozenFramePlan;
import github.kasuminova.flare2d.parallel.OrderedSlotBatch;
import github.kasuminova.flare2d.parallel.SlotState;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.stride.JobScheduler;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FrozenFramePlanTest {

    private static final int INSTANCE_STRIDE = 16;

    private static RenderPipelineDescriptor testPipelineDescriptor() {
        final VertexLayout layout = VertexLayout.builder(INSTANCE_STRIDE)
                .floatAttribute(0, 2, 0, 1)
                .floatAttribute(1, 1, 8, 1)
                .floatAttribute(2, 1, 12, 1)
                .build();
        return RenderPipelineDescriptor.builder("parallel_sprite")
                .shader(ShaderSource.of("sprite", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                .vertexLayout(layout)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(4)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.DISABLED)
                .alphaTestMode(AlphaTestMode.DISABLED)
                .textureSlotCount(4)
                .texSlotAttributeByteOffset(12)
                .build();
    }

    private record FrozenSpriteItem(int id, int textureId, float x, float y, boolean empty, long artificialDelayNanos) {
    }

    @Test
    void parallelFrozenEncodingUnderRandomCompletionOrderMatchesSerialBitwiseAndRecyclesEncoders() {
        final Random random = new Random(0x2026_1227L);
        final int itemCount = 32;
        final List<FrozenSpriteItem> items = new ArrayList<>(itemCount);
        for (int i = 0; i < itemCount; i++) {
            final boolean empty = (i % 7 == 0);
            final int texId = 100 + (i % 4);
            final long delayNanos = (itemCount - i) * 5_000L + random.nextInt(40_000);
            items.add(new FrozenSpriteItem(i, texId, i * 10.0f, -i * 3.5f, empty, delayNanos));
        }

        final byte[] serialUploadedBytes;
        final int serialDrawCount;
        final FakeGlBackend serialBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost serialHost = FlareGlHost.create(serialBackend, 65536, 4)) {
            final RenderPipeline pipeline = serialHost.registerPipeline(testPipelineDescriptor());
            final CommandEncoderPool pool = new CommandEncoderPool(16);
            final ReplaySession session = serialHost.replaySession();
            for (final FrozenSpriteItem item : items) {
                final CommandSegment seg = encodeSpriteItem(pool, pipeline, item);
                if (seg != null) {
                    session.executeSegment(seg);
                }
            }
            session.ensureLegacy();
            assertEquals(0, pool.borrowedCount());
            serialDrawCount = serialBackend.drawCalls.size();
            serialUploadedBytes = copyBufferBytes(
                    Objects.requireNonNull(serialBackend.buffers.get(serialHost.streamingBuffer().bufferId())));
        }

        final FakeGlBackend parallelBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost parallelHost = FlareGlHost.create(parallelBackend, 65536, 4);
             JobScheduler scheduler = JobScheduler.builder()
                     .name("Test-FrozenPlan-Random")
                     .workerCount(4)
                     .daemon(true)
                     .build()) {
            final RenderPipeline pipeline = parallelHost.registerPipeline(testPipelineDescriptor());
            final CommandEncoderPool pool = new CommandEncoderPool(16);
            final ReplaySession session = parallelHost.replaySession();

            try (FrozenFramePlan<FrozenSpriteItem, CommandSegment> plan = new FrozenFramePlan<>(
                    scheduler,
                    2,
                    item -> encodeSpriteItem(pool, pipeline, item),
                    session::executeSegment,
                    CommandSegment::release)) {
                for (final FrozenSpriteItem item : items) {
                    plan.enqueueFrozen(item);
                }
                plan.finish();
            }
            session.ensureLegacy();

            assertEquals(0, pool.borrowedCount());
            assertTrue(pool.idleCount() > 0);
            assertEquals(serialDrawCount, parallelBackend.drawCalls.size());
            assertEquals(1, parallelBackend.drawCalls.size());
            final byte[] parallelUploadedBytes = copyBufferBytes(
                    Objects.requireNonNull(parallelBackend.buffers.get(parallelHost.streamingBuffer().bufferId())));
            assertArrayEquals(serialUploadedBytes, parallelUploadedBytes);
        }
    }

    @Test
    void interleavedMainBarrierRunsOnceInOrderSeesPrefixAndMutatesSubsequentFrozenExtraction() {
        final List<String> published = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger sharedEntityState = new AtomicInteger(10);
        final AtomicInteger callbackInvocations = new AtomicInteger();
        final AtomicInteger futureEncodedBeforeCallback = new AtomicInteger();

        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-FrozenPlan-Barrier")
                .workerCount(4)
                .daemon(true)
                .build();
             FrozenFramePlan<String, String> plan = new FrozenFramePlan<>(
                     scheduler,
                     2,
                     snapshot -> {
                         if (snapshot.startsWith("after:")) {
                             futureEncodedBeforeCallback.incrementAndGet();
                         }
                         return "encoded(" + snapshot + ")";
                     },
                     published::add,
                     ignored -> {})) {
            plan.enqueueFrozen("before:0:" + sharedEntityState.get());
            plan.enqueueFrozen("before:1:" + sharedEntityState.get());
            plan.executeMainBarrier(() -> {
                callbackInvocations.incrementAndGet();
                assertEquals(List.of("encoded(before:0:10)", "encoded(before:1:10)"), new ArrayList<>(published));
                assertEquals(0, futureEncodedBeforeCallback.get());
                sharedEntityState.set(99);
                published.add("callback:2");
            });
            plan.enqueueFrozen("after:3:" + sharedEntityState.get());
            plan.enqueueFrozen("after:4:" + sharedEntityState.get());
            plan.finish();
        }

        assertEquals(1, callbackInvocations.get());
        assertEquals(
                List.of(
                        "encoded(before:0:10)",
                        "encoded(before:1:10)",
                        "callback:2",
                        "encoded(after:3:99)",
                        "encoded(after:4:99)"
                ),
                published
        );
    }

    @Test
    void orderedSlotBatchEnforcesSingleTerminalTransitionAndReleasesRemainingOnce() {
        final OrderedSlotBatch<AtomicInteger> batch = new OrderedSlotBatch<>(4);
        final int s0 = batch.reserveSlot();
        final int s1 = batch.reserveSlot();
        final int s2 = batch.reserveSlot();
        final AtomicInteger p0 = new AtomicInteger();
        batch.completeReady(s0, p0);
        batch.completeEmpty(s1);
        assertEquals(SlotState.READY, batch.state(s0));
        assertEquals(SlotState.EMPTY, batch.state(s1));
        assertEquals(SlotState.PENDING, batch.state(s2));
        assertThrows(IllegalStateException.class, () -> batch.completeEmpty(s0));
        batch.cancelPending();
        assertEquals(SlotState.CANCELLED, batch.state(s2));
        assertThrows(IllegalStateException.class, () -> batch.completeReady(s2, new AtomicInteger()));
        batch.releaseRemaining(AtomicInteger::incrementAndGet, null);
        assertEquals(1, p0.get());
        assertNull(batch.takePayload(s0));
    }

    @Test
    void encoderPoolRejectsDuplicateOrSealedUnusedRelease() {
        final CommandEncoderPool pool = new CommandEncoderPool(4);
        final CommandEncoder enc1 = pool.acquire();
        assertEquals(1, pool.borrowedCount());
        pool.releaseUnused(enc1);
        assertEquals(0, pool.borrowedCount());
        assertThrows(IllegalStateException.class, () -> pool.releaseUnused(enc1));

        final CommandEncoder enc2 = pool.acquire();
        final CommandSegment seg = pool.sealToPool(enc2);
        assertThrows(IllegalStateException.class, () -> pool.releaseUnused(enc2));
        seg.release();
        assertEquals(0, pool.borrowedCount());
    }

    @Test
    void strictModeAggregatesFailuresAndRecyclesAllUnpublishedEncoders() {
        final CommandEncoderPool pool = new CommandEncoderPool(8);
        final RuntimeException boom2 = new IllegalStateException("slot 2 boom");
        final RuntimeException boom4 = new IllegalArgumentException("slot 4 boom");
        final List<CommandSegment> publishedOnFail = new ArrayList<>();
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-FrozenPlan-Fail")
                .workerCount(4)
                .daemon(true)
                .build()) {
            final IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> {
                try (FrozenFramePlan<Integer, CommandSegment> plan = new FrozenFramePlan<>(
                        scheduler,
                        2,
                        idx -> {
                            final CommandEncoder enc = pool.acquire();
                            if (idx == 2) {
                                pool.releaseUnused(enc);
                                throw boom2;
                            }
                            if (idx == 4) {
                                pool.releaseUnused(enc);
                                throw boom4;
                            }
                            enc.recordLegacy(() -> {});
                            return pool.sealToPool(enc);
                        },
                        publishedOnFail::add,
                        CommandSegment::release)) {
                    for (int i = 0; i < 6; i++) {
                        plan.enqueueFrozen(i);
                    }
                    plan.finish();
                }
            });
            assertEquals(boom2, thrown);
            assertEquals(1, boom2.getSuppressed().length);
            assertEquals(boom4, boom2.getSuppressed()[0]);
            assertTrue(publishedOnFail.isEmpty());
            assertEquals(0, pool.borrowedCount());
        }
    }

    @Test
    void publishFailureReleasesCurrentAndRemainingPayloadsExactlyOnce() {
        final AtomicInteger[] releaseCounts = new AtomicInteger[5];
        for (int i = 0; i < releaseCounts.length; i++) {
            releaseCounts[i] = new AtomicInteger();
        }
        final List<Integer> publishedOk = new ArrayList<>();
        final RuntimeException publishBoom = new IllegalStateException("publish boom at 2");
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-FrozenPlan-PublishFail")
                .workerCount(2)
                .daemon(true)
                .build()) {
            final IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> {
                try (FrozenFramePlan<Integer, Integer> plan = new FrozenFramePlan<>(
                        scheduler,
                        2,
                        idx -> idx,
                        idx -> {
                            if (idx == 2) {
                                throw publishBoom;
                            }
                            publishedOk.add(idx);
                        },
                        idx -> releaseCounts[idx].incrementAndGet())) {
                    for (int i = 0; i < 5; i++) {
                        plan.enqueueFrozen(i);
                    }
                    plan.finish();
                }
            });
            assertEquals(publishBoom, thrown);
        }
        assertEquals(List.of(0, 1), publishedOk);
        assertEquals(0, releaseCounts[0].get());
        assertEquals(0, releaseCounts[1].get());
        assertEquals(1, releaseCounts[2].get());
        assertEquals(1, releaseCounts[3].get());
        assertEquals(1, releaseCounts[4].get());
    }

    @Test
    void slotFallbackRunsInOriginalOrderWithoutDroppingReadySiblings() {
        final List<String> fallbackOrder = new ArrayList<>();
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-FrozenPlan-Fallback")
                .workerCount(2)
                .daemon(true)
                .build();
             FrozenFramePlan<Integer, String> plan = new FrozenFramePlan<>(
                     scheduler,
                     2,
                     idx -> {
                         if (idx == 1) {
                             throw new IllegalStateException("fallback me");
                         }
                         return "ok:" + idx;
                     },
                     fallbackOrder::add,
                     ignored -> {},
                     (idx, err) -> fallbackOrder.add("fallback:" + idx))) {
            for (int i = 0; i < 4; i++) {
                plan.enqueueFrozen(i);
            }
            plan.finish();
        }
        assertEquals(List.of("ok:0", "fallback:1", "ok:2", "ok:3"), fallbackOrder);
    }

    private static @Nullable CommandSegment encodeSpriteItem(final CommandEncoderPool pool,
                                                             final RenderPipeline pipeline,
                                                             final FrozenSpriteItem item) {
        if (item.artificialDelayNanos() > 0L) {
            LockSupport.parkNanos(item.artificialDelayNanos());
        }
        if (item.empty()) {
            return null;
        }
        final CommandEncoder enc = pool.acquire();
        try {
            enc.drawInstanced(pipeline, null, item.textureId(), 1, (dst, off) -> {
                dst.putFloat(off, item.x());
                dst.putFloat(off + 4, item.y());
                dst.putFloat(off + 8, (float) item.id());
                dst.putFloat(off + 12, -1.0f);
            });
            return pool.sealToPool(enc);
        } catch (Throwable failure) {
            pool.releaseUnused(enc);
            throw failure;
        }
    }

    private static byte[] copyBufferBytes(final ByteBuffer buf) {
        final byte[] out = new byte[buf.capacity()];
        buf.get(0, out);
        return out;
    }

}
