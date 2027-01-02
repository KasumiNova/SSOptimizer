package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.function.Consumer;

/**
 * 以逐线程暂存缓冲绕过 LWJGL2 的固定容量检查，并保持调用方缓冲的 position 不变。
 */
public final class GetBufferFill {

    private static final int    STAGING_ELEMENTS = 16;
    private static final long[] ZERO_LONGS       = new long[STAGING_ELEMENTS];

    private static final ThreadLocal<StagingBuffers> STAGING = ThreadLocal.withInitial(StagingBuffers::new);

    private GetBufferFill() {
    }

    private static final class StagingBuffers {

        final ByteBuffer   bytes;
        final IntBuffer    ints;
        final FloatBuffer  floats;
        final DoubleBuffer doubles;
        final LongBuffer   longs;

        StagingBuffers() {
            final ByteBuffer raw = DirectBufferPool.allocatePermanent(STAGING_ELEMENTS * Long.BYTES);
            this.bytes = raw;
            this.ints = raw.asIntBuffer();
            this.floats = raw.asFloatBuffer();
            this.doubles = raw.asDoubleBuffer();
            this.longs = raw.asLongBuffer();
        }

        void zeroAll() {
            longs.clear();
            longs.put(0, ZERO_LONGS, 0, STAGING_ELEMENTS);
        }

    }

    private static void checkStagingCapacity(final int minElements) {
        if (minElements > STAGING_ELEMENTS) {
            throw new IllegalArgumentException("[SSOptimizer] GetBufferFill 暂存容量不足: minElements="
                    + minElements + " > " + STAGING_ELEMENTS);
        }
    }

    public static void fillInts(final IntBuffer params, final int minElements,
                                final Consumer<IntBuffer> realCall) {
        if (params == null || params.remaining() >= minElements) {
            realCall.accept(params);
            return;
        }
        checkStagingCapacity(minElements);
        final StagingBuffers buffers = STAGING.get();
        buffers.zeroAll();
        final IntBuffer staging = buffers.ints;
        staging.clear().limit(STAGING_ELEMENTS);
        realCall.accept(staging);
        final int count = Math.min(params.remaining(), STAGING_ELEMENTS);
        if (count > 0) {
            staging.clear();
            params.put(params.position(), staging, 0, count);
        }
    }

    public static void fillFloats(final FloatBuffer params, final int minElements,
                                  final Consumer<FloatBuffer> realCall) {
        if (params == null || params.remaining() >= minElements) {
            realCall.accept(params);
            return;
        }
        checkStagingCapacity(minElements);
        final StagingBuffers buffers = STAGING.get();
        buffers.zeroAll();
        final FloatBuffer staging = buffers.floats;
        staging.clear().limit(STAGING_ELEMENTS);
        realCall.accept(staging);
        final int count = Math.min(params.remaining(), STAGING_ELEMENTS);
        if (count > 0) {
            staging.clear();
            params.put(params.position(), staging, 0, count);
        }
    }

    public static void fillBooleans(final ByteBuffer params, final int minElements,
                                    final Consumer<ByteBuffer> realCall) {
        if (params == null || params.remaining() >= minElements) {
            realCall.accept(params);
            return;
        }
        checkStagingCapacity(minElements);
        final StagingBuffers buffers = STAGING.get();
        buffers.zeroAll();
        final ByteBuffer staging = buffers.bytes;
        staging.clear().limit(STAGING_ELEMENTS);
        realCall.accept(staging);
        final int count = Math.min(params.remaining(), STAGING_ELEMENTS);
        if (count > 0) {
            staging.clear();
            params.put(params.position(), staging, 0, count);
        }
    }

    public static void fillDoubles(final DoubleBuffer params, final int minElements,
                                   final Consumer<DoubleBuffer> realCall) {
        if (params == null || params.remaining() >= minElements) {
            realCall.accept(params);
            return;
        }
        checkStagingCapacity(minElements);
        final StagingBuffers buffers = STAGING.get();
        buffers.zeroAll();
        final DoubleBuffer staging = buffers.doubles;
        staging.clear().limit(STAGING_ELEMENTS);
        realCall.accept(staging);
        final int count = Math.min(params.remaining(), STAGING_ELEMENTS);
        if (count > 0) {
            staging.clear();
            params.put(params.position(), staging, 0, count);
        }
    }

    public static void fillLongs(final LongBuffer params, final int minElements,
                                 final Consumer<LongBuffer> realCall) {
        if (params == null || params.remaining() >= minElements) {
            realCall.accept(params);
            return;
        }
        checkStagingCapacity(minElements);
        final StagingBuffers buffers = STAGING.get();
        buffers.zeroAll();
        final LongBuffer staging = buffers.longs;
        staging.clear().limit(STAGING_ELEMENTS);
        realCall.accept(staging);
        final int count = Math.min(params.remaining(), STAGING_ELEMENTS);
        if (count > 0) {
            staging.clear();
            params.put(params.position(), staging, 0, count);
        }
    }

}
