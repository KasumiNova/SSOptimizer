package github.kasuminova.flare2d.bridge.opengl.state;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * 通用 OpenGL 对象句柄异步预取池（支持 Buffer / Texture / VAO / FBO / RBO / Sampler）。
 * 渲染线程批量生成并校验非零句柄；支持按需懒激活，未曾使用过的对象类型不会在帧尾主动触发驱动调用。
 */
final class GlIdStash {
    private final String glCallName;
    private final int batchSize;
    private final int lowWater;
    private final boolean lazyActivate;
    private final IntSupplier realSingleGen;
    private final Consumer<IntBuffer> realBatchGen;
    private final IntSupplier glErrorSupplier;
    private final ThreadLocal<IntBuffer> scratch;

    private volatile ConcurrentLinkedQueue<Integer> stash = new ConcurrentLinkedQueue<>();
    private volatile AtomicInteger stashCount = new AtomicInteger();
    private volatile AtomicBoolean refillQueued = new AtomicBoolean();
    private volatile boolean activated;

    GlIdStash(final String glCallName,
              final int batchSize,
              final int lowWater,
              final boolean lazyActivate,
              final IntSupplier realSingleGen,
              final Consumer<IntBuffer> realBatchGen,
              final IntSupplier glErrorSupplier) {
        this.glCallName = glCallName;
        this.batchSize = batchSize;
        this.lowWater = lowWater;
        this.lazyActivate = lazyActivate;
        this.activated = !lazyActivate;
        this.realSingleGen = realSingleGen;
        this.realBatchGen = realBatchGen;
        this.glErrorSupplier = glErrorSupplier;
        this.scratch = ThreadLocal.withInitial(
                () -> ByteBuffer.allocateDirect(batchSize * Integer.BYTES)
                        .order(ByteOrder.nativeOrder()).asIntBuffer());
    }

    int acquireSingle() {
        BridgeSupport.rejectBlockingInSecondarySliceInternal();
        if (BridgeSupport.recordingContext().auxNative) {
            return BridgeSupport.callWithSharedContextLock(realSingleGen::getAsInt);
        }
        activated = true;
        final ConcurrentLinkedQueue<Integer> currentStash = stash;
        final AtomicInteger currentCount = stashCount;
        final Integer stashed = currentStash.poll();
        if (stashed != null) {
            if (currentCount.decrementAndGet() < lowWater) {
                scheduleAsyncRefill();
            }
            return stashed;
        }
        final int[] generated = generateBatchBlocking(batchSize);
        for (int i = 1; i < generated.length; i++) {
            currentStash.add(generated[i]);
            currentCount.incrementAndGet();
        }
        return generated[0];
    }

    /** 绝对写入 out[base .. base + count)，保持 LWJGL2 不推进 position 的语义。 */
    void acquireInto(final IntBuffer out, final int base, final int count) {
        BridgeSupport.rejectBlockingInSecondarySliceInternal();
        if (count <= 0) {
            return;
        }
        if (BridgeSupport.recordingContext().auxNative) {
            BridgeSupport.runWithSharedContextLock(() -> {
                realBatchGen.accept(out);
                validateIds(out, base, count);
            });
            return;
        }
        activated = true;
        if (count > batchSize) {
            BridgeSupport.blockingWaitResource(() -> {
                realBatchGen.accept(out);
                validateIds(out, base, count);
            });
            return;
        }
        final ConcurrentLinkedQueue<Integer> currentStash = stash;
        final AtomicInteger currentCount = stashCount;
        int filled = 0;
        while (filled < count) {
            final Integer stashed = currentStash.poll();
            if (stashed == null) {
                break;
            }
            currentCount.decrementAndGet();
            out.put(base + filled, stashed);
            filled++;
        }
        if (filled >= count) {
            if (currentCount.get() < lowWater) {
                scheduleAsyncRefill();
            }
            return;
        }
        final int[] generated = generateBatchBlocking(batchSize);
        int idx = 0;
        while (filled < count && idx < generated.length) {
            out.put(base + filled, generated[idx]);
            filled++;
            idx++;
        }
        for (int i = idx; i < generated.length; i++) {
            currentStash.add(generated[i]);
            currentCount.incrementAndGet();
        }
        if (currentCount.get() < lowWater) {
            scheduleAsyncRefill();
        }
    }

    void refillIfLowOnRenderThread() {
        if (!activated) {
            return;
        }
        final ConcurrentLinkedQueue<Integer> currentStash = stash;
        final AtomicInteger currentCount = stashCount;
        if (currentCount.get() >= lowWater) {
            return;
        }
        final int[] generated = new int[batchSize];
        final IntBuffer ids = acquireScratch(batchSize);
        realBatchGen.accept(ids);
        ids.get(0, generated, 0, batchSize);
        validateIds(generated);
        for (final int id : generated) {
            currentStash.add(id);
            currentCount.incrementAndGet();
        }
    }

    void reset() {
        stash = new ConcurrentLinkedQueue<>();
        stashCount = new AtomicInteger();
        refillQueued = new AtomicBoolean();
        activated = !lazyActivate;
    }

    private void scheduleAsyncRefill() {
        final var q = BridgeSupport.installedQueue();
        if (q == null || q.isRenderThread()) {
            return;
        }
        final AtomicBoolean flag = refillQueued;
        if (flag.compareAndSet(false, true)) {
            try {
                BridgeSupport.enqueue(() -> {
                    try {
                        refillIfLowOnRenderThread();
                    } finally {
                        flag.set(false);
                    }
                });
            } catch (RuntimeException | Error e) {
                flag.set(false);
                throw e;
            }
        }
    }

    private int[] generateBatchBlocking(final int size) {
        return BridgeSupport.blockingGetResource(() -> {
            final IntBuffer ids = acquireScratch(size);
            realBatchGen.accept(ids);
            final int[] batch = new int[size];
            ids.get(0, batch, 0, size);
            validateIds(batch);
            return batch;
        });
    }

    private IntBuffer acquireScratch(final int count) {
        IntBuffer buf = scratch.get();
        if (buf.capacity() < count) {
            buf = ByteBuffer.allocateDirect(count * Integer.BYTES)
                    .order(ByteOrder.nativeOrder()).asIntBuffer();
            scratch.set(buf);
        }
        buf.clear().limit(count);
        return buf;
    }

    private void validateIds(final IntBuffer ids, final int base, final int count) {
        int invalidCount = 0;
        int firstInvalidIndex = -1;
        for (int i = 0; i < count; i++) {
            if (ids.get(base + i) >= 1) {
                continue;
            }
            if (firstInvalidIndex < 0) {
                firstInvalidIndex = i;
            }
            invalidCount++;
        }
        if (invalidCount > 0) {
            throwInvalidIds(invalidCount, count, firstInvalidIndex);
        }
    }

    private void validateIds(final int[] batch) {
        int invalidCount = 0;
        int firstInvalidIndex = -1;
        for (int i = 0; i < batch.length; i++) {
            if (batch[i] >= 1) {
                continue;
            }
            if (firstInvalidIndex < 0) {
                firstInvalidIndex = i;
            }
            invalidCount++;
        }
        if (invalidCount > 0) {
            throwInvalidIds(invalidCount, batch.length, firstInvalidIndex);
        }
    }

    private void throwInvalidIds(final int invalidCount, final int totalCount, final int firstInvalidIndex) {
        throw new IllegalStateException(String.format(
                "[SSOptimizer] 真实 %s 批发出 %d/%d 个无效 id（首个下标 %d，glGetError=0x%08X）。"
                        + "GL 上下文疑似异常（驱动故障或上下文丢失），拒绝分发死 id。",
                glCallName, invalidCount, totalCount, firstInvalidIndex, glErrorSupplier.getAsInt()));
    }
}
