package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import java.util.Arrays;
import java.util.function.IntUnaryOperator;
import org.jctools.queues.SpscArrayQueue;
import org.lwjgl.opengl.GL11;

/** 每个生产者线程独占的 immediate 字节流；状态与矩阵指令也按录制位置编码。 */
public final class VertexStream {
    private static final byte OP_BEGIN = 1;
    private static final byte OP_END = 2;
    private static final byte OP_VERTEX2F = 3;
    private static final byte OP_VERTEX3F = 4;
    private static final byte OP_VERTEX2D = 5;
    private static final byte OP_VERTEX3D = 6;
    private static final byte OP_TEXCOORD2F = 7;
    private static final byte OP_TEXCOORD2D = 8;
    private static final byte OP_COLOR4UB = 9;
    private static final byte OP_COLOR3UB = 10;
    private static final byte OP_COLOR3F = 11;
    private static final byte OP_COLOR4F = 12;
    private static final byte OP_COLOR3D = 13;
    private static final byte OP_NORMAL3F = 14;
    private static final byte OP_ENABLE = 15;
    private static final byte OP_DISABLE = 16;
    private static final byte OP_BLEND_FUNC = 17;
    private static final byte OP_BIND_TEXTURE = 18;
    private static final byte OP_SPRITE_QUAD = 19;
    private static final byte OP_PUSH_MATRIX = 20;
    private static final byte OP_POP_MATRIX = 21;
    private static final byte OP_LOAD_IDENTITY = 22;
    private static final byte OP_TRANSLATE_F = 23;
    private static final byte OP_ROTATE_F = 24;
    private static final byte OP_SCALE_F = 25;
    private static final byte OP_MATRIX_MODE = 26;
    private static final byte OP_SPRITE = 27;
    private static final byte OP_UNIFORM_1I = 28;
    private static final byte OP_UNIFORM_1F = 29;
    private static final byte OP_UNIFORM_2F = 30;
    private static final byte OP_UNIFORM_3F = 31;
    private static final byte OP_UNIFORM_4F = 32;
    private static final byte OP_STENCIL_FUNC = 33;
    private static final byte OP_STENCIL_OP = 34;
    private static final byte OP_COLOR_MASK = 35;
    private static final byte OP_ALPHA_FUNC = 36;
    private static final byte OP_LINE_WIDTH = 37;
    private static final byte OP_HINT = 38;

    public static final int SPRITE_FLAG_BIND_TEXTURE = 1;
    public static final int SPRITE_FLAG_CLAMP = 2;
    public static final int OP_SPRITE_BYTES = 62;

    private static final int INITIAL_CAPACITY = 4096;
    public static final int MAX_PREWARM_CAPACITY = 32768;
    public static final int PREWARM_WINDOW = 64;

    private byte[] buffer;
    private int pos;
    private int beginDepth;
    private int spriteCount;
    private int stateOpSeq;
    private int matrixOpSeq;
    private int textureOpSeq;
    /** 挂起流含矩阵操作或已同步至 shadow-state 的状态指令时，仅打断相邻单槽去重。 */
    private boolean pendingMatrixOps;
    /** 挂起流含未同步至 shadow-state 的状态指令时，必须使 shadow-state 失效。 */
    private boolean pendingUntrackedStateOps;
    private final int[] recentBatchLengths = new int[PREWARM_WINDOW];
    private int recentIndex;
    private int prewarmCapacity = INITIAL_CAPACITY;
    /** 渲染线程单生产者、当前线程单消费者。 */
    private final SpscArrayQueue<byte[]> returnInbox;

    public VertexStream() {
        this(null);
    }

    public VertexStream(final SpscArrayQueue<byte[]> returnInbox) {
        this.returnInbox = returnInbox;
        // 初始缓冲也必须经池借取，保证归还与借出计数配对。
        this.buffer = BridgeSupport.acquireVertexStreamBuffer(INITIAL_CAPACITY, returnInbox);
    }

    public boolean isEmpty() {
        return pos == 0;
    }

    /** 开放段跨越帧边界时必须逐指令回放，不能使用顶点数组。 */
    public boolean hasOpenSegment() {
        return beginDepth > 0;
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

    public void begin(int mode) {
        putOp(OP_BEGIN);
        putInt(mode);
        beginDepth++;
    }

    public void end() {
        putOp(OP_END);
        beginDepth--;
    }

    public void vertex2f(float x, float y) {
        putOp(OP_VERTEX2F);
        putFloat(x);
        putFloat(y);
    }

    public void vertex3f(float x, float y, float z) {
        putOp(OP_VERTEX3F);
        putFloat(x);
        putFloat(y);
        putFloat(z);
    }

    public void vertex2d(double x, double y) {
        putOp(OP_VERTEX2D);
        putDouble(x);
        putDouble(y);
    }

    public void vertex3d(double x, double y, double z) {
        putOp(OP_VERTEX3D);
        putDouble(x);
        putDouble(y);
        putDouble(z);
    }

    public void texCoord2f(float s, float t) {
        putOp(OP_TEXCOORD2F);
        putFloat(s);
        putFloat(t);
    }

    public void texCoord2d(double s, double t) {
        putOp(OP_TEXCOORD2D);
        putDouble(s);
        putDouble(t);
    }

    public void color4ub(byte red, byte green, byte blue, byte alpha) {
        putOp(OP_COLOR4UB);
        putByte(red);
        putByte(green);
        putByte(blue);
        putByte(alpha);
    }

    public void color3ub(byte red, byte green, byte blue) {
        putOp(OP_COLOR3UB);
        putByte(red);
        putByte(green);
        putByte(blue);
    }

    public void color3f(float red, float green, float blue) {
        putOp(OP_COLOR3F);
        putFloat(red);
        putFloat(green);
        putFloat(blue);
    }

    public void color4f(float red, float green, float blue, float alpha) {
        putOp(OP_COLOR4F);
        putFloat(red);
        putFloat(green);
        putFloat(blue);
        putFloat(alpha);
    }

    public void color3d(double red, double green, double blue) {
        putOp(OP_COLOR3D);
        putDouble(red);
        putDouble(green);
        putDouble(blue);
    }

    public void normal3f(float nx, float ny, float nz) {
        putOp(OP_NORMAL3F);
        putFloat(nx);
        putFloat(ny);
        putFloat(nz);
    }

    public void enable(int cap) {
        putOp(OP_ENABLE);
        putInt(cap);
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void disable(int cap) {
        putOp(OP_DISABLE);
        putInt(cap);
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void blendFunc(int src, int dst) {
        putOp(OP_BLEND_FUNC);
        putInt(src);
        putInt(dst);
        pendingMatrixOps = true;
        stateOpSeq++;
    }

    public void bindTexture(int texture) {
        putOp(OP_BIND_TEXTURE);
        putInt(texture);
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
        putOp(OP_PUSH_MATRIX);
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void popMatrix() {
        putOp(OP_POP_MATRIX);
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void loadIdentity() {
        putOp(OP_LOAD_IDENTITY);
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void translatef(float x, float y, float z) {
        putOp(OP_TRANSLATE_F);
        putFloat(x);
        putFloat(y);
        putFloat(z);
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void rotatef(float angle, float x, float y, float z) {
        putOp(OP_ROTATE_F);
        putFloat(angle);
        putFloat(x);
        putFloat(y);
        putFloat(z);
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void scalef(float x, float y, float z) {
        putOp(OP_SCALE_F);
        putFloat(x);
        putFloat(y);
        putFloat(z);
        pendingMatrixOps = true;
        stateOpSeq++;
        matrixOpSeq++;
    }

    public void matrixMode(int mode) {
        putOp(OP_MATRIX_MODE);
        putInt(mode);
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

    public void spriteQuad(
            float x0, float y0, float x1, float y1,
            float x2, float y2, float x3, float y3,
            float texX, float texY, float texWidth, float texHeight) {
        putOp(OP_SPRITE_QUAD);
        putFloat(x0);
        putFloat(y0);
        putFloat(x1);
        putFloat(y1);
        putFloat(x2);
        putFloat(y2);
        putFloat(x3);
        putFloat(y3);
        putFloat(texX);
        putFloat(texY);
        putFloat(texWidth);
        putFloat(texHeight);
    }

    public int length() {
        return pos;
    }

    public int prewarmCapacity() {
        return prewarmCapacity;
    }

    /** dst 长度不得小于 length()。 */
    public void copyTo(byte[] dst) {
        System.arraycopy(buffer, 0, dst, 0, pos);
    }

    /** 拷贝 [startPos, endPos) 已录制的原始指令字节，用于软件列表重放。 */
    public byte[] copyRange(final int startPos, final int endPos) {
        if (startPos < 0 || endPos < startPos || endPos > pos) {
            throw new IllegalArgumentException(
                    "非法顶点流拷贝区间: [" + startPos + ", " + endPos + "), pos=" + pos);
        }
        return Arrays.copyOfRange(buffer, startPos, endPos);
    }

    /** 追加已录制完成的原始指令字节段；按片段元数据精确传递状态、矩阵与纹理变更序列。 */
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

    /** 移交当前缓冲所有权，调用方负责最终归还池。 */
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
        recentIndex = (recentIndex + 1) % PREWARM_WINDOW;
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
        spriteCount = 0;
        pendingMatrixOps = false;
        pendingUntrackedStateOps = false;
    }

    /** 中止未完成的次级切片录制时复位全部挂起内容（含未闭合 begin/end 深度），复用当前缓冲。 */
    public void discardPending() {
        pos = 0;
        beginDepth = 0;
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
        public long mutatedCapMask;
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

    /** 一次性扫描已捕获的保留流字节片段，汇总其可能修改的 OpenGL 状态与矩阵集合。 */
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
                default -> throw new IllegalStateException("[SSOptimizer] 顶点流损坏：未知操作码");
            }
        }
    }

    private static int readInt(final byte[] data, final int p) {
        return (data[p] << 24) | ((data[p + 1] & 0xFF) << 16)
                | ((data[p + 2] & 0xFF) << 8) | (data[p + 3] & 0xFF);
    }

    private static float readFloat(final byte[] data, final int p) {
        return Float.intBitsToFloat(readInt(data, p));
    }

    private static long readLong(final byte[] data, final int p) {
        return ((long) readInt(data, p) << 32) | (readInt(data, p + 4) & 0xFFFFFFFFL);
    }

    private static double readDouble(final byte[] data, final int p) {
        return Double.longBitsToDouble(readLong(data, p));
    }

    private void ensure(int additional) {
        if (pos + additional > buffer.length) {
            // 扩容必须经全局池借还，保证旧缓冲与新缓冲的借出计数配对。
            final int needed = Math.max(buffer.length * 2, pos + additional);
            final byte[] grown = BridgeSupport.acquireVertexStreamBuffer(needed, null);
            System.arraycopy(buffer, 0, grown, 0, pos);
            BridgeSupport.releaseVertexStreamBuffer(buffer, null);
            buffer = grown;
        }
    }

    private void putOp(byte op) {
        ensure(1);
        buffer[pos++] = op;
    }

    private void putByte(byte value) {
        ensure(1);
        buffer[pos++] = value;
    }

    private static void writeIntUnchecked(final byte[] buf, final int offset, final int value) {
        buf[offset] = (byte) (value >>> 24);
        buf[offset + 1] = (byte) (value >>> 16);
        buf[offset + 2] = (byte) (value >>> 8);
        buf[offset + 3] = (byte) value;
    }

    private void putInt(int value) {
        ensure(4);
        buffer[pos++] = (byte) (value >>> 24);
        buffer[pos++] = (byte) (value >>> 16);
        buffer[pos++] = (byte) (value >>> 8);
        buffer[pos++] = (byte) value;
    }

    private void putLong(long value) {
        ensure(8);
        buffer[pos++] = (byte) (value >>> 56);
        buffer[pos++] = (byte) (value >>> 48);
        buffer[pos++] = (byte) (value >>> 40);
        buffer[pos++] = (byte) (value >>> 32);
        buffer[pos++] = (byte) (value >>> 24);
        buffer[pos++] = (byte) (value >>> 16);
        buffer[pos++] = (byte) (value >>> 8);
        buffer[pos++] = (byte) value;
    }

    private void putFloat(float value) {
        putInt(Float.floatToRawIntBits(value));
    }

    private void putDouble(double value) {
        putLong(Double.doubleToRawLongBits(value));
    }
}
