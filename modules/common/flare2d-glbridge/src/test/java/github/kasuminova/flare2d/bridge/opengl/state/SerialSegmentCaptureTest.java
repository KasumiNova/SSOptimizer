package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.GlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueueImpl;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SerialSegmentCaptureTest {
    private RenderQueueImpl queue;

    @BeforeEach
    void setUp() {
        queue = new RenderQueueImpl();
        BridgeSupport.install(queue);
        queue.swapFramesAndSync();
    }

    @AfterEach
    void tearDown() {
        BridgeSupport.uninstall();
        if (queue != null) {
            queue.shutdown();
        }
    }

    @Test
    void capturePreservesExactInterleavedOrderAndFlattensNestedComposite() {
        final List<String> executed = Collections.synchronizedList(new ArrayList<>());

        final CommandSegment parallelBefore = compositeOf(() -> executed.add("parallel-before"));
        final CommandSegment capturedSerial = BridgeSupport.captureSerialSegment(() -> {
            assertTrue(BridgeSupport.isCapturingSerialSegment());
            BridgeSupport.enqueue(() -> executed.add("serial-1"));
            final CommandEncoder nested = CommandEncoder.create();
            nested.recordExternal((GlCommand) () -> executed.add("serial-nested-a"), o -> {});
            nested.recordExternal((GlCommand) () -> executed.add("serial-nested-b"), o -> {});
            BridgeSupport.submitCommandSegment(nested.seal());
            BridgeSupport.enqueue(() -> executed.add("serial-2"));
        });
        assertFalse(BridgeSupport.isCapturingSerialSegment());
        assertNotNull(capturedSerial);

        final CommandSegment parallelAfter = compositeOf(() -> executed.add("parallel-after"));

        BridgeSupport.submitCommandSegment(parallelBefore);
        BridgeSupport.submitCommandSegment(capturedSerial);
        BridgeSupport.submitCommandSegment(parallelAfter);
        BridgeSupport.swapFrames();
        queue.wait(() -> {});

        assertEquals(
                List.of("parallel-before", "serial-1", "serial-nested-a", "serial-nested-b", "serial-2", "parallel-after"),
                executed
        );
    }

    @Test
    void emptyCaptureReturnsNullAndFailureReleasesCapturedResources() {
        final CommandSegment empty = BridgeSupport.captureSerialSegment(() -> {});
        assertNull(empty);
        assertFalse(BridgeSupport.isCapturingSerialSegment());

        final AtomicInteger discardedCommands = new AtomicInteger();
        final AtomicInteger releasedChildSegments = new AtomicInteger();
        final DiscardableGlCommand ownedCmd = new DiscardableGlCommand() {
            @Override
            public void execute() {
            }

            @Override
            public void discard() {
                discardedCommands.incrementAndGet();
            }
        };

        assertThrows(IllegalStateException.class, () -> BridgeSupport.captureSerialSegment(() -> {
            BridgeSupport.enqueue(ownedCmd);
            final CommandEncoder childEnc = CommandEncoder.create();
            childEnc.recordLegacy(() -> {});
            BridgeSupport.submitCommandSegment(childEnc.seal(releasedChildSegments::incrementAndGet));
            throw new IllegalStateException("serial-boom");
        }));

        assertFalse(BridgeSupport.isCapturingSerialSegment());
        assertEquals(1, discardedCommands.get());
        assertEquals(1, releasedChildSegments.get());
    }

    @Test
    void blockingQueryInsideCaptureFailsFastWithoutDeadlock() {
        assertThrows(IllegalStateException.class, () -> BridgeSupport.captureSerialSegment(() ->
                BridgeSupport.blockingGet(() -> 42)));
        assertFalse(BridgeSupport.isCapturingSerialSegment());
    }

    @Test
    void submittingCapturedSerialSegmentInvalidatesStateDedupAndActiveTextureInsideCapture() {
        final AtomicInteger blendExecutions = new AtomicInteger();
        final AtomicInteger activeTexExecutions = new AtomicInteger();
        final AtomicInteger afterSubmitBlend = new AtomicInteger();

        // 在捕获前记录一次正常状态，填充 StateDedup 缓存；相同参数二次提交应被去重跳过。
        BridgeSupport.enqueueState(StateDedup.TYPE_BLEND_FUNC, 770, 771, 0, 0, blendExecutions::incrementAndGet);
        BridgeSupport.enqueueState(StateDedup.TYPE_BLEND_FUNC, 770, 771, 0, 0, blendExecutions::incrementAndGet);

        // 捕获包含 activeTexture 与外部命令的串行段。
        final CommandSegment captured = BridgeSupport.captureSerialSegment(() -> {
            BridgeSupport.enqueueActiveTexture(0x84C0, activeTexExecutions::incrementAndGet);
            BridgeSupport.enqueue(() -> {});
        });
        assertNotNull(captured);
        assertTrue(captured.hasExternalEntries());

        // 捕获退出后重新建立状态缓存，再提交含外部条目的段。
        BridgeSupport.enqueueState(StateDedup.TYPE_BLEND_FUNC, 770, 771, 0, 0, blendExecutions::incrementAndGet);
        BridgeSupport.submitCommandSegment(captured);

        // 提交含外部条目的段必须令 StateDedup 失效，随后相同状态调用必须再次入队而非被跳过。
        BridgeSupport.enqueueState(StateDedup.TYPE_BLEND_FUNC, 770, 771, 0, 0, afterSubmitBlend::incrementAndGet);

        BridgeSupport.swapFrames();
        queue.wait(() -> {});

        assertEquals(2, blendExecutions.get());
        assertEquals(1, activeTexExecutions.get());
        assertEquals(1, afterSubmitBlend.get());
    }

    private static CommandSegment compositeOf(final GlCommand command) {
        final CommandEncoder enc = CommandEncoder.create();
        enc.recordExternal(command, o -> {});
        return enc.seal();
    }
}
