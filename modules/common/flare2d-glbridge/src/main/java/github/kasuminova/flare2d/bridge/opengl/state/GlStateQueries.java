package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL33;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 统一路由 64 位与索引化 OpenGL 状态查询至 {@link SimulatedGlState}，未命中时阻塞回填。
 */
public final class GlStateQueries {

    @FunctionalInterface
    public interface FloatSupplier { float getAsFloat(); }

    @FunctionalInterface
    public interface BindBuffersRangeAction {

        void execute(int target, int first, int count,
                     @Nullable IntBuffer buffers, @Nullable PointerBuffer offsets, @Nullable PointerBuffer sizes);

    }

    private GlStateQueries() {
    }

    public static long getInteger64(final int pname, final LongSupplier fallback) {
        if (pname != GL33.GL_TIMESTAMP && BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Long simulated = sim.getInteger64(pname);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetInteger64", pname);
            }
            final long authoritative = BridgeSupport.blockingGet(fallback::getAsLong);
            sim.adoptInteger64(pname, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(fallback::getAsLong);
    }

    public static void getInteger64(final int pname, final LongBuffer params, final Consumer<LongBuffer> fallback) {
        if (pname != GL33.GL_TIMESTAMP && BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getInteger64(pname, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname) && !SimulatedGlState.isFramebufferConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetInteger64Buf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillLongs(params, 16, fallback));
            adoptLongBufferResult(sim, pname, params, base);
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillLongs(params, 16, fallback));
    }

    public static int getIntegerIndexed(final int pname, final int index, final IntSupplier fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Integer simulated = sim.getIntegerIndexed(pname, index);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetIntegeri", pname);
            }
            final int authoritative = BridgeSupport.blockingGet(fallback::getAsInt);
            sim.adoptIntegerIndexed(pname, index, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(fallback::getAsInt);
    }

    public static void getIntegerIndexed(final int pname, final int index, final IntBuffer params,
                                         final Consumer<IntBuffer> fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getIntegerIndexed(pname, index, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetIntegeriBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillInts(params, 16, fallback));
            adoptIndexedIntBufferResult(sim, pname, index, params, base);
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillInts(params, 16, fallback));
    }

    public static long getInteger64Indexed(final int pname, final int index, final LongSupplier fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Long simulated = sim.getInteger64Indexed(pname, index);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetInteger64i", pname);
            }
            final long authoritative = BridgeSupport.blockingGet(fallback::getAsLong);
            sim.adoptInteger64Indexed(pname, index, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(fallback::getAsLong);
    }

    public static void getInteger64Indexed(final int pname, final int index, final LongBuffer params,
                                           final Consumer<LongBuffer> fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getInteger64Indexed(pname, index, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetInteger64iBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillLongs(params, 16, fallback));
            adoptIndexedLongBufferResult(sim, pname, index, params, base);
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillLongs(params, 16, fallback));
    }

    public static boolean getBooleanIndexed(final int pname, final int index, final BooleanSupplier fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Boolean simulated = sim.getBooleanIndexed(pname, index);
            if (simulated != null) {
                return simulated;
            }
            BridgeSupport.recordBlockingGlPname("glGetBooleani", pname);
            final boolean authoritative = BridgeSupport.blockingGet(fallback::getAsBoolean);
            sim.adoptBooleanIndexed(pname, index, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(fallback::getAsBoolean);
    }

    public static void getBooleanIndexed(final int pname, final int index, final ByteBuffer params,
                                         final Consumer<ByteBuffer> fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getBooleanIndexed(pname, index, params)) {
                return;
            }
            final int base = params.position();
            BridgeSupport.recordBlockingGlPname("glGetBooleaniBuf", pname);
            BridgeSupport.blockingWait(() -> GetBufferFill.fillBooleans(params, 16, fallback));
            if (pname == GL11.GL_COLOR_WRITEMASK && params.remaining() >= 4) {
                sim.adoptColorMaskIndexed(index,
                        params.get(base) != 0, params.get(base + 1) != 0,
                        params.get(base + 2) != 0, params.get(base + 3) != 0);
            } else if (params.remaining() >= 1) {
                sim.adoptBooleanIndexed(pname, index, params.get(base) != 0);
            }
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillBooleans(params, 16, fallback));
    }

    public static boolean isEnabledIndexed(final int cap, final int index, final BooleanSupplier fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Boolean simulated = sim.isEnabledIndexed(cap, index);
            if (simulated != null) {
                return simulated;
            }
            BridgeSupport.recordBlockingGlPname("glIsEnabledi", cap);
            final boolean authoritative = BridgeSupport.blockingGet(fallback::getAsBoolean);
            sim.adoptEnabledIndexed(cap, index, authoritative);
            return authoritative;
        }
        return BridgeSupport.blockingGet(fallback::getAsBoolean);
    }

    public static float getFloatIndexed(final int pname, final int index, final FloatSupplier fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Float simulated = sim.getFloatIndexed(pname, index);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetFloati", pname);
            }
            return BridgeSupport.blockingGet(fallback::getAsFloat);
        }
        return BridgeSupport.blockingGet(fallback::getAsFloat);
    }

    public static void getFloatIndexed(final int pname, final int index, final FloatBuffer params,
                                       final Consumer<FloatBuffer> fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getFloatIndexed(pname, index, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetFloatiBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillFloats(params, 16, fallback));
            final int rem = params.remaining();
            if (pname == GL11.GL_VIEWPORT && rem >= 4) {
                sim.adoptViewportIndexed(index,
                        params.get(base), params.get(base + 1), params.get(base + 2), params.get(base + 3));
            } else if (pname == GL11.GL_SCISSOR_BOX && rem >= 4) {
                sim.adoptScissorBoxIndexed(index,
                        Math.round(params.get(base)), Math.round(params.get(base + 1)),
                        Math.round(params.get(base + 2)), Math.round(params.get(base + 3)));
            } else if (pname == GL11.GL_DEPTH_RANGE && rem >= 2) {
                sim.adoptDepthRangeIndexed(index, params.get(base), params.get(base + 1));
            }
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillFloats(params, 16, fallback));
    }

    public static double getDoubleIndexed(final int pname, final int index, final DoubleSupplier fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final Double simulated = sim.getDoubleIndexed(pname, index);
            if (simulated != null) {
                return simulated;
            }
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetDoublei", pname);
            }
            return BridgeSupport.blockingGet(fallback::getAsDouble);
        }
        return BridgeSupport.blockingGet(fallback::getAsDouble);
    }

    public static void getDoubleIndexed(final int pname, final int index, final DoubleBuffer params,
                                        final Consumer<DoubleBuffer> fallback) {
        if (BridgeSupport.isMainRecordingThread()) {
            BridgeSupport.resyncSimulatedStateIfAuxDirty();
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            if (sim.getDoubleIndexed(pname, index, params)) {
                return;
            }
            final int base = params.position();
            if (!SimulatedGlState.isCapConstant(pname)) {
                BridgeSupport.recordBlockingGlPname("glGetDoubleiBuf", pname);
            }
            BridgeSupport.blockingWait(() -> GetBufferFill.fillDoubles(params, 16, fallback));
            final int rem = params.remaining();
            if (pname == GL11.GL_DEPTH_RANGE && rem >= 2) {
                sim.adoptDepthRangeIndexed(index, params.get(base), params.get(base + 1));
            } else if (pname == GL11.GL_VIEWPORT && rem >= 4) {
                sim.adoptViewportIndexed(index,
                        (float) params.get(base), (float) params.get(base + 1),
                        (float) params.get(base + 2), (float) params.get(base + 3));
            } else if (pname == GL11.GL_SCISSOR_BOX && rem >= 4) {
                sim.adoptScissorBoxIndexed(index,
                        (int) Math.round(params.get(base)), (int) Math.round(params.get(base + 1)),
                        (int) Math.round(params.get(base + 2)), (int) Math.round(params.get(base + 3)));
            }
            return;
        }
        BridgeSupport.blockingWait(() -> GetBufferFill.fillDoubles(params, 16, fallback));
    }

    public static @Nullable String getStringIndexed(final int name, final int index,
                                                    final Supplier<@Nullable String> fallback) {
        final boolean cacheable = index >= 0
                && (name == GL11.GL_EXTENSIONS || name == GL20.GL_SHADING_LANGUAGE_VERSION);
        if (cacheable && BridgeSupport.isMainRecordingThread()) {
            final SimulatedGlState sim = BridgeSupport.simulatedState();
            final String cached = sim.cachedStringIndexed(name, index);
            if (cached != null) {
                return cached;
            }
            final String value = BridgeSupport.blockingGet(fallback::get);
            sim.adoptStringIndexed(name, index, value);
            return value;
        }
        return BridgeSupport.blockingGet(fallback::get);
    }

    /**
     * 拷贝缓冲区和偏移/尺寸快照后异步入队执行 glBindBuffersRange，避免 PointerBuffer 触发同步阻塞。
     */
    public static void enqueueBindBuffersRange(final int target, final int first, final int count,
                                               final @Nullable IntBuffer buffers, final @Nullable PointerBuffer offsets,
                                               final @Nullable PointerBuffer sizes, final BindBuffersRangeAction action) {
        final int safeCount = Math.max(0, count);
        final int[] bufCopy = copyInts(buffers, safeCount);
        final long[] offCopy = copyPointers(offsets, safeCount);
        final long[] sizeCopy = copyPointers(sizes, safeCount);
        BridgeSupport.simulatedState().onBindBuffersRange(target, first, count, bufCopy, offCopy, sizeCopy);
        if (bufCopy == null && offCopy == null && sizeCopy == null) {
            BridgeSupport.enqueue(() -> action.execute(target, first, count, null, null, null));
            return;
        }
        BridgeSupport.enqueue(() -> {
            final int ptrSize = PointerBuffer.getPointerSize();
            final int bufBytes = bufCopy != null ? bufCopy.length * Integer.BYTES : 0;
            final int offStart = alignUp(bufBytes, ptrSize);
            final int offBytes = offCopy != null ? offCopy.length * ptrSize : 0;
            final int sizeStart = offStart + offBytes;
            final int sizeBytes = sizeCopy != null ? sizeCopy.length * ptrSize : 0;
            final int totalBytes = sizeStart + sizeBytes;
            final int leaseBytes = Math.max(ptrSize, totalBytes);
            try (DirectBufferLease lease = DirectBufferPool.global().borrow(leaseBytes)) {
                final ByteBuffer raw = lease.buffer();
                IntBuffer nativeBufs = null;
                if (bufCopy != null) {
                    raw.limit(bufBytes).position(0);
                    nativeBufs = raw.slice().order(raw.order()).asIntBuffer();
                    nativeBufs.put(bufCopy).flip();
                }
                PointerBuffer nativeOffs = null;
                if (offCopy != null) {
                    raw.limit(offStart + offBytes).position(offStart);
                    nativeOffs = new PointerBuffer(raw.slice().order(raw.order()));
                    nativeOffs.put(offCopy).flip();
                }
                PointerBuffer nativeSizes = null;
                if (sizeCopy != null) {
                    raw.limit(sizeStart + sizeBytes).position(sizeStart);
                    nativeSizes = new PointerBuffer(raw.slice().order(raw.order()));
                    nativeSizes.put(sizeCopy).flip();
                }
                action.execute(target, first, count, nativeBufs, nativeOffs, nativeSizes);
            }
        });
    }

    private static int alignUp(final int value, final int alignment) {
        final int mask = alignment - 1;
        return (value + mask) & ~mask;
    }

    private static int @Nullable [] copyInts(final @Nullable IntBuffer src, final int maxCount) {
        if (src == null) {
            return null;
        }
        final int n = Math.min(maxCount, src.remaining());
        final int[] copy = new int[n];
        final int base = src.position();
        for (int i = 0; i < n; i++) {
            copy[i] = src.get(base + i);
        }
        return copy;
    }

    private static long @Nullable [] copyPointers(final @Nullable PointerBuffer src, final int maxCount) {
        if (src == null) {
            return null;
        }
        final int n = Math.min(maxCount, src.remaining());
        final long[] copy = new long[n];
        final int base = src.position();
        for (int i = 0; i < n; i++) {
            copy[i] = src.get(base + i);
        }
        return copy;
    }

    private static void adoptLongBufferResult(final SimulatedGlState sim, final int pname,
                                              final LongBuffer params, final int base) {
        final int rem = params.remaining();
        switch (pname) {
            case GL11.GL_VIEWPORT -> {
                if (rem >= 4) {
                    sim.adoptViewport((int) params.get(base), (int) params.get(base + 1),
                            (int) params.get(base + 2), (int) params.get(base + 3));
                }
            }
            case GL11.GL_SCISSOR_BOX -> {
                if (rem >= 4) {
                    sim.adoptScissorBox((int) params.get(base), (int) params.get(base + 1),
                            (int) params.get(base + 2), (int) params.get(base + 3));
                }
            }
            case GL11.GL_COLOR_WRITEMASK -> {
                if (rem >= 4) {
                    sim.adoptColorMask(params.get(base) != 0L, params.get(base + 1) != 0L,
                            params.get(base + 2) != 0L, params.get(base + 3) != 0L);
                }
            }
            case GL11.GL_POLYGON_MODE -> {
                if (rem >= 2) {
                    sim.adoptPolygonMode((int) params.get(base), (int) params.get(base + 1));
                }
            }
            case GL11.GL_MAX_VIEWPORT_DIMS -> {
                if (rem >= 2) {
                    sim.adoptInt2Constant(pname, (int) params.get(base), (int) params.get(base + 1));
                }
            }
            default -> {
                if (rem >= 1) {
                    sim.adoptInteger64(pname, params.get(base));
                }
            }
        }
    }

    private static void adoptIndexedIntBufferResult(final SimulatedGlState sim, final int pname, final int index,
                                                    final IntBuffer params, final int base) {
        final int rem = params.remaining();
        switch (pname) {
            case GL11.GL_SCISSOR_BOX -> {
                if (rem >= 4) {
                    sim.adoptScissorBoxIndexed(index, params.get(base), params.get(base + 1),
                            params.get(base + 2), params.get(base + 3));
                }
            }
            case GL11.GL_VIEWPORT -> {
                if (rem >= 4) {
                    sim.adoptViewportIndexed(index, params.get(base), params.get(base + 1),
                            params.get(base + 2), params.get(base + 3));
                }
            }
            case GL11.GL_COLOR_WRITEMASK -> {
                if (rem >= 4) {
                    sim.adoptColorMaskIndexed(index, params.get(base) != 0, params.get(base + 1) != 0,
                            params.get(base + 2) != 0, params.get(base + 3) != 0);
                }
            }
            default -> {
                if (rem >= 1) {
                    sim.adoptIntegerIndexed(pname, index, params.get(base));
                }
            }
        }
    }

    private static void adoptIndexedLongBufferResult(final SimulatedGlState sim, final int pname, final int index,
                                                     final LongBuffer params, final int base) {
        final int rem = params.remaining();
        switch (pname) {
            case GL11.GL_SCISSOR_BOX -> {
                if (rem >= 4) {
                    sim.adoptScissorBoxIndexed(index, (int) params.get(base), (int) params.get(base + 1),
                            (int) params.get(base + 2), (int) params.get(base + 3));
                }
            }
            case GL11.GL_VIEWPORT -> {
                if (rem >= 4) {
                    sim.adoptViewportIndexed(index, params.get(base), params.get(base + 1),
                            params.get(base + 2), params.get(base + 3));
                }
            }
            case GL11.GL_COLOR_WRITEMASK -> {
                if (rem >= 4) {
                    sim.adoptColorMaskIndexed(index, params.get(base) != 0L, params.get(base + 1) != 0L,
                            params.get(base + 2) != 0L, params.get(base + 3) != 0L);
                }
            }
            default -> {
                if (rem >= 1) {
                    sim.adoptInteger64Indexed(pname, index, params.get(base));
                }
            }
        }
    }

}
