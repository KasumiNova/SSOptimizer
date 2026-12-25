package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.ssoptimizer.bridge.batch.ClientPointerState;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStream;
import github.kasuminova.ssoptimizer.bridge.batch.VertexStreamBufferPool;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import org.jctools.queues.SpscArrayQueue;

/** 每个生产者线程独占使用，主线程可在帧内缓存实例。 */
public final class RecordingContext {
    public final Thread owner = Thread.currentThread();
    public final ClientPointerState pointerState = new ClientPointerState();
    public final int[] framebufferBinding = new int[1];
    /** 声明必须先于 vertexStream；渲染线程单生产者、当前录制线程单消费者。 */
    public final SpscArrayQueue<byte[]> returnedVertexBuffers =
            new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
    public final VertexStream vertexStream = new VertexStream(returnedVertexBuffers);
    public final StateDedup stateDedup = new StateDedup();
    public final SimulatedGlState simulatedState = new SimulatedGlState();
    /** 与当前 aux 提交纪元不一致时，必须屏障再同步仿真状态。 */
    public long auxStateEpoch;
    public long auxResyncSeq = -1;
    public RenderFrame dedupFrame;
    public boolean vertexStreamStartsOpen;
    public Object displayListContextToken;
    /** 置位后当前线程的 bridge GL 调用直接原生执行，不再进入渲染队列。 */
    public boolean auxNative;
    /** 非空时当前线程处于并行次级切片录制模式，所有命令写入该切片而非主渲染队列。 */
    public SecondarySliceRecorder sliceRecorder;
    /** 置位时当前线程正在捕获 Ship jitter 片段，武器伤害贴花跳过渲染并记录流式可复用区间。 */
    public boolean recordingJitterCapture;
    public int jitterCaptureStartPos;
    public boolean jitterCaptureUncacheable;
    public Object activeJitterToken;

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
