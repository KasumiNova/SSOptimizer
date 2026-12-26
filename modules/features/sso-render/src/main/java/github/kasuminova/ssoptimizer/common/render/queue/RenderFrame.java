package github.kasuminova.ssoptimizer.common.render.queue;

import github.kasuminova.flare2d.command.CommandSegment;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 单帧提交容器，按严格逻辑顺序保存异构条目（传统 {@link GlCommand}、只读切片 {@link GlCommandChunk} 与 Flare2D {@link CommandSegment}）。
 */
public final class RenderFrame {
    static final int DEFAULT_COMMAND_CAPACITY = 10;

    private List<Object>     entries;
    private final int        initialCommandCapacity;
    private List<FrameFence> fences = new ArrayList<>();
    private CompletableFuture<Void> completion = new CompletableFuture<>();
    /** 任何命令、切片或命令段插入都会递增，供录制侧判断状态去重是否仍然相邻。 */
    private volatile int commitSeq;
    private long sequence = -1;

    public RenderFrame() {
        this(DEFAULT_COMMAND_CAPACITY);
    }

    RenderFrame(final int initialCommandCapacity) {
        this.initialCommandCapacity = initialCommandCapacity;
        this.entries = new ArrayList<>(initialCommandCapacity);
    }

    int commandCapacity() {
        return initialCommandCapacity;
    }

    public synchronized void add(GlCommand command) {
        Objects.requireNonNull(command, "command");
        entries.add(command);
        commitSeq++;
    }

    public synchronized int addAndGetSeq(GlCommand command) {
        Objects.requireNonNull(command, "command");
        entries.add(command);
        return ++commitSeq;
    }

    public synchronized int addSegmentAndGetSeq(final CommandSegment segment) {
        Objects.requireNonNull(segment, "segment");
        entries.add(segment);
        return ++commitSeq;
    }

    /** 调用方必须持有 RenderQueueImpl.frameLock，由该锁保证互斥与可见性。 */
    int addUnlocked(GlCommand command) {
        Objects.requireNonNull(command, "command");
        entries.add(command);
        return ++commitSeq;
    }

    /** 调用方必须持有 RenderQueueImpl.frameLock，按引用无展平追加一段只读命令切片。 */
    int addChunkUnlocked(final GlCommandChunk chunk) {
        Objects.requireNonNull(chunk, "chunk");
        entries.add(chunk);
        commitSeq += chunk.size();
        return commitSeq;
    }

    /** 调用方必须持有 RenderQueueImpl.frameLock，按逻辑位置追加一条只读 {@link CommandSegment}。 */
    int addSegmentUnlocked(final CommandSegment segment) {
        Objects.requireNonNull(segment, "segment");
        entries.add(segment);
        return ++commitSeq;
    }

    /** 仅用于 SecondarySliceRecorder 本地独占的状态去重令牌递增，不经过渲染队列锁。 */
    public int nextSliceCommitSeq() {
        return ++commitSeq;
    }

    public int commitSeq() {
        return commitSeq;
    }

    void assignSequence(final long sequence) {
        this.sequence = sequence;
    }

    public long sequence() {
        return sequence;
    }

    public synchronized void addFence(FrameFence fence) {
        fences.add(fence);
    }

    /** 提交后仅渲染线程遍历，提交通道负责建立异构条目列表的可见性。 */
    List<Object> entries() {
        return entries;
    }

    public List<FrameFence> fences() {
        return fences;
    }

    public synchronized int commandCount() {
        return entries.size();
    }

    /** 必须在提交帧前捕获；帧归还池后 reset 会换发 Future。 */
    synchronized CompletableFuture<Void> completionFuture() {
        return completion;
    }

    void complete() {
        completion.complete(null);
    }

    void completeExceptionally(Throwable failure) {
        completion.completeExceptionally(failure);
    }

    /**
     * 挂起续跑时将当前帧的条目列表、fence 列表与完成凭证所有权完全移交给续跑任务，
     * 并为当前帧换发全新空容器，确保归还帧池后的复用绝不触碰续跑任务数据。
     */
    synchronized void detachStateForContinuation() {
        entries = new ArrayList<>(initialCommandCapacity);
        fences = new ArrayList<>();
        completion = new CompletableFuture<>();
    }

    synchronized void reset() {
        entries.clear();
        fences.clear();
        completion = new CompletableFuture<>();
    }
}
