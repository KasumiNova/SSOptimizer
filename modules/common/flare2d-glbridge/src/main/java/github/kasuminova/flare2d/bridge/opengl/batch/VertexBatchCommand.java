package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.MergedBatchCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.Consumer;

public final class VertexBatchCommand implements MergedBatchCommand, DiscardableGlCommand {

    private static final VertexArrayBatch VERTEX_ARRAYS = new VertexArrayBatch();

    public static void onExternalGlStateChange() {
        VERTEX_ARRAYS.onExternalStateChange();
    }

    public static void onContextRecreated() {
        VERTEX_ARRAYS.onContextRecreated();
    }

    /**
     * 快照由调用方独占捕获，不从顶点流池借用缓冲。
     */
    public static VertexBatchCommand owned(final Consumer<VertexSink> draw) {
        return new VertexBatchCommand(draw);
    }

    private final @Nullable Consumer<VertexSink> owned;

    private byte @Nullable [] data;

    private int     length;
    private boolean immediate;

    private @Nullable SpscArrayQueue<byte[]> returnTo;

    public VertexBatchCommand() {
        this(null);
    }

    private VertexBatchCommand(final @Nullable Consumer<VertexSink> owned) {
        this.owned = owned;
    }

    /**
     * 开放图元段或 display list 编译期间必须逐指令回放，避免共享顶点缓冲被按指针捕获。
     */
    public static boolean requiresImmediateReplay(final boolean immediateFlag) {
        return immediateFlag || BridgeSupport.isCompilingDisplayList();
    }

    public void setData(byte[] data, int length, boolean immediate,
                        @Nullable SpscArrayQueue<byte[]> returnTo) {
        this.data = data;
        this.length = length;
        this.immediate = immediate;
        this.returnTo = returnTo;
    }

    /**
     * display list 编译期间禁止排干数组合并器，避免将陈旧 current 值和共享缓冲捕获进列表。
     */
    public static boolean shouldDrainVertexArraysBeforeImmediate() {
        return !BridgeSupport.isCompilingDisplayList();
    }

    @Override
    public void execute() {
        executeMerged(true, true);
    }

    @Override
    public void executeMerged(final boolean runHead, final boolean runTail) {
        try {
            if (requiresImmediateReplay(immediate)) {
                if (!runHead && shouldDrainVertexArraysBeforeImmediate()) {
                    VERTEX_ARRAYS.finishReplay();
                    VERTEX_ARRAYS.executeGl();
                }
                BridgeSupport.flareHost().replaySession().ensureLegacy();
                replay(ImmediateVertexSink.INSTANCE);
                if (runTail) {
                    VERTEX_ARRAYS.onExternalStateChange();
                } else {
                    VERTEX_ARRAYS.startReplay();
                }
                return;
            }
            if (runHead) {
                VERTEX_ARRAYS.startReplay();
            }
            replay(VERTEX_ARRAYS);
            if (runTail) {
                VERTEX_ARRAYS.finishReplay();
                VERTEX_ARRAYS.executeGl();
            } else if (VERTEX_ARRAYS.shouldFlushIntermediate()) {
                VERTEX_ARRAYS.finishReplay();
                VERTEX_ARRAYS.executeGl();
                VERTEX_ARRAYS.startReplay();
            }
        } finally {
            if (owned == null) {
                final byte[] buf = data;
                final SpscArrayQueue<byte[]> inbox = returnTo;
                data = null;
                returnTo = null;
                length = 0;
                immediate = false;
                if (buf != null) {
                    BridgeSupport.releaseVertexStreamBuffer(buf, inbox);
                }
                BridgeSupport.releaseVertexBatch(this);
            }
        }
    }

    @Override
    public void discard() {
        if (owned != null) {
            return;
        }
        final byte[] buf = this.data;
        this.data = null;
        this.returnTo = null;
        this.length = 0;
        this.immediate = false;
        if (buf != null) {
            // 丢弃路径可能发生在非所属录制线程，必须归还全局池，不得跨线程写入 SpscArrayQueue。
            BridgeSupport.releaseVertexStreamBuffer(buf, null);
        }
        BridgeSupport.releaseVertexBatch(this);
    }

    private void replay(final VertexSink sink) {
        if (owned == null) {
            VertexStream.replayBody(Objects.requireNonNull(data), length, sink);
        } else {
            owned.accept(sink);
        }
    }

    public int length() {
        return length;
    }

    public byte @Nullable [] data() {
        return data;
    }

    public boolean immediate() {
        return immediate;
    }

}
