package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL44;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

final class StreamingRingBufferImpl implements StreamingRingBuffer {
    private static final Logger LOGGER = LogManager.getLogger(StreamingRingBufferImpl.class);
    private static final long FENCE_WAIT_SLICE_NANOS = 1_000_000_000L;
    private static final int MAX_WAIT_ATTEMPTS = 10;
    private static final int PERSISTENT_MAP_FLAGS =
            GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT;

    private final GlBackend backend;
    private final Supplier<GlCapabilitiesProfile> capabilitiesSupplier;
    private final RingOffsetAllocator<Long> allocator;
    private final List<Integer> retiredPersistentBuffers = new ArrayList<>();

    private boolean initialized;
    private boolean persistent;
    private int bufferId;
    private ByteBuffer mappedBuffer;
    private ByteBuffer fallbackScratch;
    private boolean lastUploadBoundArrayBuffer;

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

        if (persistent) {
            final int byteOffset = tryAllocatePersistentOffset(length, elementStride);
            if (byteOffset != RingOffsetAllocator.WAIT_TIMED_OUT) {
                mappedBuffer.put(byteOffset, data, offset, length);
                return new RingSlice(bufferId, byteOffset, length, byteOffset / elementStride, true);
            }
            retirePersistentAndSwitchToOrphan(length);
        }

        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        lastUploadBoundArrayBuffer = true;
        backend.bufferData(GL15.GL_ARRAY_BUFFER, length, GL15.GL_STREAM_DRAW);
        backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, data, offset, length);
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

        if (persistent) {
            final int byteOffset = tryAllocatePersistentOffset(length, elementStride);
            if (byteOffset != RingOffsetAllocator.WAIT_TIMED_OUT) {
                mappedBuffer.put(byteOffset, data, srcOffset, length);
                return new RingSlice(bufferId, byteOffset, length, byteOffset / elementStride, true);
            }
            retirePersistentAndSwitchToOrphan(length);
        }

        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        lastUploadBoundArrayBuffer = true;
        backend.bufferData(GL15.GL_ARRAY_BUFFER, length, GL15.GL_STREAM_DRAW);
        backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, data.slice(srcOffset, length));
        return new RingSlice(bufferId, 0, length, 0, false);
    }

    @Override
    public RingSlice write(final int length, final int elementStride, final BufferWriter writer) {
        Objects.requireNonNull(writer, "writer");
        if (length <= 0) {
            throw new IllegalArgumentException("length 必须大于 0: " + length);
        }
        if (elementStride < 1) {
            throw new IllegalArgumentException("elementStride 必须大于等于 1: " + elementStride);
        }

        lastUploadBoundArrayBuffer = false;
        ensureInitializedInternal();

        if (persistent) {
            final int byteOffset = tryAllocatePersistentOffset(length, elementStride);
            if (byteOffset != RingOffsetAllocator.WAIT_TIMED_OUT) {
                writer.write(mappedBuffer, byteOffset);
                return new RingSlice(bufferId, byteOffset, length, byteOffset / elementStride, true);
            }
            retirePersistentAndSwitchToOrphan(length);
        }

        final ByteBuffer scratch = ensureFallbackScratch(length);
        writer.write(scratch, 0);
        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        lastUploadBoundArrayBuffer = true;
        backend.bufferData(GL15.GL_ARRAY_BUFFER, length, GL15.GL_STREAM_DRAW);
        scratch.position(0).limit(length);
        try {
            backend.bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, scratch);
        } finally {
            scratch.clear();
        }
        return new RingSlice(bufferId, 0, length, 0, false);
    }

    @Override
    public int ensureInitialized() {
        lastUploadBoundArrayBuffer = false;
        ensureInitializedInternal();
        return bufferId;
    }

    private int tryAllocatePersistentOffset(final int length, final int elementStride) {
        final int byteOffset = allocator.tryAllocate(length, elementStride, backend::fenceSync, this::waitAndDeleteSync);
        if (byteOffset == RingOffsetAllocator.OVERFLOW) {
            throw new IllegalArgumentException(
                    "单次上传长度超过持久环形缓冲单段容量: length=" + length
                            + ", stride=" + elementStride
                            + ", segmentSize=" + allocator.segmentSizeBytes()
            );
        }
        return byteOffset;
    }

    /**
     * Fence 等待超时后绝不覆写原有持久映射区间：保留旧持久缓冲至销毁或上下文重建，切换新可变缓冲走 orphan 上传。
     */
    private void retirePersistentAndSwitchToOrphan(final int requestBytes) {
        final int retiredId = bufferId;
        LOGGER.error(
                "持久环形缓冲等待 GPU Fence 超时（bufferId={}，requestBytes={}，totalBytes={}），已废弃该持久缓冲并切换至安全 orphan 上传路径",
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
        bufferId = fallbackBuffer;
    }

    private ByteBuffer ensureFallbackScratch(final int requiredBytes) {
        if (fallbackScratch != null && fallbackScratch.capacity() >= requiredBytes) {
            return fallbackScratch;
        }
        int next = fallbackScratch == null ? Math.max(4096, requiredBytes) : fallbackScratch.capacity() * 2;
        while (next < requiredBytes) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : requiredBytes;
        }
        fallbackScratch = ByteBuffer.allocateDirect(next).order(ByteOrder.nativeOrder());
        return fallbackScratch;
    }

    private void ensureInitializedInternal() {
        if (initialized) {
            return;
        }
        final GlCapabilitiesProfile caps = Objects.requireNonNullElse(capabilitiesSupplier.get(), GlCapabilitiesProfile.UNKNOWN);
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
                initialized = true;
                return;
            }
            LOGGER.warn("持久映射缓冲返回 null，回退到 orphan + glBufferSubData 路径");
            // 不可变存储无法调用 glBufferData，销毁后新建可变缓冲用于兼容路径。
            backend.deleteBuffer(created);
            final int fallbackBuffer = backend.createBuffer();
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, fallbackBuffer);
            backend.bufferData(GL15.GL_ARRAY_BUFFER, allocator.totalSizeBytes(), GL15.GL_STREAM_DRAW);
            bufferId = fallbackBuffer;
            mappedBuffer = null;
            persistent = false;
            initialized = true;
            return;
        }

        backend.bufferData(GL15.GL_ARRAY_BUFFER, allocator.totalSizeBytes(), GL15.GL_STREAM_DRAW);
        bufferId = created;
        mappedBuffer = null;
        persistent = false;
        initialized = true;
    }

    private boolean waitAndDeleteSync(final Long sync) {
        if (sync == null || sync == 0L) {
            return true;
        }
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
        return allocator.totalSizeBytes();
    }

    @Override
    public boolean lastUploadBoundArrayBuffer() {
        return lastUploadBoundArrayBuffer;
    }

    @Override
    public void onContextRecreated() {
        initialized = false;
        persistent = false;
        bufferId = 0;
        mappedBuffer = null;
        lastUploadBoundArrayBuffer = false;
        retiredPersistentBuffers.clear();
        allocator.reset();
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
        mappedBuffer = null;
        persistent = false;
        initialized = false;
        lastUploadBoundArrayBuffer = false;
    }
}
