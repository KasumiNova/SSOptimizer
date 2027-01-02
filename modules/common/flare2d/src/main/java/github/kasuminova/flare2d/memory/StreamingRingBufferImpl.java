package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.ssoptimizer.util.buffer.ResizableDirectBuffer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL44;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

final class StreamingRingBufferImpl implements StreamingRingBuffer {

    private static final Logger LOGGER = LogManager.getLogger(StreamingRingBufferImpl.class);

    private static final long FENCE_WAIT_SLICE_NANOS = 1_000_000_000L;
    private static final int  MAX_WAIT_ATTEMPTS      = 10;
    private static final int  PERSISTENT_MAP_FLAGS   = GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT;
    private static final int  UNSYNC_MAP_FLAGS       = GL30.GL_MAP_WRITE_BIT | GL30.GL_MAP_UNSYNCHRONIZED_BIT;

    private final GlBackend backend;

    private final Supplier<GlCapabilitiesProfile> capabilitiesSupplier;
    private final RingOffsetAllocator<Long>       allocator;

    private final Supplier<Long>  fenceFactory = this::createFenceCounted;
    private final Predicate<Long> fenceWaiter  = this::waitAndDeleteSync;

    private final List<Integer> retiredPersistentBuffers = new ArrayList<>();

    private GlCapabilitiesProfile activeCapabilities = GlCapabilitiesProfile.UNKNOWN;

    private boolean initialized;
    private boolean persistent;
    private int     bufferId;

    private @Nullable ByteBuffer mappedBuffer;

    private final ResizableDirectBuffer fallbackScratch = new ResizableDirectBuffer();

    private boolean      lastUploadBoundArrayBuffer;
    private volatile int dynamicBufferCapacity;
    private int          dynamicWriteCursor;
    private boolean      unsynchronizedMapAvailable;
    private boolean      unsynchronizedMapFallbackLogged;
    private int          lastDynamicSliceOffset;
    private boolean      lastDynamicOrphaned;

    private long          statUploadedBytes;
    private long          statWraps;
    private long          statFencesCreated;
    private long          statFenceWaitNs;
    private volatile long peakAllocatedBytes;

    StreamingRingBufferImpl(final GlBackend backend,
                            final Supplier<GlCapabilitiesProfile> capabilitiesSupplier,
                            final int totalCapacityBytes,
                            final int segmentCount) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.capabilitiesSupplier = Objects.requireNonNull(capabilitiesSupplier, "capabilitiesSupplier");
        if (segmentCount < 1) {
            throw new IllegalArgumentException("segmentCount 必须大于等于 1: " + segmentCount);
        }
        final int segmentSize = totalCapacityBytes / segmentCount;
        if (segmentSize <= 0) {
            throw new IllegalArgumentException(
                    "totalCapacityBytes 至少应为 segmentCount 字节: total=" + totalCapacityBytes + ", segments=" + segmentCount
            );
        }
        this.allocator = new RingOffsetAllocator<>(segmentSize, segmentCount);
    }

    @Override
    public RingSlice upload(final byte[] data, final int offset, final int length) {
        return upload(data, offset, length, 1);
    }

    @Override
    public RingSlice upload(final byte[] data, final int offset, final int length, final int elementStride) {
        Objects.requireNonNull(data, "data");
        if (offset < 0 || length <= 0 || offset > data.length - length) {
            throw new IndexOutOfBoundsException("offset=" + offset + ", length=" + length + ", data.length=" + data.length);
        }
        if (elementStride < 1) {
            throw new IllegalArgumentException("elementStride 必须大于等于 1: " + elementStride);
        }

        lastUploadBoundArrayBuffer = false;
        ensureInitializedInternal();
        statUploadedBytes += length;

        if (persistent) {
            final int byteOffset = tryAllocatePersistentOffset(length, elementStride);
            if (byteOffset != RingOffsetAllocator.WAIT_TIMED_OUT) {
                Objects.requireNonNull(mappedBuffer).put(byteOffset, data, offset, length);
                return new RingSlice(bufferId, byteOffset, length, byteOffset / elementStride, true);
            }
            retirePersistentAndSwitchToOrphan(length);
        }

        final ByteBuffer mapped = tryBeginUnsyncMap(length, elementStride);
        if (mapped != null) {
            try {
                mapped.put(0, data, offset, length);
            } finally {
                backend.unmapBuffer(GL15.GL_ARRAY_BUFFER);
            }
            final int alignedOffset = lastDynamicSliceOffset;
            dynamicWriteCursor = alignedOffset + length;
            return new RingSlice(bufferId, alignedOffset, length, alignedOffset / elementStride, false);
        }

        ensureOrphanedForSubData();
        backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, data, offset, length);
        dynamicWriteCursor = length;
        return new RingSlice(bufferId, 0, length, 0, false);
    }

    @Override
    public RingSlice upload(final ByteBuffer data, final int srcOffset, final int length, final int elementStride) {
        Objects.requireNonNull(data, "data");
        if (srcOffset < 0 || length <= 0 || srcOffset > data.capacity() - length) {
            throw new IndexOutOfBoundsException(
                    "srcOffset=" + srcOffset + ", length=" + length + ", capacity=" + data.capacity()
            );
        }
        if (elementStride < 1) {
            throw new IllegalArgumentException("elementStride 必须大于等于 1: " + elementStride);
        }

        lastUploadBoundArrayBuffer = false;
        ensureInitializedInternal();
        statUploadedBytes += length;

        if (persistent) {
            final int byteOffset = tryAllocatePersistentOffset(length, elementStride);
            if (byteOffset != RingOffsetAllocator.WAIT_TIMED_OUT) {
                Objects.requireNonNull(mappedBuffer).put(byteOffset, data, srcOffset, length);
                return new RingSlice(bufferId, byteOffset, length, byteOffset / elementStride, true);
            }
            retirePersistentAndSwitchToOrphan(length);
        }

        final ByteBuffer mapped = tryBeginUnsyncMap(length, elementStride);
        if (mapped != null) {
            try {
                mapped.put(0, data, srcOffset, length);
            } finally {
                backend.unmapBuffer(GL15.GL_ARRAY_BUFFER);
            }
            final int alignedOffset = lastDynamicSliceOffset;
            dynamicWriteCursor = alignedOffset + length;
            return new RingSlice(bufferId, alignedOffset, length, alignedOffset / elementStride, false);
        }

        ensureOrphanedForSubData();
        if (data.isDirect()) {
            backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, data.slice(srcOffset, length));
        } else {
            final ByteBuffer scratch = ensureFallbackScratch(length);
            scratch.put(0, data, srcOffset, length);
            scratch.position(0).limit(length);
            try {
                backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, scratch);
            } finally {
                scratch.clear();
            }
        }
        dynamicWriteCursor = length;
        return new RingSlice(bufferId, 0, length, 0, false);
    }

    @Override
    public RingSlice write(final int length, final int elementStride, final BufferWriter writer) {
        return Objects.requireNonNull(writeInternal(length, elementStride, writer, null));
    }

    @Override
    public void write(final int length, final int elementStride, final BufferWriter writer, final RingSliceCursor out) {
        Objects.requireNonNull(out, "out");
        writeInternal(length, elementStride, writer, out);
    }

    private @Nullable RingSlice writeInternal(final int length, final int elementStride,
                                              final BufferWriter writer, final @Nullable RingSliceCursor out) {
        Objects.requireNonNull(writer, "writer");
        if (length <= 0) {
            throw new IllegalArgumentException("length 必须大于 0: " + length);
        }
        if (elementStride < 1) {
            throw new IllegalArgumentException("elementStride 必须大于等于 1: " + elementStride);
        }

        lastUploadBoundArrayBuffer = false;
        ensureInitializedInternal();
        statUploadedBytes += length;

        if (persistent) {
            final int byteOffset = tryAllocatePersistentOffset(length, elementStride);
            if (byteOffset != RingOffsetAllocator.WAIT_TIMED_OUT) {
                writer.write(Objects.requireNonNull(mappedBuffer), byteOffset);
                return writeResult(out, bufferId, byteOffset, length, byteOffset / elementStride, true);
            }
            retirePersistentAndSwitchToOrphan(length);
        }

        final ByteBuffer mapped = tryBeginUnsyncMap(length, elementStride);
        if (mapped != null) {
            try {
                writer.write(mapped, 0);
            } finally {
                backend.unmapBuffer(GL15.GL_ARRAY_BUFFER);
            }
            final int alignedOffset = lastDynamicSliceOffset;
            dynamicWriteCursor = alignedOffset + length;
            return writeResult(out, bufferId, alignedOffset, length, alignedOffset / elementStride, false);
        }

        final ByteBuffer scratch = ensureFallbackScratch(length);
        writer.write(scratch, 0);
        ensureOrphanedForSubData();
        scratch.position(0).limit(length);
        try {
            backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, scratch);
        } finally {
            scratch.clear();
        }
        dynamicWriteCursor = length;
        return writeResult(out, bufferId, 0, length, 0, false);
    }

    private static @Nullable RingSlice writeResult(final @Nullable RingSliceCursor out, final int bufferId, final int byteOffset,
                                                   final int length, final int baseElement, final boolean persistent) {
        if (out != null) {
            out.set(bufferId, byteOffset, length, baseElement, persistent);
            return null;
        }
        return new RingSlice(bufferId, byteOffset, length, baseElement, persistent);
    }

    @Override
    public int ensureInitialized() {
        lastUploadBoundArrayBuffer = false;
        ensureInitializedInternal();
        return bufferId;
    }

    private int tryAllocatePersistentOffset(final int length, final int elementStride) {
        final int byteOffset = allocator.tryAllocate(length, elementStride, fenceFactory, fenceWaiter);
        if (byteOffset == RingOffsetAllocator.OVERFLOW) {
            throw new IllegalArgumentException(
                    "单次上传长度超过持久环形缓冲单段容量: length=" + length
                            + ", stride=" + elementStride
                            + ", segmentSize=" + allocator.segmentSizeBytes()
            );
        }
        return byteOffset;
    }

    private Long createFenceCounted() {
        statWraps++;
        statFencesCreated++;
        return backend.fenceSync();
    }

    static int alignUp(final int cursor, final int stride) {
        if (cursor <= 0 || stride <= 1) {
            return Math.max(0, cursor);
        }
        final int remainder = cursor % stride;
        if (remainder == 0) {
            return cursor;
        }
        final long aligned = (long) cursor + (stride - remainder);
        return aligned > Integer.MAX_VALUE ? -1 : (int) aligned;
    }

    static int growDynamicCapacity(final int currentCapacity, final int requiredBytes) {
        int next = currentCapacity > 0 ? currentCapacity : requiredBytes;
        while (next < requiredBytes) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : requiredBytes;
        }
        return next;
    }

    private @Nullable ByteBuffer tryBeginUnsyncMap(final int length, final int elementStride) {
        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        lastUploadBoundArrayBuffer = true;
        lastDynamicOrphaned = false;
        int alignedOffset = alignUp(dynamicWriteCursor, elementStride);
        if (length > dynamicBufferCapacity) {
            dynamicBufferCapacity = growDynamicCapacity(dynamicBufferCapacity, length);
            recordAllocatedPeak(dynamicBufferCapacity);
            backend.bufferData(GL15.GL_ARRAY_BUFFER, dynamicBufferCapacity, GL15.GL_STREAM_DRAW);
            dynamicWriteCursor = 0;
            alignedOffset = 0;
            lastDynamicOrphaned = true;
            statWraps++;
        }
        if (!unsynchronizedMapAvailable) {
            return null;
        }
        if (alignedOffset < 0 || alignedOffset > dynamicBufferCapacity - length) {
            backend.bufferData(GL15.GL_ARRAY_BUFFER, dynamicBufferCapacity, GL15.GL_STREAM_DRAW);
            dynamicWriteCursor = 0;
            alignedOffset = 0;
            lastDynamicOrphaned = true;
            statWraps++;
        }
        final ByteBuffer mapped = backend.mapBufferRange(GL15.GL_ARRAY_BUFFER, alignedOffset, length, UNSYNC_MAP_FLAGS);
        if (mapped != null) {
            lastDynamicSliceOffset = alignedOffset;
            return mapped.order(ByteOrder.nativeOrder());
        }
        if (!unsynchronizedMapFallbackLogged) {
            unsynchronizedMapFallbackLogged = true;
            LOGGER.warn(
                    "glMapBufferRange(GL_MAP_UNSYNCHRONIZED_BIT) 返回 null（bufferId={}，offset={}，length={}），改用固定容量 orphan + glBufferSubData 上传",
                    bufferId, alignedOffset, length
            );
        }
        unsynchronizedMapAvailable = false;
        return null;
    }

    private void ensureOrphanedForSubData() {
        if (!lastDynamicOrphaned) {
            backend.bufferData(GL15.GL_ARRAY_BUFFER, dynamicBufferCapacity, GL15.GL_STREAM_DRAW);
            dynamicWriteCursor = 0;
            lastDynamicOrphaned = true;
            statWraps++;
        }
    }

    // Fence 等待超时后不覆写原有持久映射区间，保留旧持久缓冲至销毁或上下文重建，并切换新可变缓冲。
    private void retirePersistentAndSwitchToOrphan(final int requestBytes) {
        final int retiredId = bufferId;
        LOGGER.error(
                "持久环形缓冲等待 GPU Fence 超时（bufferId={}，requestBytes={}，totalBytes={}），已废弃该持久缓冲并切换至动态 VBO 上传路径",
                retiredId, requestBytes, allocator.totalSizeBytes()
        );
        allocator.reset(sync -> {
            if (sync != null && sync != 0L) {
                backend.deleteSync(sync);
            }
        });
        if (retiredId != 0) {
            retiredPersistentBuffers.add(retiredId);
        }
        mappedBuffer = null;
        persistent = false;
        final int fallbackBuffer = backend.createBuffer();
        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, fallbackBuffer);
        lastUploadBoundArrayBuffer = true;
        final int initialCapacity = allocator.totalSizeBytes();
        backend.bufferData(GL15.GL_ARRAY_BUFFER, initialCapacity, GL15.GL_STREAM_DRAW);
        bufferId = fallbackBuffer;
        dynamicBufferCapacity = initialCapacity;
        dynamicWriteCursor = 0;
        unsynchronizedMapAvailable = activeCapabilities.gl31();
        unsynchronizedMapFallbackLogged = false;
    }

    private ByteBuffer ensureFallbackScratch(final int requiredBytes) {
        return fallbackScratch.ensureCapacity(Math.max(4096, requiredBytes));
    }

    private void recordAllocatedPeak(final long bytes) {
        if (bytes > peakAllocatedBytes) {
            peakAllocatedBytes = bytes;
        }
    }

    private void ensureInitializedInternal() {
        if (initialized) {
            return;
        }
        recordAllocatedPeak(allocator.totalSizeBytes());
        final GlCapabilitiesProfile caps = Objects.requireNonNullElse(capabilitiesSupplier.get(), GlCapabilitiesProfile.UNKNOWN);
        activeCapabilities = caps;
        final int created = backend.createBuffer();
        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, created);
        lastUploadBoundArrayBuffer = true;

        if (caps.bufferStorage()) {
            final ByteBuffer mapped;
            try {
                backend.bufferStorage(GL15.GL_ARRAY_BUFFER, allocator.totalSizeBytes(), PERSISTENT_MAP_FLAGS);
                mapped = backend.mapBufferRange(GL15.GL_ARRAY_BUFFER, 0L, allocator.totalSizeBytes(), PERSISTENT_MAP_FLAGS);
            } catch (RuntimeException | Error e) {
                backend.deleteBuffer(created);
                throw e;
            }
            if (mapped != null) {
                bufferId = created;
                mappedBuffer = mapped.order(ByteOrder.nativeOrder());
                persistent = true;
                dynamicBufferCapacity = 0;
                dynamicWriteCursor = 0;
                unsynchronizedMapAvailable = false;
                unsynchronizedMapFallbackLogged = false;
                initialized = true;
                return;
            }
            LOGGER.warn("持久映射缓冲返回 null，改用动态 VBO 上传路径");
            // 不可变存储无法调用 glBufferData，销毁后新建可变缓冲。
            backend.deleteBuffer(created);
            final int fallbackBuffer = backend.createBuffer();
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, fallbackBuffer);
            final int initialCapacity = allocator.totalSizeBytes();
            backend.bufferData(GL15.GL_ARRAY_BUFFER, initialCapacity, GL15.GL_STREAM_DRAW);
            bufferId = fallbackBuffer;
            mappedBuffer = null;
            persistent = false;
            dynamicBufferCapacity = initialCapacity;
            dynamicWriteCursor = 0;
            unsynchronizedMapAvailable = caps.gl31();
            unsynchronizedMapFallbackLogged = false;
            initialized = true;
            return;
        }

        final int initialCapacity = allocator.totalSizeBytes();
        backend.bufferData(GL15.GL_ARRAY_BUFFER, initialCapacity, GL15.GL_STREAM_DRAW);
        bufferId = created;
        mappedBuffer = null;
        persistent = false;
        dynamicBufferCapacity = initialCapacity;
        dynamicWriteCursor = 0;
        unsynchronizedMapAvailable = caps.gl31();
        unsynchronizedMapFallbackLogged = false;
        initialized = true;
    }

    private boolean waitAndDeleteSync(final Long sync) {
        if (sync == null || sync == 0L) {
            return true;
        }
        final long waitStart = System.nanoTime();
        try {
            int flags = GL32.GL_SYNC_FLUSH_COMMANDS_BIT;
            for (int attempt = 0; attempt < MAX_WAIT_ATTEMPTS; attempt++) {
                final int status = backend.clientWaitSync(sync, flags, FENCE_WAIT_SLICE_NANOS);
                if (status == GL32.GL_ALREADY_SIGNALED || status == GL32.GL_CONDITION_SATISFIED) {
                    return true;
                }
                if (status == GL32.GL_WAIT_FAILED) {
                    LOGGER.error("glClientWaitSync 返回 GL_WAIT_FAILED (sync={}, bufferId={})", sync, bufferId);
                    throw new IllegalStateException("GPU Fence 等待返回 GL_WAIT_FAILED: sync=" + sync + ", bufferId=" + bufferId);
                }
                flags = 0;
            }
            LOGGER.error("等待 GPU Fence 达到最大重试上限超时 (sync={}, bufferId={}, attempts={})", sync, bufferId, MAX_WAIT_ATTEMPTS);
            return false;
        } finally {
            statFenceWaitNs += Math.max(0L, System.nanoTime() - waitStart);
            backend.deleteSync(sync);
        }
    }

    @Override
    public int bufferId() {
        return bufferId;
    }

    @Override
    public boolean isPersistent() {
        return persistent;
    }

    @Override
    public int segmentSizeBytes() {
        return allocator.segmentSizeBytes();
    }

    @Override
    public int segmentCount() {
        return allocator.segmentCount();
    }

    @Override
    public int capacityBytes() {
        return Math.max(allocator.totalSizeBytes(), dynamicBufferCapacity);
    }

    @Override
    public boolean lastUploadBoundArrayBuffer() {
        return lastUploadBoundArrayBuffer;
    }

    @Override
    public long peakAllocatedBytes() {
        return Math.max(peakAllocatedBytes, capacityBytes());
    }

    @Override
    public void drainUploadStats(final long @Nullable [] outFourLongs) {
        if (outFourLongs != null && outFourLongs.length >= 4) {
            outFourLongs[0] = statUploadedBytes;
            outFourLongs[1] = statWraps;
            outFourLongs[2] = statFencesCreated;
            outFourLongs[3] = statFenceWaitNs;
        }
        statUploadedBytes = 0L;
        statWraps = 0L;
        statFencesCreated = 0L;
        statFenceWaitNs = 0L;
    }

    @Override
    public void onContextRecreated() {
        activeCapabilities = GlCapabilitiesProfile.UNKNOWN;
        initialized = false;
        persistent = false;
        bufferId = 0;
        mappedBuffer = null;
        lastUploadBoundArrayBuffer = false;
        dynamicBufferCapacity = 0;
        dynamicWriteCursor = 0;
        unsynchronizedMapAvailable = false;
        unsynchronizedMapFallbackLogged = false;
        lastDynamicSliceOffset = 0;
        lastDynamicOrphaned = false;
        retiredPersistentBuffers.clear();
        allocator.reset();
        fallbackScratch.close();
    }

    @Override
    public void close() {
        allocator.reset(sync -> {
            if (sync != null && sync != 0L) {
                backend.deleteSync(sync);
            }
        });
        for (int i = 0; i < retiredPersistentBuffers.size(); i++) {
            final int retired = retiredPersistentBuffers.get(i);
            if (retired != 0) {
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, retired);
                backend.unmapBuffer(GL15.GL_ARRAY_BUFFER);
                backend.deleteBuffer(retired);
            }
        }
        retiredPersistentBuffers.clear();
        if (bufferId != 0) {
            if (persistent) {
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
                backend.unmapBuffer(GL15.GL_ARRAY_BUFFER);
            }
            backend.deleteBuffer(bufferId);
            bufferId = 0;
        }
        activeCapabilities = GlCapabilitiesProfile.UNKNOWN;
        mappedBuffer = null;
        fallbackScratch.close();
        persistent = false;
        initialized = false;
        lastUploadBoundArrayBuffer = false;
        dynamicBufferCapacity = 0;
        dynamicWriteCursor = 0;
        unsynchronizedMapAvailable = false;
        unsynchronizedMapFallbackLogged = false;
        lastDynamicSliceOffset = 0;
        lastDynamicOrphaned = false;
    }

}
