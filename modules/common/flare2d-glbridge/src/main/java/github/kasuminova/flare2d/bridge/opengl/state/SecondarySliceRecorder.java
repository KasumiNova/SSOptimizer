package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.GlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.ProbeSiteCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import org.apache.log4j.Logger;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 单船或单段次级命令切片，在工作线程独占写入池化的 Flare2D {@link CommandEncoder}；
 * 汇合后经 {@link #detachSegment()} 零拷贝移交只读 {@link CommandSegment}，由渲染线程消费或丢弃后自动归还编码器池。
 */
public final class SecondarySliceRecorder {
    private static final Logger LOGGER = Logger.getLogger(SecondarySliceRecorder.class);
    private static final CommandEncoderPool ENCODER_POOL = new CommandEncoderPool(1024, 32, 0, 0);
    private static final Consumer<Object> GL_COMMAND_DISCARDER = SecondarySliceRecorder::discardCommand;

    private CommandEncoder encoder;
    private final RenderFrame dedupFrame = new RenderFrame();
    private final SimulatedGlState.SliceStateDelta stateDelta = new SimulatedGlState.SliceStateDelta();
    private boolean fallback;
    private String fallbackReason;

    public RenderFrame dedupFrame() {
        return dedupFrame;
    }

    public SimulatedGlState.SliceStateDelta stateDelta() {
        return stateDelta;
    }

    public int submitAndGetSeq(final GlCommand command) {
        Objects.requireNonNull(command, "command");
        ensureEncoder().recordExternal(command, GL_COMMAND_DISCARDER);
        return dedupFrame.nextSliceCommitSeq();
    }

    public int submitSegmentAndGetSeq(final CommandSegment segment) {
        Objects.requireNonNull(segment, "segment");
        ensureEncoder().appendSegment(segment);
        return dedupFrame.nextSliceCommitSeq();
    }

    public boolean isEmpty() {
        return encoder == null || encoder.isEmpty();
    }

    public boolean isFallback() {
        return fallback;
    }

    public String fallbackReason() {
        return fallbackReason;
    }

    public void markFallback(final String reason) {
        this.fallback = true;
        this.fallbackReason = reason;
    }

    public void reset() {
        discardRecordedCommands();
        stateDelta.reset();
        fallback = false;
        fallbackReason = null;
    }

    /**
     * 封口并剥离当前已录制的只读 {@link CommandSegment}；切片为空时归还空闲编码器并返回 {@code null}。
     * 返回非空命令段后，底层编码器与条目所有权完整转移给调用方。
     */
    public CommandSegment detachSegment() {
        final CommandEncoder current = encoder;
        encoder = null;
        fallback = false;
        fallbackReason = null;
        if (current == null) {
            return null;
        }
        if (current.isEmpty()) {
            ENCODER_POOL.releaseUnused(current);
            return null;
        }
        return ENCODER_POOL.sealToPool(current);
    }

    /** 切片未提交或中止回退时，安全释放所有一次性命令与嵌套 Flare2D 命令段持有的资源，并归还编码器。 */
    public void discardRecordedCommands() {
        final CommandEncoder current = encoder;
        if (current == null) {
            return;
        }
        encoder = null;
        if (current.isEmpty()) {
            ENCODER_POOL.releaseUnused(current);
            return;
        }
        final CommandSegment segment = ENCODER_POOL.sealToPool(current);
        segment.release();
    }

    private CommandEncoder ensureEncoder() {
        if (encoder == null) {
            encoder = ENCODER_POOL.acquire();
        }
        return encoder;
    }

    public static void discardCommand(final Object payload) {
        if (payload instanceof GlCommand command
                && ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
            try {
                owned.discard();
            } catch (Throwable failure) {
                LOGGER.error("[SSOptimizer] 释放中止次级切片中的 GL 命令资源失败", failure);
            }
        }
    }
}
