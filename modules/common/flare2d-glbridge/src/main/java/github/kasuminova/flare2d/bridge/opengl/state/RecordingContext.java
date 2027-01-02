package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.batch.ClientPointerState;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStreamBufferPool;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import github.kasuminova.flare2d.command.CommandEncoder;
import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;

/**
 * 每个生产者线程独占使用，主线程可在帧内缓存实例。
 */
public final class RecordingContext {

    public final Thread owner = Thread.currentThread();

    public final ClientPointerState pointerState   = new ClientPointerState();
    public final StateDedup         stateDedup     = new StateDedup();
    public final SimulatedGlState   simulatedState = new SimulatedGlState();

    /**
     * 声明必须先于 vertexStream；渲染线程单生产者、当前录制线程单消费者。
     */
    public final SpscArrayQueue<byte[]> returnedVertexBuffers = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
    public final VertexStream           vertexStream          = new VertexStream(returnedVertexBuffers);

    /**
     * 与当前 aux 提交纪元不一致时，必须屏障再同步仿真状态。
     */
    public long    auxStateEpoch;
    public long    lastFlushedFrameSubmitSeq = -1L;
    public int     lastFlushedCommitSeq      = -1;
    public boolean vertexStreamStartsOpen;

    public @Nullable RenderFrame dedupFrame;
    public @Nullable Object      displayListContextToken;

    /**
     * 置位后当前线程的 bridge GL 调用直接原生执行，不再进入渲染队列。
     */
    public boolean auxNative;

    /**
     * 非空时主线程将传统命令与子命令段录进该复合编码器，用于与并行编码重叠并按序拼接。
     */
    public @Nullable CommandEncoder serialCaptureEncoder;

    /**
     * 置位时当前线程正在捕获可复用软件列表片段。
     */
    public boolean recordingRetainedList;
    public int     retainedListStartPos;
    public int     retainedListStartStateSeq;
    public int     retainedListStartMatrixSeq;
    public int     retainedListStartTexSeq;
    public int     retainedListStartSpriteCount;
    public boolean retainedListUncacheable;

    public @Nullable Object activeRetainedListToken;

    public boolean isRecordingDisplayList() {
        Object token = displayListContextToken;
        if (token == null) {
            return false;
        }
        if (token == BridgeSupport.mainGlContextToken()) {
            return true;
        }
        displayListContextToken = null;
        return false;
    }

}
