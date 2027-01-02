package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.apache.log4j.Logger;
import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntUnaryOperator;

/**
 * 每个生产者线程独占的 immediate 字节流；状态与矩阵指令也按录制位置编码。
 */
public final class VertexStream {

    private static final VarHandle INT_VH    = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());
    private static final VarHandle FLOAT_VH  = MethodHandles.byteArrayViewVarHandle(float[].class, ByteOrder.nativeOrder());
    private static final VarHandle DOUBLE_VH = MethodHandles.byteArrayViewVarHandle(double[].class, ByteOrder.nativeOrder());

    // sso-audit:ignore-field-alignment
    private static final byte OP_BEGIN            = 1;
    private static final byte OP_END              = 2;
    private static final byte OP_VERTEX2F         = 3;
    private static final byte OP_VERTEX3F         = 4;
    private static final byte OP_VERTEX2D         = 5;
    private static final byte OP_VERTEX3D         = 6;
    private static final byte OP_TEXCOORD2F       = 7;
    private static final byte OP_TEXCOORD2D       = 8;
    private static final byte OP_COLOR4UB         = 9;
    private static final byte OP_COLOR3UB         = 10;
    private static final byte OP_COLOR3F          = 11;
    private static final byte OP_COLOR4F          = 12;
    private static final byte OP_COLOR3D          = 13;
    private static final byte OP_NORMAL3F         = 14;
    private static final byte OP_ENABLE           = 15;
    private static final byte OP_DISABLE          = 16;
    private static final byte OP_BLEND_FUNC       = 17;
    private static final byte OP_BIND_TEXTURE     = 18;
    private static final byte OP_SPRITE_QUAD      = 19;
    private static final byte OP_PUSH_MATRIX      = 20;
    private static final byte OP_POP_MATRIX       = 21;
    private static final byte OP_LOAD_IDENTITY    = 22;
    private static final byte OP_TRANSLATE_F      = 23;
    private static final byte OP_ROTATE_F         = 24;
    private static final byte OP_SCALE_F          = 25;
    private static final byte OP_MATRIX_MODE      = 26;
    private static final byte OP_SPRITE           = 27;
    private static final byte OP_UNIFORM_1I       = 28;
    private static final byte OP_UNIFORM_1F       = 29;
    private static final byte OP_UNIFORM_2F       = 30;
    private static final byte OP_UNIFORM_3F       = 31;
    private static final byte OP_UNIFORM_4F       = 32;
    private static final byte OP_STENCIL_FUNC     = 33;
    private static final byte OP_STENCIL_OP       = 34;
    private static final byte OP_COLOR_MASK       = 35;
    private static final byte OP_ALPHA_FUNC       = 36;
    private static final byte OP_LINE_WIDTH       = 37;
    private static final byte OP_HINT             = 38;
    private static final byte OP_MULTI_TEXCOORD1F = 39;
    private static final byte OP_MULTI_TEXCOORD2F = 40;

    public static final int SPRITE_FLAG_BIND_TEXTURE = 1;
    public static final int SPRITE_FLAG_CLAMP        = 2;
    public static final int OP_SPRITE_BYTES          = 62;

    private static final Logger LOGGER = Logger.getLogger(VertexStream.class);

    private static final int MAX_PRIMITIVE_PAIRING_WARN_LOGS = 8;

    private static final AtomicInteger NESTED_BEGIN_WARN_COUNT = new AtomicInteger();
    private static final AtomicInteger STRAY_END_WARN_COUNT    = new AtomicInteger();

    private static final int DEFAULT_BEGIN_TRACE_BUDGET = 32768;

    private static volatile boolean    beginTraceArmed;
    private static final AtomicInteger BEGIN_TRACE_BUDGET = new AtomicInteger();

    private static final AtomicReference<@Nullable Throwable> LAST_BEGIN_TRACE = new AtomicReference<>();

    private static final int INITIAL_CAPACITY     = 4096;
    public static final int  MAX_PREWARM_CAPACITY = 32768;
    public static final int  PREWARM_WINDOW       = 64;

    private byte[]  buffer;
    private int     pos;
    private boolean primitiveOpen;

    private @Nullable Throwable openBeginTrace;

    private int     spriteCount;
    private int     stateOpSeq;
    private int     matrixOpSeq;
    private int     textureOpSeq;
    /**
     * 挂起流含矩阵操作或已同步至 shadow-state 的状态指令时，仅打断相邻单槽去重。
     */
    private boolean pendingMatrixOps;
    /**
     * 挂起流含未同步至 shadow-state 的状态指令时，必须使 shadow-state 失效。
     */
    private boolean pendingUntrackedStateOps;

    private final int[] recentBatchLengths = new int[PREWARM_WINDOW];
    private int         recentIndex;
    private int         prewarmCapacity    = INITIAL_CAPACITY;

    /**
     * 渲染线程单生产者、当前线程单消费者。
     */
    private final @Nullable SpscArrayQueue<byte[]> returnInbox;

    public VertexStream() {
        this(null);
    }

    public VertexStream(final @Nullable SpscArrayQueue<byte[]> returnInbox) {
        this.returnInbox = returnInbox;
        // 初始缓冲也必须经池借取，保证归还与借出计数配对。
        this.buffer = BridgeSupport.acquireVertexStreamBuffer(INITIAL_CAPACITY, returnInbox);
    }

    public boolean isEmpty() {
        return pos == 0;
    }

    /**
     * 开放段跨越帧边界时必须逐指令回放，不能使用顶点数组。
     */
    public boolean hasOpenSegment() {
        return primitiveOpen;
    }

    public boolean hasPendingStateOps() {
        return pendingMatrixOps || pendingUntrackedStateOps;
    }

    public boolean hasPendingMatrixOps() {
        return pendingMatrixOps;
    }

    public boolean hasPendingUntrackedStateOps() {
        return pendingUntrackedStateOps;
    }

    public void markUntrackedStateOp() {
        pendingUntrackedStateOps = true;
    }

    /**
     * 开启按需 {@code glBegin} 源头调用栈采样；正常闭合的 {@code glBegin/glEnd} 会在 {@code end()} 中清除自身记录，
     * 使未闭合图元保留在最近一次采样槽中，直到被 {@link #consumeLastBeginTrace()} 消费或预算耗尽后自动关闭。
     */
    public static void armNextBeginTrace() {
        armNextBeginTraceWithBudget(DEFAULT_BEGIN_TRACE_BUDGET);
    }

    static void armNextBeginTraceWithBudget(final int budget) {
        LAST_BEGIN_TRACE.set(null);
        if (budget <= 0) {
            BEGIN_TRACE_BUDGET.set(0);
            beginTraceArmed = false;
            return;
        }
        BEGIN_TRACE_BUDGET.set(budget);
        beginTraceArmed = true;
    }

    static boolean isBeginTraceArmed() {
        return beginTraceArmed;
    }

    /**
     * 优先取出并清空当前流持有的未闭合 {@code glBegin} 调用栈，若无再回退全局槽位，同时关闭后续采样。
     */
    public @Nullable Throwable consumeOpenBeginTrace() {
        beginTraceArmed = false;
        BEGIN_TRACE_BUDGET.set(0);
        final Throwable local = openBeginTrace;
        if (local != null) {
            openBeginTrace = null;
            LAST_BEGIN_TRACE.compareAndSet(local, null);
            return local;
        }
        return LAST_BEGIN_TRACE.getAndSet(null);
    }

    /**
     * 原子取出并清空最近一次捕获的未闭合 {@code glBegin} 调用栈，同时关闭后续采样回归零分配稳态。
     */
    public static @Nullable Throwable consumeLastBeginTrace() {
        beginTraceArmed = false;
        BEGIN_TRACE_BUDGET.set(0);
        return LAST_BEGIN_TRACE.getAndSet(null);
    }

    private void captureBeginTrace(final int mode) {
        if (BEGIN_TRACE_BUDGET.getAndDecrement() <= 0) {
            beginTraceArmed = false;
            return;
        }
        final Throwable trace = new Throwable(
                "glBegin 源头诊断堆栈 (mode=0x" + Integer.toHexString(mode) + ")");
        openBeginTrace = trace;
        LAST_BEGIN_TRACE.set(trace);
    }

    private void clearOpenBeginTrace() {
        final Throwable trace = openBeginTrace;
        if (trace != null) {
            openBeginTrace = null;
            LAST_BEGIN_TRACE.compareAndSet(trace, null);
        }
    }

    public void begin(int mode) {
        if (primitiveOpen) {
            if (NESTED_BEGIN_WARN_COUNT.get() < MAX_PRIMITIVE_PAIRING_WARN_LOGS) {
                final int count = NESTED_BEGIN_WARN_COUNT.incrementAndGet();
                if (count <= MAX_PRIMITIVE_PAIRING_WARN_LOGS) {
                    LOGGER.warn("[SSOptimizer] 检测到在未闭合的 glBegin 内重复调用 glBegin(mode=0x"
                            + Integer.toHexString(mode) + ")，按 OpenGL 规范忽略（第 " + count + " 次）",
                            new Throwable("嵌套 glBegin 诊断堆栈"));
                }
            }
            return;
        }
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_BEGIN;
        INT_VH.set(buf, p + 1, mode);
        pos = p + 5;
        primitiveOpen = true;
        if (beginTraceArmed) {
            captureBeginTrace(mode);
        }
    }

    public void end() {
        if (!primitiveOpen) {
            if (STRAY_END_WARN_COUNT.get() < MAX_PRIMITIVE_PAIRING_WARN_LOGS) {
                final int count = STRAY_END_WARN_COUNT.incrementAndGet();
                if (count <= MAX_PRIMITIVE_PAIRING_WARN_LOGS) {
                    LOGGER.warn("[SSOptimizer] 检测到无配对 glBegin 的孤立 glEnd 调用，按 OpenGL 规范忽略（第 "
                            + count + " 次）",
                            new Throwable("孤立 glEnd 诊断堆栈"));
                }
            }
            return;
        }
        ensure(1);
        buffer[pos++] = OP_END;
        primitiveOpen = false;
        clearOpenBeginTrace();
    }

    public void vertex2f(float x, float y) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_VERTEX2F;
        FLOAT_VH.set(buf, p + 1, x);
        FLOAT_VH.set(buf, p + 5, y);
        pos = p + 9;
    }

    public void vertex3f(float x, float y, float z) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_VERTEX3F;
        FLOAT_VH.set(buf, p + 1, x);
        FLOAT_VH.set(buf, p + 5, y);
        FLOAT_VH.set(buf, p + 9, z);
        pos = p + 13;
    }

    public void vertex2d(double x, double y) {
        ensure(17);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_VERTEX2D;
        DOUBLE_VH.set(buf, p + 1, x);
        DOUBLE_VH.set(buf, p + 9, y);
        pos = p + 17;
    }

    public void vertex3d(double x, double y, double z) {
        ensure(25);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_VERTEX3D;
        DOUBLE_VH.set(buf, p + 1, x);
        DOUBLE_VH.set(buf, p + 9, y);
        DOUBLE_VH.set(buf, p + 17, z);
        pos = p + 25;
    }

    public void texCoord2f(float s, float t) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_TEXCOORD2F;
        FLOAT_VH.set(buf, p + 1, s);
        FLOAT_VH.set(buf, p + 5, t);
        pos = p + 9;
    }

    public void texCoord2d(double s, double t) {
        ensure(17);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_TEXCOORD2D;
        DOUBLE_VH.set(buf, p + 1, s);
        DOUBLE_VH.set(buf, p + 9, t);
        pos = p + 17;
    }

    public void multiTexCoord1f(final int target, final float s) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_MULTI_TEXCOORD1F;
        INT_VH.set(buf, p + 1, target);
        FLOAT_VH.set(buf, p + 5, s);
        pos = p + 9;
    }

    public void multiTexCoord2f(final int target, final float s, final float t) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_MULTI_TEXCOORD2F;
        INT_VH.set(buf, p + 1, target);
        FLOAT_VH.set(buf, p + 5, s);
        FLOAT_VH.set(buf, p + 9, t);
        pos = p + 13;
    }

    public void color4ub(byte red, byte green, byte blue, byte alpha) {
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_COLOR4UB;
        buf[p + 1] = red;
        buf[p + 2] = green;
        buf[p + 3] = blue;
        buf[p + 4] = alpha;
        pos = p + 5;
    }

    public void color3ub(byte red, byte green, byte blue) {
        ensure(4);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_COLOR3UB;
        buf[p + 1] = red;
        buf[p + 2] = green;
        buf[p + 3] = blue;
        pos = p + 4;
    }

    public void color3f(float red, float green, float blue) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_COLOR3F;
        FLOAT_VH.set(buf, p + 1, red);
        FLOAT_VH.set(buf, p + 5, green);
        FLOAT_VH.set(buf, p + 9, blue);
        pos = p + 13;
    }

    public void color4f(float red, float green, float blue, float alpha) {
        ensure(17);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_COLOR4F;
        FLOAT_VH.set(buf, p + 1, red);
        FLOAT_VH.set(buf, p + 5, green);
        FLOAT_VH.set(buf, p + 9, blue);
        FLOAT_VH.set(buf, p + 13, alpha);
        pos = p + 17;
    }

    public void color3d(double red, double green, double blue) {
        ensure(25);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_COLOR3D;
        DOUBLE_VH.set(buf, p + 1, red);
        DOUBLE_VH.set(buf, p + 9, green);
        DOUBLE_VH.set(buf, p + 17, blue);
        pos = p + 25;
    }

    public void normal3f(float nx, float ny, float nz) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_NORMAL3F;
        FLOAT_VH.set(buf, p + 1, nx);
        FLOAT_VH.set(buf, p + 5, ny);
        FLOAT_VH.set(buf, p + 9, nz);
        pos = p + 13;
    }

    public void enable(int cap) {
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_ENABLE;
        INT_VH.set(buf, p + 1, cap);
        pos = p + 5;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void disable(int cap) {
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_DISABLE;
        INT_VH.set(buf, p + 1, cap);
        pos = p + 5;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void blendFunc(int src, int dst) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_BLEND_FUNC;
        INT_VH.set(buf, p + 1, src);
        INT_VH.set(buf, p + 5, dst);
        pos = p + 9;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void bindTexture(int texture) {
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_BIND_TEXTURE;
        INT_VH.set(buf, p + 1, texture);
        pos = p + 5;
        pendingMatrixOps = true;
        stateOpSeq++;
        textureOpSeq++;
    }

    public void stencilFunc(int func, int ref, int mask) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_STENCIL_FUNC;
        writeIntUnchecked(buf, p + 1, func);
        writeIntUnchecked(buf, p + 5, ref);
        writeIntUnchecked(buf, p + 9, mask);
        pos = p + 13;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void stencilOp(int fail, int zfail, int zpass) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_STENCIL_OP;
        writeIntUnchecked(buf, p + 1, fail);
        writeIntUnchecked(buf, p + 5, zfail);
        writeIntUnchecked(buf, p + 9, zpass);
        pos = p + 13;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void colorMask(int maskBits) {
        ensure(2);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_COLOR_MASK;
        buf[p + 1] = (byte) (maskBits & 0xF);
        pos = p + 2;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void alphaFunc(int func, float ref) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_ALPHA_FUNC;
        writeIntUnchecked(buf, p + 1, func);
        writeIntUnchecked(buf, p + 5, Float.floatToRawIntBits(ref));
        pos = p + 9;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void lineWidth(float width) {
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_LINE_WIDTH;
        writeIntUnchecked(buf, p + 1, Float.floatToRawIntBits(width));
        pos = p + 5;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void hint(int target, int mode) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_HINT;
        writeIntUnchecked(buf, p + 1, target);
        writeIntUnchecked(buf, p + 5, mode);
        pos = p + 9;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void pushMatrix() {
        ensure(1);
        buffer[pos++] = OP_PUSH_MATRIX;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void popMatrix() {
        ensure(1);
        buffer[pos++] = OP_POP_MATRIX;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void loadIdentity() {
        ensure(1);
        buffer[pos++] = OP_LOAD_IDENTITY;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void translatef(float x, float y, float z) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_TRANSLATE_F;
        FLOAT_VH.set(buf, p + 1, x);
        FLOAT_VH.set(buf, p + 5, y);
        FLOAT_VH.set(buf, p + 9, z);
        pos = p + 13;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void rotatef(float angle, float x, float y, float z) {
        ensure(17);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_ROTATE_F;
        FLOAT_VH.set(buf, p + 1, angle);
        FLOAT_VH.set(buf, p + 5, x);
        FLOAT_VH.set(buf, p + 9, y);
        FLOAT_VH.set(buf, p + 13, z);
        pos = p + 17;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void scalef(float x, float y, float z) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_SCALE_F;
        FLOAT_VH.set(buf, p + 1, x);
        FLOAT_VH.set(buf, p + 5, y);
        FLOAT_VH.set(buf, p + 9, z);
        pos = p + 13;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void matrixMode(int mode) {
        ensure(5);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_MATRIX_MODE;
        INT_VH.set(buf, p + 1, mode);
        pos = p + 5;
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void uniform1i(int location, int v0) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_UNIFORM_1I;
        writeIntUnchecked(buf, p + 1, location);
        writeIntUnchecked(buf, p + 5, v0);
        pos = p + 9;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void uniform1f(int location, float v0) {
        ensure(9);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_UNIFORM_1F;
        writeIntUnchecked(buf, p + 1, location);
        writeIntUnchecked(buf, p + 5, Float.floatToRawIntBits(v0));
        pos = p + 9;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void uniform2f(int location, float v0, float v1) {
        ensure(13);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_UNIFORM_2F;
        writeIntUnchecked(buf, p + 1, location);
        writeIntUnchecked(buf, p + 5, Float.floatToRawIntBits(v0));
        writeIntUnchecked(buf, p + 9, Float.floatToRawIntBits(v1));
        pos = p + 13;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void uniform3f(int location, float v0, float v1, float v2) {
        ensure(17);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_UNIFORM_3F;
        writeIntUnchecked(buf, p + 1, location);
        writeIntUnchecked(buf, p + 5, Float.floatToRawIntBits(v0));
        writeIntUnchecked(buf, p + 9, Float.floatToRawIntBits(v1));
        writeIntUnchecked(buf, p + 13, Float.floatToRawIntBits(v2));
        pos = p + 17;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void uniform4f(int location, float v0, float v1, float v2, float v3) {
        ensure(21);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_UNIFORM_4F;
        writeIntUnchecked(buf, p + 1, location);
        writeIntUnchecked(buf, p + 5, Float.floatToRawIntBits(v0));
        writeIntUnchecked(buf, p + 9, Float.floatToRawIntBits(v1));
        writeIntUnchecked(buf, p + 13, Float.floatToRawIntBits(v2));
        writeIntUnchecked(buf, p + 17, Float.floatToRawIntBits(v3));
        pos = p + 21;
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void sprite(int flags, int textureId, int rgba, int blendSrc, int blendDest,
                       float x, float y, float width, float height,
                       float centerX, float centerY, float angle,
                       float u, float v, float texWidth, float texHeight) {
        ensure(OP_SPRITE_BYTES);
        final byte[] buf = buffer;
        int p = pos;
        buf[p] = OP_SPRITE;
        buf[p + 1] = (byte) flags;
        writeIntUnchecked(buf, p + 2, textureId);
        writeIntUnchecked(buf, p + 6, rgba);
        writeIntUnchecked(buf, p + 10, blendSrc);
        writeIntUnchecked(buf, p + 14, blendDest);
        writeIntUnchecked(buf, p + 18, Float.floatToRawIntBits(x));
        writeIntUnchecked(buf, p + 22, Float.floatToRawIntBits(y));
        writeIntUnchecked(buf, p + 26, Float.floatToRawIntBits(width));
        writeIntUnchecked(buf, p + 30, Float.floatToRawIntBits(height));
        writeIntUnchecked(buf, p + 34, Float.floatToRawIntBits(centerX));
        writeIntUnchecked(buf, p + 38, Float.floatToRawIntBits(centerY));
        writeIntUnchecked(buf, p + 42, Float.floatToRawIntBits(angle));
        writeIntUnchecked(buf, p + 46, Float.floatToRawIntBits(u));
        writeIntUnchecked(buf, p + 50, Float.floatToRawIntBits(v));
        writeIntUnchecked(buf, p + 54, Float.floatToRawIntBits(texWidth));
        writeIntUnchecked(buf, p + 58, Float.floatToRawIntBits(texHeight));
        pos = p + OP_SPRITE_BYTES;
        spriteCount++;
        pendingMatrixOps = true;
        stateOpSeq++;
        textureOpSeq++;
    }

    public int spriteCount() {
        return spriteCount;
    }

    public int stateOpSeq() {
        return stateOpSeq;
    }

    public int matrixOpSeq() {
        return matrixOpSeq;
    }

    public int textureOpSeq() {
        return textureOpSeq;
    }

    public void spriteQuad(float x0, float y0, float x1, float y1,
                           float x2, float y2, float x3, float y3,
                           float texX, float texY, float texWidth, float texHeight) {
        ensure(49);
        final byte[] buf = buffer;
        final int p = pos;
        buf[p] = OP_SPRITE_QUAD;
        FLOAT_VH.set(buf, p + 1, x0);
        FLOAT_VH.set(buf, p + 5, y0);
        FLOAT_VH.set(buf, p + 9, x1);
        FLOAT_VH.set(buf, p + 13, y1);
        FLOAT_VH.set(buf, p + 17, x2);
        FLOAT_VH.set(buf, p + 21, y2);
        FLOAT_VH.set(buf, p + 25, x3);
        FLOAT_VH.set(buf, p + 29, y3);
        FLOAT_VH.set(buf, p + 33, texX);
        FLOAT_VH.set(buf, p + 37, texY);
        FLOAT_VH.set(buf, p + 41, texWidth);
        FLOAT_VH.set(buf, p + 45, texHeight);
        pos = p + 49;
    }

    public int length() {
        return pos;
    }

    public int prewarmCapacity() {
        return prewarmCapacity;
    }

    /**
     * dst 长度不得小于 length()。
     */
    public void copyTo(byte[] dst) {
        System.arraycopy(buffer, 0, dst, 0, pos);
    }

    /**
     * 拷贝 [startPos, endPos) 已录制的原始指令字节，用于软件列表重放。
     */
    public byte[] copyRange(final int startPos, final int endPos) {
        if (startPos < 0 || endPos < startPos || endPos > pos) {
            throw new IllegalArgumentException(
                    "非法顶点流拷贝区间: [" + startPos + ", " + endPos + "), pos=" + pos);
        }
        return Arrays.copyOfRange(buffer, startPos, endPos);
    }

    /**
     * 追加已录制完成的原始指令字节段；按片段元数据精确传递状态、矩阵与纹理变更序列。
     */
    public void appendRawBytes(final byte[] src,
                               final int len,
                               final boolean mutatesState,
                               final boolean mutatesMatrices,
                               final boolean embedsTextures,
                               final int addedSpriteCount) {
        if (len <= 0) {
            return;
        }
        ensure(len);
        System.arraycopy(src, 0, buffer, pos, len);
        pos += len;
        if (addedSpriteCount > 0) {
            spriteCount += addedSpriteCount;
        }
        if (mutatesState) {
            pendingMatrixOps = true;
            pendingUntrackedStateOps = true;
            stateOpSeq++;
        }
        if (mutatesMatrices) {
            pendingMatrixOps = true;
            matrixOpSeq++;
        }
        if (embedsTextures) {
            textureOpSeq++;
        }
    }

    /**
     * 移交当前缓冲所有权，调用方负责最终归还池。
     */
    public byte[] transferBuffer() {
        byte[] out = buffer;
        recordBatchLength(pos);
        buffer = BridgeSupport.acquireVertexStreamBuffer(prewarmCapacity, returnInbox);
        pos = 0;
        spriteCount = 0;
        pendingMatrixOps = false;
        pendingUntrackedStateOps = false;
        return out;
    }

    private void recordBatchLength(int length) {
        final int capped = Math.min(length, MAX_PREWARM_CAPACITY);
        int evicted = recentBatchLengths[recentIndex];
        recentBatchLengths[recentIndex] = capped;
        final int nextIndex = recentIndex + 1;
        recentIndex = nextIndex == PREWARM_WINDOW ? 0 : nextIndex;
        if (capped >= prewarmCapacity) {
            prewarmCapacity = capped;
        } else if (evicted == prewarmCapacity) {
            prewarmCapacity = INITIAL_CAPACITY;
            for (int windowLength : recentBatchLengths) {
                if (windowLength > prewarmCapacity) {
                    prewarmCapacity = windowLength;
                }
            }
        }
    }

    public void reset() {
        pos = 0;
        primitiveOpen = false;
        clearOpenBeginTrace();
        spriteCount = 0;
        pendingMatrixOps = false;
        pendingUntrackedStateOps = false;
    }

    /**
     * 中止未完成的次级切片录制时复位全部挂起内容（含未闭合图元状态），复用当前缓冲。
     */
    public void discardPending() {
        pos = 0;
        primitiveOpen = false;
        clearOpenBeginTrace();
        spriteCount = 0;
        pendingMatrixOps = false;
        pendingUntrackedStateOps = false;
    }

    /**
     * 软件保留列表的精确状态副作用摘要，在捕获结束时扫描一次，重放时按精确字段失效 {@code SimulatedGlState}。
     */
    public static final class RetainedSideEffects {

        public boolean mutatesTex2dBinding;
        public boolean mutatesTex2dEnable;
        public long    mutatedCapMask;
        public boolean mutatesUnknownCap;
        public boolean mutatesBlendFunc;
        public boolean mutatesAlphaFunc;
        public boolean mutatesColorMask;
        public boolean mutatesStencil;
        public boolean mutatesLineWidth;
        public boolean mutatesMatrixMode;
        public boolean mutatesMatrices;
        public boolean touchedTextureMatrixMode;

        public boolean hasAnyInvalidation() {
            return mutatesTex2dBinding || mutatesTex2dEnable || mutatedCapMask != 0L || mutatesUnknownCap
                    || mutatesBlendFunc || mutatesAlphaFunc || mutatesColorMask || mutatesStencil
                    || mutatesLineWidth || mutatesMatrixMode || mutatesMatrices;
        }

    }

    /**
     * 一次性扫描已捕获的保留流字节片段，汇总其可能修改的 OpenGL 状态与矩阵集合。
     */
    public static RetainedSideEffects scanRetainedSideEffects(final byte[] data,
                                                              final int length,
                                                              final IntUnaryOperator capToBit) {
        final RetainedSideEffects out = new RetainedSideEffects();
        final int blendBit = capToBit.applyAsInt(GL11.GL_BLEND);
        int p = 0;
        while (p < length) {
            switch (data[p++]) {
                case OP_BEGIN -> p += 4;
                case OP_END -> {
                }
                case OP_VERTEX2F, OP_TEXCOORD2F -> p += 8;
                case OP_VERTEX3F, OP_COLOR3F, OP_NORMAL3F -> p += 12;
                case OP_VERTEX2D, OP_TEXCOORD2D, OP_COLOR4F -> p += 16;
                case OP_VERTEX3D, OP_COLOR3D -> p += 24;
                case OP_COLOR4UB -> p += 4;
                case OP_COLOR3UB -> p += 3;
                case OP_ENABLE, OP_DISABLE -> {
                    final int cap = readInt(data, p);
                    p += 4;
                    if (cap == GL11.GL_TEXTURE_2D) {
                        out.mutatesTex2dEnable = true;
                    } else {
                        final int bit = capToBit.applyAsInt(cap);
                        if (bit >= 0) {
                            out.mutatedCapMask |= (1L << bit);
                        } else {
                            out.mutatesUnknownCap = true;
                        }
                    }
                }
                case OP_BLEND_FUNC -> {
                    out.mutatesBlendFunc = true;
                    p += 8;
                }
                case OP_BIND_TEXTURE -> {
                    out.mutatesTex2dBinding = true;
                    p += 4;
                }
                case OP_SPRITE_QUAD -> p += 48;
                case OP_PUSH_MATRIX, OP_POP_MATRIX, OP_LOAD_IDENTITY -> out.mutatesMatrices = true;
                case OP_TRANSLATE_F, OP_SCALE_F -> {
                    out.mutatesMatrices = true;
                    p += 12;
                }
                case OP_ROTATE_F -> {
                    out.mutatesMatrices = true;
                    p += 16;
                }
                case OP_MATRIX_MODE -> {
                    final int mode = readInt(data, p);
                    p += 4;
                    out.mutatesMatrixMode = true;
                    if (mode == GL11.GL_TEXTURE) {
                        out.touchedTextureMatrixMode = true;
                    }
                }
                case OP_SPRITE -> {
                    final int flags = data[p] & 0xFF;
                    if ((flags & SPRITE_FLAG_BIND_TEXTURE) != 0) {
                        out.mutatesTex2dBinding = true;
                    }
                    out.mutatesTex2dEnable = true;
                    out.mutatesBlendFunc = true;
                    if (blendBit >= 0) {
                        out.mutatedCapMask |= (1L << blendBit);
                    }
                    p += OP_SPRITE_BYTES - 1;
                }
                case OP_UNIFORM_1I, OP_UNIFORM_1F -> p += 8;
                case OP_UNIFORM_2F -> p += 12;
                case OP_UNIFORM_3F -> p += 16;
                case OP_UNIFORM_4F -> p += 20;
                case OP_STENCIL_FUNC, OP_STENCIL_OP -> {
                    out.mutatesStencil = true;
                    p += 12;
                }
                case OP_COLOR_MASK -> {
                    out.mutatesColorMask = true;
                    p += 1;
                }
                case OP_ALPHA_FUNC -> {
                    out.mutatesAlphaFunc = true;
                    p += 8;
                }
                case OP_LINE_WIDTH -> {
                    out.mutatesLineWidth = true;
                    p += 4;
                }
                case OP_HINT -> p += 8;
                case OP_MULTI_TEXCOORD1F -> p += 8;
                case OP_MULTI_TEXCOORD2F -> p += 12;
                default -> throw new IllegalStateException("[SSOptimizer] 顶点流损坏：未知操作码");
            }
        }
        return out;
    }

    public static void replay(byte[] data, int length, VertexSink sink) {
        sink.startReplay();
        replayBody(data, length, sink);
        sink.finishReplay();
    }

    public static void replayBody(byte[] data, int length, VertexSink sink) {
        if (sink instanceof VertexArrayBatch batch) {
            replayIntoBatch(data, length, batch);
            return;
        }
        replayIntoGenericSink(data, length, sink);
    }

    private static void replayIntoBatch(final byte[] data, final int length, final VertexArrayBatch batch) {
        int p = 0;
        while (p < length) {
            switch (data[p++]) {
                case OP_BEGIN -> {
                    batch.begin((int) INT_VH.get(data, p));
                    p += 4;
                }
                case OP_END -> batch.end();
                case OP_VERTEX2F -> {
                    batch.vertex2f((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_VERTEX3F -> {
                    batch.vertex3f((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_VERTEX2D -> {
                    batch.vertex2d((double) DOUBLE_VH.get(data, p), (double) DOUBLE_VH.get(data, p + 8));
                    p += 16;
                }
                case OP_VERTEX3D -> {
                    batch.vertex3d((double) DOUBLE_VH.get(data, p), (double) DOUBLE_VH.get(data, p + 8),
                            (double) DOUBLE_VH.get(data, p + 16));
                    p += 24;
                }
                case OP_TEXCOORD2F -> {
                    batch.texCoord2f((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_TEXCOORD2D -> {
                    batch.texCoord2d((double) DOUBLE_VH.get(data, p), (double) DOUBLE_VH.get(data, p + 8));
                    p += 16;
                }
                case OP_COLOR4UB -> {
                    batch.color4ub(data[p], data[p + 1], data[p + 2], data[p + 3]);
                    p += 4;
                }
                case OP_COLOR3UB -> {
                    batch.color3ub(data[p], data[p + 1], data[p + 2]);
                    p += 3;
                }
                case OP_COLOR3F -> {
                    batch.color3f((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_COLOR4F -> {
                    batch.color4f((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8), (float) FLOAT_VH.get(data, p + 12));
                    p += 16;
                }
                case OP_COLOR3D -> {
                    batch.color3d((double) DOUBLE_VH.get(data, p), (double) DOUBLE_VH.get(data, p + 8),
                            (double) DOUBLE_VH.get(data, p + 16));
                    p += 24;
                }
                case OP_NORMAL3F -> {
                    batch.normal3f((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_ENABLE -> {
                    batch.enable((int) INT_VH.get(data, p));
                    p += 4;
                }
                case OP_DISABLE -> {
                    batch.disable((int) INT_VH.get(data, p));
                    p += 4;
                }
                case OP_BLEND_FUNC -> {
                    batch.blendFunc((int) INT_VH.get(data, p), (int) INT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_BIND_TEXTURE -> {
                    batch.bindTexture((int) INT_VH.get(data, p));
                    p += 4;
                }
                case OP_SPRITE_QUAD -> {
                    batch.spriteQuad(
                            (float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8), (float) FLOAT_VH.get(data, p + 12),
                            (float) FLOAT_VH.get(data, p + 16), (float) FLOAT_VH.get(data, p + 20),
                            (float) FLOAT_VH.get(data, p + 24), (float) FLOAT_VH.get(data, p + 28),
                            (float) FLOAT_VH.get(data, p + 32), (float) FLOAT_VH.get(data, p + 36),
                            (float) FLOAT_VH.get(data, p + 40), (float) FLOAT_VH.get(data, p + 44));
                    p += 48;
                }
                case OP_PUSH_MATRIX -> batch.pushMatrix();
                case OP_POP_MATRIX -> batch.popMatrix();
                case OP_LOAD_IDENTITY -> batch.loadIdentity();
                case OP_TRANSLATE_F -> {
                    batch.translatef((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_ROTATE_F -> {
                    batch.rotatef((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8), (float) FLOAT_VH.get(data, p + 12));
                    p += 16;
                }
                case OP_SCALE_F -> {
                    batch.scalef((float) FLOAT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_MATRIX_MODE -> {
                    batch.matrixMode((int) INT_VH.get(data, p));
                    p += 4;
                }
                case OP_SPRITE -> {
                    final int flags = data[p] & 0xFF;
                    batch.sprite(
                            flags,
                            (int) INT_VH.get(data, p + 1),
                            (int) INT_VH.get(data, p + 5),
                            (int) INT_VH.get(data, p + 9),
                            (int) INT_VH.get(data, p + 13),
                            (float) FLOAT_VH.get(data, p + 17),
                            (float) FLOAT_VH.get(data, p + 21),
                            (float) FLOAT_VH.get(data, p + 25),
                            (float) FLOAT_VH.get(data, p + 29),
                            (float) FLOAT_VH.get(data, p + 33),
                            (float) FLOAT_VH.get(data, p + 37),
                            (float) FLOAT_VH.get(data, p + 41),
                            (float) FLOAT_VH.get(data, p + 45),
                            (float) FLOAT_VH.get(data, p + 49),
                            (float) FLOAT_VH.get(data, p + 53),
                            (float) FLOAT_VH.get(data, p + 57));
                    p += OP_SPRITE_BYTES - 1;
                }
                case OP_UNIFORM_1I -> {
                    batch.uniform1i((int) INT_VH.get(data, p), (int) INT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_UNIFORM_1F -> {
                    batch.uniform1f((int) INT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_UNIFORM_2F -> {
                    batch.uniform2f((int) INT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_UNIFORM_3F -> {
                    batch.uniform3f((int) INT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8), (float) FLOAT_VH.get(data, p + 12));
                    p += 16;
                }
                case OP_UNIFORM_4F -> {
                    batch.uniform4f((int) INT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8), (float) FLOAT_VH.get(data, p + 12),
                            (float) FLOAT_VH.get(data, p + 16));
                    p += 20;
                }
                case OP_STENCIL_FUNC -> {
                    batch.stencilFunc((int) INT_VH.get(data, p), (int) INT_VH.get(data, p + 4),
                            (int) INT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_STENCIL_OP -> {
                    batch.stencilOp((int) INT_VH.get(data, p), (int) INT_VH.get(data, p + 4),
                            (int) INT_VH.get(data, p + 8));
                    p += 12;
                }
                case OP_COLOR_MASK -> {
                    batch.colorMask(data[p] & 0xF);
                    p += 1;
                }
                case OP_ALPHA_FUNC -> {
                    batch.alphaFunc((int) INT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_LINE_WIDTH -> {
                    batch.lineWidth((float) FLOAT_VH.get(data, p));
                    p += 4;
                }
                case OP_HINT -> {
                    batch.hint((int) INT_VH.get(data, p), (int) INT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_MULTI_TEXCOORD1F -> {
                    batch.multiTexCoord1f((int) INT_VH.get(data, p), (float) FLOAT_VH.get(data, p + 4));
                    p += 8;
                }
                case OP_MULTI_TEXCOORD2F -> {
                    batch.multiTexCoord2f(
                            (int) INT_VH.get(data, p),
                            (float) FLOAT_VH.get(data, p + 4),
                            (float) FLOAT_VH.get(data, p + 8));
                    p += 12;
                }
                default -> throw new IllegalStateException("[SSOptimizer] 顶点流损坏：未知操作码");
            }
        }
    }

    private static void replayIntoGenericSink(byte[] data, int length, VertexSink sink) {
        int p = 0;
        while (p < length) {
            switch (data[p++]) {
                case OP_BEGIN -> {
                    sink.begin(readInt(data, p));
                    p += 4;
                }
                case OP_END -> sink.end();
                case OP_VERTEX2F -> {
                    sink.vertex2f(readFloat(data, p), readFloat(data, p + 4));
                    p += 8;
                }
                case OP_VERTEX3F -> {
                    sink.vertex3f(readFloat(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                case OP_VERTEX2D -> {
                    sink.vertex2d(readDouble(data, p), readDouble(data, p + 8));
                    p += 16;
                }
                case OP_VERTEX3D -> {
                    sink.vertex3d(readDouble(data, p), readDouble(data, p + 8), readDouble(data, p + 16));
                    p += 24;
                }
                case OP_TEXCOORD2F -> {
                    sink.texCoord2f(readFloat(data, p), readFloat(data, p + 4));
                    p += 8;
                }
                case OP_TEXCOORD2D -> {
                    sink.texCoord2d(readDouble(data, p), readDouble(data, p + 8));
                    p += 16;
                }
                case OP_COLOR4UB -> {
                    sink.color4ub(data[p], data[p + 1], data[p + 2], data[p + 3]);
                    p += 4;
                }
                case OP_COLOR3UB -> {
                    sink.color3ub(data[p], data[p + 1], data[p + 2]);
                    p += 3;
                }
                case OP_COLOR3F -> {
                    sink.color3f(readFloat(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                case OP_COLOR4F -> {
                    sink.color4f(readFloat(data, p), readFloat(data, p + 4),
                            readFloat(data, p + 8), readFloat(data, p + 12));
                    p += 16;
                }
                case OP_COLOR3D -> {
                    sink.color3d(readDouble(data, p), readDouble(data, p + 8), readDouble(data, p + 16));
                    p += 24;
                }
                case OP_NORMAL3F -> {
                    sink.normal3f(readFloat(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                case OP_ENABLE -> {
                    sink.enable(readInt(data, p));
                    p += 4;
                }
                case OP_DISABLE -> {
                    sink.disable(readInt(data, p));
                    p += 4;
                }
                case OP_BLEND_FUNC -> {
                    sink.blendFunc(readInt(data, p), readInt(data, p + 4));
                    p += 8;
                }
                case OP_BIND_TEXTURE -> {
                    sink.bindTexture(readInt(data, p));
                    p += 4;
                }
                case OP_SPRITE_QUAD -> {
                    sink.spriteQuad(
                            readFloat(data, p), readFloat(data, p + 4),
                            readFloat(data, p + 8), readFloat(data, p + 12),
                            readFloat(data, p + 16), readFloat(data, p + 20),
                            readFloat(data, p + 24), readFloat(data, p + 28),
                            readFloat(data, p + 32), readFloat(data, p + 36),
                            readFloat(data, p + 40), readFloat(data, p + 44));
                    p += 48;
                }
                case OP_PUSH_MATRIX -> sink.pushMatrix();
                case OP_POP_MATRIX -> sink.popMatrix();
                case OP_LOAD_IDENTITY -> sink.loadIdentity();
                case OP_TRANSLATE_F -> {
                    sink.translatef(readFloat(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                case OP_ROTATE_F -> {
                    sink.rotatef(readFloat(data, p), readFloat(data, p + 4),
                            readFloat(data, p + 8), readFloat(data, p + 12));
                    p += 16;
                }
                case OP_SCALE_F -> {
                    sink.scalef(readFloat(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                case OP_MATRIX_MODE -> {
                    sink.matrixMode(readInt(data, p));
                    p += 4;
                }
                case OP_SPRITE -> {
                    final int flags = data[p] & 0xFF;
                    sink.sprite(
                            flags,
                            readInt(data, p + 1),
                            readInt(data, p + 5),
                            readInt(data, p + 9),
                            readInt(data, p + 13),
                            readFloat(data, p + 17),
                            readFloat(data, p + 21),
                            readFloat(data, p + 25),
                            readFloat(data, p + 29),
                            readFloat(data, p + 33),
                            readFloat(data, p + 37),
                            readFloat(data, p + 41),
                            readFloat(data, p + 45),
                            readFloat(data, p + 49),
                            readFloat(data, p + 53),
                            readFloat(data, p + 57));
                    p += OP_SPRITE_BYTES - 1;
                }
                case OP_UNIFORM_1I -> {
                    sink.uniform1i(readInt(data, p), readInt(data, p + 4));
                    p += 8;
                }
                case OP_UNIFORM_1F -> {
                    sink.uniform1f(readInt(data, p), readFloat(data, p + 4));
                    p += 8;
                }
                case OP_UNIFORM_2F -> {
                    sink.uniform2f(readInt(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                case OP_UNIFORM_3F -> {
                    sink.uniform3f(readInt(data, p), readFloat(data, p + 4),
                            readFloat(data, p + 8), readFloat(data, p + 12));
                    p += 16;
                }
                case OP_UNIFORM_4F -> {
                    sink.uniform4f(readInt(data, p), readFloat(data, p + 4),
                            readFloat(data, p + 8), readFloat(data, p + 12), readFloat(data, p + 16));
                    p += 20;
                }
                case OP_STENCIL_FUNC -> {
                    sink.stencilFunc(readInt(data, p), readInt(data, p + 4), readInt(data, p + 8));
                    p += 12;
                }
                case OP_STENCIL_OP -> {
                    sink.stencilOp(readInt(data, p), readInt(data, p + 4), readInt(data, p + 8));
                    p += 12;
                }
                case OP_COLOR_MASK -> {
                    sink.colorMask(data[p] & 0xF);
                    p += 1;
                }
                case OP_ALPHA_FUNC -> {
                    sink.alphaFunc(readInt(data, p), readFloat(data, p + 4));
                    p += 8;
                }
                case OP_LINE_WIDTH -> {
                    sink.lineWidth(readFloat(data, p));
                    p += 4;
                }
                case OP_HINT -> {
                    sink.hint(readInt(data, p), readInt(data, p + 4));
                    p += 8;
                }
                case OP_MULTI_TEXCOORD1F -> {
                    sink.multiTexCoord1f(readInt(data, p), readFloat(data, p + 4));
                    p += 8;
                }
                case OP_MULTI_TEXCOORD2F -> {
                    sink.multiTexCoord2f(readInt(data, p), readFloat(data, p + 4), readFloat(data, p + 8));
                    p += 12;
                }
                default -> throw new IllegalStateException("[SSOptimizer] 顶点流损坏：未知操作码");
            }
        }
    }

    private static int readInt(final byte[] data, final int p) {
        return (int) INT_VH.get(data, p);
    }

    private static float readFloat(final byte[] data, final int p) {
        return (float) FLOAT_VH.get(data, p);
    }

    private static double readDouble(final byte[] data, final int p) {
        return (double) DOUBLE_VH.get(data, p);
    }

    private void ensure(final int additional) {
        if (pos + additional > buffer.length) {
            growBuffer(additional);
        }
    }

    private void growBuffer(final int additional) {
        // 扩容必须经全局池或本线程 L1 缓存借还，保证旧缓冲与新缓冲的借出计数配对。
        final int needed = Math.max(buffer.length * 2, pos + additional);
        final byte[] grown = BridgeSupport.acquireVertexStreamBuffer(needed, returnInbox);
        System.arraycopy(buffer, 0, grown, 0, pos);
        if (returnInbox != null) {
            BridgeSupport.releaseVertexStreamBufferLocal(buffer);
        } else {
            BridgeSupport.releaseVertexStreamBuffer(buffer, null);
        }
        buffer = grown;
    }

    private static void writeIntUnchecked(final byte[] buf, final int offset, final int value) {
        INT_VH.set(buf, offset, value);
    }

}
