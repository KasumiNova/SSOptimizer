package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.bridge.opengl.draw.ClientArrayScratch;
import github.kasuminova.flare2d.bridge.opengl.sprite.ModernSpriteBackend;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteBatchPlanner;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteMatrixStack;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.memory.RingSliceCursor;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.ssoptimizer.util.buffer.ResizableDirectBuffer;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * 仅渲染线程使用，将 immediate 顶点流合并为顶点数组和 DRAW 操作；double 载荷收窄为 float。
 */
public final class VertexArrayBatch implements VertexSink, AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(VertexArrayBatch.class);

    private static final boolean IS_LITTLE_ENDIAN          = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final int     INITIAL_VERTEX_CAPACITY   = 4096;
    private static final int     DRAW_RING_SEGMENTS        = 3;
    private static final int     DRAW_RING_SEGMENT_BYTES   = 4 * 1024 * 1024;
    private static final int     MAX_SHARED_QUAD_EBO_QUADS = 16_383;

    static final int MAX_RETAINED_VERTICES       = 1 << 20;
    static final int INTERMEDIATE_FLUSH_VERTICES = 65536;
    static final int INTERMEDIATE_FLUSH_OPS      = 16384;
    static final int INTERMEDIATE_FLUSH_SPRITES  = 8192;
    static final int RETAINED_SHRINK_TARGET      = 65536;
    static final int SHRINK_HYSTERESIS_REPLAYS   = 16;

    static final int FLAG_TEX       = 1;
    static final int FLAG_COLOR     = 2;
    static final int FLAG_NORM      = 4;
    static final int FLAG_MULTI_TEX = 8;

    // sso-audit:ignore-field-alignment
    static final int        OP_DRAW             = 0; // a=mode, b=first, c=count, d=extraTexStart, e=extraTexEnd, flags=段属性标志
    public static final int OP_ENABLE           = 1; // a=cap
    static final int        OP_DISABLE          = 2; // a=cap
    static final int        OP_BLEND_FUNC       = 3; // a=src, b=dst
    public static final int OP_BIND_TEXTURE     = 4; // a=texture
    static final int        OP_PUSH_MATRIX      = 5;  // 无参
    static final int        OP_POP_MATRIX       = 6;  // 无参
    static final int        OP_LOAD_IDENTITY    = 7;  // 无参
    static final int        OP_TRANSLATE_F      = 8;  // a/b/c = x/y/z 的 float 位模式
    static final int        OP_ROTATE_F         = 9;  // a/b/c/d = angle/x/y/z 的 float 位模式
    static final int        OP_SCALE_F          = 10; // a/b/c = x/y/z 的 float 位模式
    static final int        OP_MATRIX_MODE      = 11; // a=mode
    static final int        OP_SPRITE           = 12; // a=spriteIndex
    static final int        OP_UNIFORM_1I       = 13; // a=location, b=v0
    static final int        OP_UNIFORM_1F       = 14; // a=location, b=v0 的 float 位模式
    static final int        OP_UNIFORM_2F       = 15; // a=location, b/c=v0/v1 的 float 位模式
    static final int        OP_UNIFORM_3F       = 16; // a=location, b/c/d=v0/v1/v2 的 float 位模式
    static final int        OP_UNIFORM_4F       = 17; // a=location, b/c/d/e=v0/v1/v2/v3 的 float 位模式
    public static final int OP_STENCIL_FUNC     = 18; // a=func, b=ref, c=mask
    public static final int OP_STENCIL_OP       = 19; // a=fail, b=zfail, c=zpass
    public static final int OP_COLOR_MASK       = 20; // a=maskBits
    public static final int OP_ALPHA_FUNC       = 21; // a=func, b=ref 的 float 位模式
    public static final int OP_LINE_WIDTH       = 22; // a=width 的 float 位模式
    public static final int OP_HINT             = 23; // a=target, b=mode
    public static final int OP_MULTI_TEXCOORD1F = 24; // a=target, b=s 的 float 位模式
    public static final int OP_MULTI_TEXCOORD2F = 25; // a=target, b=s, c=t 的 float 位模式
    static final int        OP_NOOP             = -1;

    private static final int SEG_STRIDE          = 6; // mode, first, count, flags, extraTexStart, extraTexEnd
    private static final int OP_STRIDE           = 6; // kind, a, b, c, d, e（DRAW 的标志在 opFlags 平行数组）
    private static final int SPRITE_INT_STRIDE   = 5;   // flags, textureId, rgba, blendSrc, blendDest
    private static final int SPRITE_FLOAT_STRIDE = 11; // x, y, w, h, cx, cy, angle, u, v, tw, th

    private final ResizableDirectBuffer posOwner   = new ResizableDirectBuffer();
    private final ResizableDirectBuffer texOwner   = new ResizableDirectBuffer();
    private final ResizableDirectBuffer colorOwner = new ResizableDirectBuffer();
    private final ResizableDirectBuffer normOwner  = new ResizableDirectBuffer();

    private @Nullable ByteBuffer  posBytes;
    private @Nullable ByteBuffer  texBytes;
    private @Nullable ByteBuffer  colorBytes;
    private @Nullable ByteBuffer  normBytes;
    private @Nullable FloatBuffer posBuf;
    private @Nullable FloatBuffer texBuf;
    private @Nullable ByteBuffer  colorBuf;
    private @Nullable FloatBuffer normBuf;

    private int vertexCapacity;

    private int[]   segments     = new int[SEG_STRIDE * 64];
    private int     segmentCount;
    private int[]   ops          = new int[OP_STRIDE * 128];
    private int[]   opFlags      = new int[128];
    private int     opCount;
    private int[]   spriteInts   = new int[SPRITE_INT_STRIDE * 64];
    private float[] spriteFloats = new float[SPRITE_FLOAT_STRIDE * 64];
    private int     spriteCount;

    private final ModernSpriteBackend spriteBackend = new ModernSpriteBackend();
    private final SpriteMatrixStack   drawFoldStack = new SpriteMatrixStack();

    private final StreamingRingBuffer drawRingBuffer;
    private final RingSliceCursor     uploadedSliceCursor = new RingSliceCursor();

    private final StreamingRingBuffer.BufferWriter drawVboWriter = this::writeDrawBatchToRing;

    private int     pendingUploadPosBytes;
    private int     pendingUploadTexBytes;
    private int     pendingUploadColorBytes;
    private int     pendingUploadNormBytes;
    private boolean oversizedDrawBatchLogged;

    private int     privateDrawVaoId;
    private int     privateDrawVaoContextEpoch;
    private int     privateDrawVaoEboId;
    private boolean privateDrawVaoTexOn;
    private boolean privateDrawVaoColorOn;
    private boolean privateDrawVaoNormOn;

    private int vertexCount;
    private int lastBatchVertices;
    private int lowUsageReplays;

    private int drawStamp;

    private int[]     capIds       = new int[8];
    private int[]     capOpIndex   = new int[8];
    private int[]     capDrawStamp = new int[8];
    private boolean[] capIsEnable  = new boolean[8];

    private boolean[] capObservedKnown  = new boolean[8];
    private boolean[] capObservedEnable = new boolean[8];
    private int       capEntryCount;

    private boolean blendKnown;
    private int     lastBlendSrc;
    private int     lastBlendDst;
    private int     lastBlendOp;
    private int     lastBlendDrawStamp;

    private boolean bindKnown;
    private int     lastBind;
    private int     lastBindOp;
    private int     lastBindDrawStamp;

    private boolean stencilFuncKnown;
    private int     lastStencilFunc;
    private int     lastStencilRef;
    private int     lastStencilMask;
    private int     lastStencilFuncOp;
    private int     lastStencilFuncDrawStamp;

    private boolean stencilOpKnown;
    private int     lastStencilOpFail;
    private int     lastStencilOpZfail;
    private int     lastStencilOpZpass;
    private int     lastStencilOpOp;
    private int     lastStencilOpDrawStamp;

    private boolean colorMaskKnown;
    private int     lastColorMaskBits;
    private int     lastColorMaskOp;
    private int     lastColorMaskDrawStamp;

    private boolean alphaFuncKnown;
    private int     lastAlphaFunc;
    private int     lastAlphaRefBits;
    private int     lastAlphaFuncOp;
    private int     lastAlphaFuncDrawStamp;

    private boolean lineWidthKnown;
    private int     lastLineWidthBits;
    private int     lastLineWidthOp;
    private int     lastLineWidthDrawStamp;

    private int[] hintTargets   = new int[4];
    private int[] hintModes     = new int[4];
    private int[] hintOpIndex   = new int[4];
    private int[] hintDrawStamp = new int[4];
    private int   hintEntryCount;

    private float curS;
    private float curT;
    private byte  curR;
    private byte  curG;
    private byte  curB;
    private byte  curA;
    private int   curColorPacked;
    private float curNx;
    private float curNy;
    private float curNz = 1.0f;
    /**
     * 未出现的属性不启用数组，顶点沿用外部 current 值。
     */
    private int   definedFlags;

    private int openMode = -1;
    private int openStart;
    private int openFlags;
    private int openExtraTexStart;

    // 仅在图元内部出现非 GL_TEXTURE0 的多纹理坐标时懒分配，稳态零堆内存占用。
    private int @Nullable []     extraTexVertexIdx;
    private int @Nullable []     extraTexTarget;
    private float @Nullable []   extraTexS;
    private float @Nullable []   extraTexT;
    private boolean @Nullable [] extraTexIs1f;

    private int extraTexCount;

    public VertexArrayBatch() {
        final FlareGlHost host = BridgeSupport.flareHost();
        this.drawRingBuffer = StreamingRingBuffer.create(
                host.backend(),
                () -> ClientArrayScratch.effectiveRingCapabilities(host),
                DRAW_RING_SEGMENT_BYTES * DRAW_RING_SEGMENTS,
                DRAW_RING_SEGMENTS);
        allocateBuffers(INITIAL_VERTEX_CAPACITY);
    }

    private void allocateBuffers(final int vertices) {
        final int posLen = Math.multiplyExact(vertices, 12);
        final int texLen = Math.multiplyExact(vertices, 8);
        final int colorLen = Math.multiplyExact(vertices, 4);
        posOwner.close();
        texOwner.close();
        colorOwner.close();
        normOwner.close();
        posBytes = null;
        texBytes = null;
        colorBytes = null;
        normBytes = null;
        posBuf = null;
        texBuf = null;
        colorBuf = null;
        normBuf = null;
        vertexCapacity = 0;

        posBytes = posOwner.ensureCapacity(posLen);
        posBuf = posBytes.asFloatBuffer();
        texBytes = texOwner.ensureCapacity(texLen);
        texBuf = texBytes.asFloatBuffer();
        colorBytes = colorOwner.ensureCapacity(colorLen);
        colorBytes.order(ByteOrder.nativeOrder());
        colorBuf = colorBytes;
        vertexCapacity = vertices;
    }

    private void ensureNormBufferAllocated() {
        if (normBytes != null) {
            return;
        }
        final int normLen = Math.multiplyExact(vertexCapacity, 12);
        normBytes = normOwner.ensureCapacity(normLen);
        normBytes.clear();
        normBuf = normBytes.asFloatBuffer();
    }

    @Override
    public void close() {
        posOwner.close();
        texOwner.close();
        colorOwner.close();
        normOwner.close();
        posBytes = null;
        texBytes = null;
        colorBytes = null;
        normBytes = null;
        posBuf = null;
        texBuf = null;
        colorBuf = null;
        normBuf = null;
        vertexCapacity = 0;
        if (privateDrawVaoId != 0) {
            final FlareGlHost host = BridgeSupport.flareHost();
            if (privateDrawVaoContextEpoch == host.contextEpoch()) {
                host.backend().deleteVertexArray(privateDrawVaoId);
            }
            resetPrivateDrawVaoState();
        }
        spriteBackend.close();
        drawRingBuffer.close();
    }

    private void resetPrivateDrawVaoState() {
        privateDrawVaoId = 0;
        privateDrawVaoContextEpoch = 0;
        privateDrawVaoEboId = 0;
        privateDrawVaoTexOn = false;
        privateDrawVaoColorOn = false;
        privateDrawVaoNormOn = false;
    }

    static boolean shouldUseSharedQuadEbo(final int mode, final int count, final boolean supportsBaseVertex) {
        return mode == GL11.GL_QUADS
                && supportsBaseVertex
                && count > 0
                && (count & 3) == 0;
    }

    static boolean canUsePrivateVaoDraw(final int mode, final int count, final boolean supportsBaseVertex) {
        if (count <= 0) {
            return false;
        }
        return switch (mode) {
            case GL11.GL_TRIANGLES, GL11.GL_TRIANGLE_STRIP, GL11.GL_TRIANGLE_FAN,
                 GL11.GL_LINES, GL11.GL_LINE_STRIP, GL11.GL_LINE_LOOP, GL11.GL_POINTS ->
                true;
            case GL11.GL_QUADS -> shouldUseSharedQuadEbo(mode, count, supportsBaseVertex);
            default -> false;
        };
    }

    @Override
    public void startReplay() {
        final int prevVertices = Math.max(lastBatchVertices, vertexCount);
        lastBatchVertices = 0;
        if (vertexCapacity() > MAX_RETAINED_VERTICES) {
            if (prevVertices > RETAINED_SHRINK_TARGET) {
                lowUsageReplays = 0;
            } else if (++lowUsageReplays >= SHRINK_HYSTERESIS_REPLAYS) {
                allocateBuffers(RETAINED_SHRINK_TARGET);
                lowUsageReplays = 0;
            }
        } else {
            lowUsageReplays = 0;
        }
        // 跨批次复用前必须恢复完整 limit，绝对 put 也受 limit 约束。
        Objects.requireNonNull(posBuf).clear();
        Objects.requireNonNull(texBuf).clear();
        Objects.requireNonNull(colorBuf).clear();
        if (normBuf != null) {
            normBuf.clear();
        }
        segmentCount = 0;
        opCount = 0;
        spriteCount = 0;
        vertexCount = 0;
        definedFlags = 0;
        curS = 0.0f;
        curT = 0.0f;
        curR = 0;
        curG = 0;
        curB = 0;
        curA = 0;
        curColorPacked = 0;
        curNx = 0.0f;
        curNy = 0.0f;
        curNz = 1.0f;
        openMode = -1;
        openExtraTexStart = 0;
        extraTexCount = 0;
        drawStamp = 0;
        capEntryCount = 0;
        blendKnown = false;
        bindKnown = false;
        stencilFuncKnown = false;
        stencilOpKnown = false;
        colorMaskKnown = false;
        alphaFuncKnown = false;
        lineWidthKnown = false;
        hintEntryCount = 0;
    }

    /**
     * 回放结束：排出残余图元段（由 {@link VertexStream#replay} 回调）。
     */
    @Override
    public void finishReplay() {
        flushSegmentsToOps();
    }

    @Override
    public void begin(final int mode) {
        closeOpenSegment();
        openMode = mode;
        openStart = vertexCount;
        openFlags = definedFlags;
        openExtraTexStart = extraTexCount;
    }

    @Override
    public void end() {
        closeOpenSegment();
    }

    @Override
    public void vertex2f(final float x, final float y) {
        appendVertex(x, y, 0.0f);
    }

    @Override
    public void vertex3f(final float x, final float y, final float z) {
        appendVertex(x, y, z);
    }

    @Override
    public void vertex2d(final double x, final double y) {
        appendVertex((float) x, (float) y, 0.0f);
    }

    @Override
    public void vertex3d(final double x, final double y, final double z) {
        appendVertex((float) x, (float) y, (float) z);
    }

    @Override
    public void texCoord2f(final float s, final float t) {
        activateAttribute(FLAG_TEX);
        curS = s;
        curT = t;
    }

    @Override
    public void texCoord2d(final double s, final double t) {
        activateAttribute(FLAG_TEX);
        curS = (float) s;
        curT = (float) t;
    }

    @Override
    public void multiTexCoord1f(final int target, final float s) {
        if (openMode == -1) {
            if (target == GL13.GL_TEXTURE0) {
                curS = s;
                curT = 0.0f;
            }
            flushSegmentsToOps();
            addOp(OP_MULTI_TEXCOORD1F, target, Float.floatToRawIntBits(s), 0, 0, 0, 0);
            return;
        }
        if (target == GL13.GL_TEXTURE0) {
            texCoord2f(s, 0.0f);
            return;
        }
        appendExtraTexCoord(vertexCount, target, s, 0.0f, true);
        openFlags |= FLAG_MULTI_TEX;
    }

    @Override
    public void multiTexCoord2f(final int target, final float s, final float t) {
        if (openMode == -1) {
            if (target == GL13.GL_TEXTURE0) {
                curS = s;
                curT = t;
            }
            flushSegmentsToOps();
            addOp(OP_MULTI_TEXCOORD2F, target, Float.floatToRawIntBits(s), Float.floatToRawIntBits(t), 0, 0, 0);
            return;
        }
        if (target == GL13.GL_TEXTURE0) {
            texCoord2f(s, t);
            return;
        }
        appendExtraTexCoord(vertexCount, target, s, t, false);
        openFlags |= FLAG_MULTI_TEX;
    }

    private void appendExtraTexCoord(final int vertexIndex, final int target,
                                     final float s, final float t, final boolean is1f) {
        int[] vIdx = extraTexVertexIdx;
        int[] targets = extraTexTarget;
        float[] ss = extraTexS;
        float[] ts = extraTexT;
        boolean[] is1fs = extraTexIs1f;
        if (vIdx == null || targets == null || ss == null || ts == null || is1fs == null) {
            final int init = 32;
            vIdx = new int[init];
            targets = new int[init];
            ss = new float[init];
            ts = new float[init];
            is1fs = new boolean[init];
            extraTexVertexIdx = vIdx;
            extraTexTarget = targets;
            extraTexS = ss;
            extraTexT = ts;
            extraTexIs1f = is1fs;
        } else if (extraTexCount == vIdx.length) {
            final int grown = vIdx.length * 2;
            vIdx = Arrays.copyOf(vIdx, grown);
            targets = Arrays.copyOf(targets, grown);
            ss = Arrays.copyOf(ss, grown);
            ts = Arrays.copyOf(ts, grown);
            is1fs = Arrays.copyOf(is1fs, grown);
            extraTexVertexIdx = vIdx;
            extraTexTarget = targets;
            extraTexS = ss;
            extraTexT = ts;
            extraTexIs1f = is1fs;
        }
        final int idx = extraTexCount++;
        vIdx[idx] = vertexIndex;
        targets[idx] = target;
        ss[idx] = s;
        ts[idx] = t;
        is1fs[idx] = is1f;
    }

    @Override
    public void color4ub(final byte red, final byte green, final byte blue, final byte alpha) {
        activateAttribute(FLAG_COLOR);
        curR = red;
        curG = green;
        curB = blue;
        curA = alpha;
        curColorPacked = packRgbaNative(red, green, blue, alpha);
    }

    @Override
    public void color3ub(final byte red, final byte green, final byte blue) {
        color4ub(red, green, blue, (byte) 255);
    }

    @Override
    public void color3f(final float red, final float green, final float blue) {
        color4ub(floatToUByte(red), floatToUByte(green), floatToUByte(blue), (byte) 255);
    }

    @Override
    public void color4f(final float red, final float green, final float blue, final float alpha) {
        color4ub(floatToUByte(red), floatToUByte(green), floatToUByte(blue), floatToUByte(alpha));
    }

    @Override
    public void color3d(final double red, final double green, final double blue) {
        color3f((float) red, (float) green, (float) blue);
    }

    @Override
    public void normal3f(final float nx, final float ny, final float nz) {
        activateAttribute(FLAG_NORM);
        curNx = nx;
        curNy = ny;
        curNz = nz;
    }

    @Override
    public void spriteQuad(final float x0, final float y0, final float x1, final float y1,
                           final float x2, final float y2, final float x3, final float y3,
                           final float texX, final float texY, final float texWidth, final float texHeight) {
        activateAttribute(FLAG_TEX);
        begin(GL11.GL_QUADS);
        curS = texX;
        curT = texY;
        appendVertex(x0, y0, 0.0f);
        curT = texY + texHeight;
        appendVertex(x1, y1, 0.0f);
        curS = texX + texWidth;
        appendVertex(x2, y2, 0.0f);
        curT = texY;
        appendVertex(x3, y3, 0.0f);
        end();
    }

    @Override
    public void enable(final int cap) {
        applyCap(cap, true);
    }

    @Override
    public void disable(final int cap) {
        applyCap(cap, false);
    }

    /**
     * 合并同一绘制间隔内的能力开关：仅当新目标态恰好回退到此前已由更早 OP_DRAW 观测生效的
     * GPU 状态时才抵消为 OP_NOOP；若批前真实 GPU 状态未知或翻向非观测态，则原地覆写前一条待发操作。
     */
    private void applyCap(final int cap, final boolean wantEnable) {
        flushSegmentsToOps();
        final int idx = findCap(cap);
        if (idx >= 0) {
            if (capIsEnable[idx] == wantEnable) {
                return;
            }
            if (capDrawStamp[idx] == drawStamp) {
                if (capObservedKnown[idx] && capObservedEnable[idx] == wantEnable) {
                    ops[capOpIndex[idx] * OP_STRIDE] = OP_NOOP;
                    capIsEnable[idx] = wantEnable;
                    capDrawStamp[idx] = -1;
                    capOpIndex[idx] = -1;
                    return;
                }
                ops[capOpIndex[idx] * OP_STRIDE] = wantEnable ? OP_ENABLE : OP_DISABLE;
                capIsEnable[idx] = wantEnable;
                return;
            }
            capObservedKnown[idx] = true;
            capObservedEnable[idx] = capIsEnable[idx];
            addOp(wantEnable ? OP_ENABLE : OP_DISABLE, cap, 0, 0, 0, 0);
            capOpIndex[idx] = opCount - 1;
            capDrawStamp[idx] = drawStamp;
            capIsEnable[idx] = wantEnable;
            return;
        }
        addOp(wantEnable ? OP_ENABLE : OP_DISABLE, cap, 0, 0, 0, 0);
        appendCapEntry(cap, opCount - 1, wantEnable);
    }

    @Override
    public void blendFunc(final int src, final int dst) {
        flushSegmentsToOps();
        if (blendKnown) {
            if (lastBlendSrc == src && lastBlendDst == dst) {
                return;
            }
            if (lastBlendDrawStamp == drawStamp) {
                ops[lastBlendOp * OP_STRIDE + 1] = src;
                ops[lastBlendOp * OP_STRIDE + 2] = dst;
                lastBlendSrc = src;
                lastBlendDst = dst;
                return;
            }
        }
        addOp(OP_BLEND_FUNC, src, dst, 0, 0, 0);
        blendKnown = true;
        lastBlendSrc = src;
        lastBlendDst = dst;
        lastBlendOp = opCount - 1;
        lastBlendDrawStamp = drawStamp;
    }

    @Override
    public void bindTexture(final int texture) {
        flushSegmentsToOps();
        if (bindKnown) {
            if (lastBind == texture) {
                return;
            }
            if (lastBindDrawStamp == drawStamp) {
                ops[lastBindOp * OP_STRIDE + 1] = texture;
                lastBind = texture;
                return;
            }
        }
        addOp(OP_BIND_TEXTURE, texture, 0, 0, 0, 0);
        bindKnown = true;
        lastBind = texture;
        lastBindOp = opCount - 1;
        lastBindDrawStamp = drawStamp;
    }

    @Override
    public void pushMatrix() {
        flushSegmentsToOps();
        addOp(OP_PUSH_MATRIX, 0, 0, 0, 0, 0);
    }

    @Override
    public void popMatrix() {
        flushSegmentsToOps();
        addOp(OP_POP_MATRIX, 0, 0, 0, 0, 0);
    }

    @Override
    public void loadIdentity() {
        flushSegmentsToOps();
        addOp(OP_LOAD_IDENTITY, 0, 0, 0, 0, 0);
    }

    @Override
    public void translatef(final float x, final float y, final float z) {
        flushSegmentsToOps();
        addOp(OP_TRANSLATE_F, Float.floatToRawIntBits(x), Float.floatToRawIntBits(y),
                Float.floatToRawIntBits(z), 0, 0);
    }

    @Override
    public void rotatef(final float angle, final float x, final float y, final float z) {
        flushSegmentsToOps();
        addOp(OP_ROTATE_F, Float.floatToRawIntBits(angle), Float.floatToRawIntBits(x),
                Float.floatToRawIntBits(y), Float.floatToRawIntBits(z), 0);
    }

    @Override
    public void scalef(final float x, final float y, final float z) {
        flushSegmentsToOps();
        addOp(OP_SCALE_F, Float.floatToRawIntBits(x), Float.floatToRawIntBits(y),
                Float.floatToRawIntBits(z), 0, 0);
    }

    @Override
    public void matrixMode(final int mode) {
        flushSegmentsToOps();
        addOp(OP_MATRIX_MODE, mode, 0, 0, 0, 0);
    }

    @Override
    public void uniform1i(final int location, final int v0) {
        flushSegmentsToOps();
        addOp(OP_UNIFORM_1I, location, v0, 0, 0, 0, 0);
    }

    @Override
    public void uniform1f(final int location, final float v0) {
        flushSegmentsToOps();
        addOp(OP_UNIFORM_1F, location, Float.floatToRawIntBits(v0), 0, 0, 0, 0);
    }

    @Override
    public void uniform2f(final int location, final float v0, final float v1) {
        flushSegmentsToOps();
        addOp(OP_UNIFORM_2F, location, Float.floatToRawIntBits(v0), Float.floatToRawIntBits(v1), 0, 0, 0);
    }

    @Override
    public void uniform3f(final int location, final float v0, final float v1, final float v2) {
        flushSegmentsToOps();
        addOp(OP_UNIFORM_3F, location, Float.floatToRawIntBits(v0), Float.floatToRawIntBits(v1),
                Float.floatToRawIntBits(v2), 0, 0);
    }

    @Override
    public void uniform4f(final int location, final float v0, final float v1, final float v2, final float v3) {
        flushSegmentsToOps();
        addOp(OP_UNIFORM_4F, location, Float.floatToRawIntBits(v0), Float.floatToRawIntBits(v1),
                Float.floatToRawIntBits(v2), Float.floatToRawIntBits(v3), 0);
    }

    @Override
    public void stencilFunc(final int func, final int ref, final int mask) {
        flushSegmentsToOps();
        if (stencilFuncKnown) {
            if (lastStencilFunc == func && lastStencilRef == ref && lastStencilMask == mask) {
                return;
            }
            if (lastStencilFuncDrawStamp == drawStamp) {
                final int base = lastStencilFuncOp * OP_STRIDE;
                ops[base + 1] = func;
                ops[base + 2] = ref;
                ops[base + 3] = mask;
                lastStencilFunc = func;
                lastStencilRef = ref;
                lastStencilMask = mask;
                return;
            }
        }
        addOp(OP_STENCIL_FUNC, func, ref, mask, 0, 0);
        stencilFuncKnown = true;
        lastStencilFunc = func;
        lastStencilRef = ref;
        lastStencilMask = mask;
        lastStencilFuncOp = opCount - 1;
        lastStencilFuncDrawStamp = drawStamp;
    }

    @Override
    public void stencilOp(final int fail, final int zfail, final int zpass) {
        flushSegmentsToOps();
        if (stencilOpKnown) {
            if (lastStencilOpFail == fail && lastStencilOpZfail == zfail && lastStencilOpZpass == zpass) {
                return;
            }
            if (lastStencilOpDrawStamp == drawStamp) {
                final int base = lastStencilOpOp * OP_STRIDE;
                ops[base + 1] = fail;
                ops[base + 2] = zfail;
                ops[base + 3] = zpass;
                lastStencilOpFail = fail;
                lastStencilOpZfail = zfail;
                lastStencilOpZpass = zpass;
                return;
            }
        }
        addOp(OP_STENCIL_OP, fail, zfail, zpass, 0, 0);
        stencilOpKnown = true;
        lastStencilOpFail = fail;
        lastStencilOpZfail = zfail;
        lastStencilOpZpass = zpass;
        lastStencilOpOp = opCount - 1;
        lastStencilOpDrawStamp = drawStamp;
    }

    @Override
    public void colorMask(final int maskBits) {
        flushSegmentsToOps();
        final int bits = maskBits & 0xF;
        if (colorMaskKnown) {
            if (lastColorMaskBits == bits) {
                return;
            }
            if (lastColorMaskDrawStamp == drawStamp) {
                ops[lastColorMaskOp * OP_STRIDE + 1] = bits;
                lastColorMaskBits = bits;
                return;
            }
        }
        addOp(OP_COLOR_MASK, bits, 0, 0, 0, 0);
        colorMaskKnown = true;
        lastColorMaskBits = bits;
        lastColorMaskOp = opCount - 1;
        lastColorMaskDrawStamp = drawStamp;
    }

    @Override
    public void alphaFunc(final int func, final float ref) {
        flushSegmentsToOps();
        final int refBits = Float.floatToRawIntBits(ref);
        if (alphaFuncKnown) {
            if (lastAlphaFunc == func && lastAlphaRefBits == refBits) {
                return;
            }
            if (lastAlphaFuncDrawStamp == drawStamp) {
                final int base = lastAlphaFuncOp * OP_STRIDE;
                ops[base + 1] = func;
                ops[base + 2] = refBits;
                lastAlphaFunc = func;
                lastAlphaRefBits = refBits;
                return;
            }
        }
        addOp(OP_ALPHA_FUNC, func, refBits, 0, 0, 0);
        alphaFuncKnown = true;
        lastAlphaFunc = func;
        lastAlphaRefBits = refBits;
        lastAlphaFuncOp = opCount - 1;
        lastAlphaFuncDrawStamp = drawStamp;
    }

    @Override
    public void lineWidth(final float width) {
        flushSegmentsToOps();
        final int widthBits = Float.floatToRawIntBits(width);
        if (lineWidthKnown) {
            if (lastLineWidthBits == widthBits) {
                return;
            }
            if (lastLineWidthDrawStamp == drawStamp) {
                ops[lastLineWidthOp * OP_STRIDE + 1] = widthBits;
                lastLineWidthBits = widthBits;
                return;
            }
        }
        addOp(OP_LINE_WIDTH, widthBits, 0, 0, 0, 0);
        lineWidthKnown = true;
        lastLineWidthBits = widthBits;
        lastLineWidthOp = opCount - 1;
        lastLineWidthDrawStamp = drawStamp;
    }

    @Override
    public void hint(final int target, final int mode) {
        flushSegmentsToOps();
        for (int i = 0; i < hintEntryCount; i++) {
            if (hintTargets[i] == target) {
                if (hintModes[i] == mode) {
                    return;
                }
                if (hintDrawStamp[i] == drawStamp) {
                    ops[hintOpIndex[i] * OP_STRIDE + 2] = mode;
                    hintModes[i] = mode;
                    return;
                }
                addOp(OP_HINT, target, mode, 0, 0, 0);
                hintModes[i] = mode;
                hintOpIndex[i] = opCount - 1;
                hintDrawStamp[i] = drawStamp;
                return;
            }
        }
        addOp(OP_HINT, target, mode, 0, 0, 0);
        if (hintEntryCount == hintTargets.length) {
            final int grown = hintTargets.length * 2;
            hintTargets = Arrays.copyOf(hintTargets, grown);
            hintModes = Arrays.copyOf(hintModes, grown);
            hintOpIndex = Arrays.copyOf(hintOpIndex, grown);
            hintDrawStamp = Arrays.copyOf(hintDrawStamp, grown);
        }
        hintTargets[hintEntryCount] = target;
        hintModes[hintEntryCount] = mode;
        hintOpIndex[hintEntryCount] = opCount - 1;
        hintDrawStamp[hintEntryCount] = drawStamp;
        hintEntryCount++;
    }

    @Override
    public void appendTextQuads(final float[] coords8PerQuad, final int quadOffset, final int quadCount,
                                final float offsetX, final float offsetY, final float scale,
                                final int r, final int g, final int b, final int a) {
        if (quadCount <= 0) {
            return;
        }
        activateAttribute(FLAG_TEX);
        activateAttribute(FLAG_COLOR);
        final byte rb = (byte) r;
        final byte gb = (byte) g;
        final byte bb = (byte) b;
        final byte ab = (byte) a;
        curR = rb;
        curG = gb;
        curB = bb;
        curA = ab;
        final int packedColor = packRgbaNative(rb, gb, bb, ab);
        curColorPacked = packedColor;
        ensureVertexCapacity(vertexCount + quadCount * 4);
        final FloatBuffer pb = Objects.requireNonNull(posBuf);
        final FloatBuffer tb = Objects.requireNonNull(texBuf);
        final ByteBuffer cb = Objects.requireNonNull(colorBuf);
        final boolean writeNorm = (definedFlags & FLAG_NORM) != 0;
        final FloatBuffer nb = writeNorm ? Objects.requireNonNull(normBuf) : null;
        final float nx = curNx;
        final float ny = curNy;
        final float nz = curNz;
        int vi = vertexCount;
        int idx = quadOffset * 8;
        float lastS = curS;
        float lastT = curT;
        for (int q = 0; q < quadCount; q++) {
            final float xL = offsetX + coords8PerQuad[idx] * scale;
            final float yT = offsetY + coords8PerQuad[idx + 1] * scale;
            final float xR = offsetX + coords8PerQuad[idx + 2] * scale;
            final float yB = offsetY + coords8PerQuad[idx + 3] * scale;
            final float u0 = coords8PerQuad[idx + 4];
            final float v0 = coords8PerQuad[idx + 5];
            final float u1 = coords8PerQuad[idx + 6];
            final float v1 = coords8PerQuad[idx + 7];

            final int p0 = vi * 3;
            pb.put(p0, xL);
            pb.put(p0 + 1, yT);
            pb.put(p0 + 2, 0.0f);
            pb.put(p0 + 3, xL);
            pb.put(p0 + 4, yB);
            pb.put(p0 + 5, 0.0f);
            pb.put(p0 + 6, xR);
            pb.put(p0 + 7, yB);
            pb.put(p0 + 8, 0.0f);
            pb.put(p0 + 9, xR);
            pb.put(p0 + 10, yT);
            pb.put(p0 + 11, 0.0f);

            final int t0 = vi * 2;
            tb.put(t0, u0);
            tb.put(t0 + 1, v1);
            tb.put(t0 + 2, u0);
            tb.put(t0 + 3, v0);
            tb.put(t0 + 4, u1);
            tb.put(t0 + 5, v0);
            tb.put(t0 + 6, u1);
            tb.put(t0 + 7, v1);

            final int c0 = vi << 2;
            cb.putInt(c0, packedColor);
            cb.putInt(c0 + 4, packedColor);
            cb.putInt(c0 + 8, packedColor);
            cb.putInt(c0 + 12, packedColor);

            if (nb != null) {
                int n0 = p0;
                for (int k = 0; k < 4; k++) {
                    nb.put(n0, nx);
                    nb.put(n0 + 1, ny);
                    nb.put(n0 + 2, nz);
                    n0 += 3;
                }
            }

            vi += 4;
            idx += 8;
            lastS = u1;
            lastT = v1;
        }
        curS = lastS;
        curT = lastT;
        vertexCount = vi;
    }

    @Override
    public void sprite(final int flags, final int textureId, final int rgba, final int blendSrc, final int blendDest,
                       final float x, final float y, final float width, final float height,
                       final float centerX, final float centerY, final float angle,
                       final float u, final float v, final float texWidth, final float texHeight) {
        flushSegmentsToOps();
        if (spriteCount * SPRITE_INT_STRIDE == spriteInts.length) {
            spriteInts = Arrays.copyOf(spriteInts, spriteInts.length * 2);
            spriteFloats = Arrays.copyOf(spriteFloats, spriteFloats.length * 2);
        }
        final int idx = spriteCount++;
        final int iBase = idx * SPRITE_INT_STRIDE;
        spriteInts[iBase] = flags;
        spriteInts[iBase + 1] = textureId;
        spriteInts[iBase + 2] = rgba;
        spriteInts[iBase + 3] = blendSrc;
        spriteInts[iBase + 4] = blendDest;
        final int fBase = idx * SPRITE_FLOAT_STRIDE;
        spriteFloats[fBase] = x;
        spriteFloats[fBase + 1] = y;
        spriteFloats[fBase + 2] = width;
        spriteFloats[fBase + 3] = height;
        spriteFloats[fBase + 4] = centerX;
        spriteFloats[fBase + 5] = centerY;
        spriteFloats[fBase + 6] = angle;
        spriteFloats[fBase + 7] = u;
        spriteFloats[fBase + 8] = v;
        spriteFloats[fBase + 9] = texWidth;
        spriteFloats[fBase + 10] = texHeight;

        capEntryCount = 0;
        blendKnown = false;
        bindKnown = false;
        drawStamp++;
        definedFlags |= FLAG_COLOR;
        curR = (byte) (rgba >>> 24);
        curG = (byte) (rgba >>> 16);
        curB = (byte) (rgba >>> 8);
        curA = (byte) rgba;
        curColorPacked = packRgbaNative(curR, curG, curB, curA);
        addOp(OP_SPRITE, idx, 0, 0, 0, 0);
    }

    private int findCap(final int cap) {
        for (int i = 0; i < capEntryCount; i++) {
            if (capIds[i] == cap) {
                return i;
            }
        }
        return -1;
    }

    private void appendCapEntry(final int cap, final int opIndex, final boolean isEnable) {
        if (capEntryCount == capIds.length) {
            final int grown = capIds.length * 2;
            capIds = Arrays.copyOf(capIds, grown);
            capOpIndex = Arrays.copyOf(capOpIndex, grown);
            capDrawStamp = Arrays.copyOf(capDrawStamp, grown);
            capIsEnable = Arrays.copyOf(capIsEnable, grown);
            capObservedKnown = Arrays.copyOf(capObservedKnown, grown);
            capObservedEnable = Arrays.copyOf(capObservedEnable, grown);
        }
        capIds[capEntryCount] = cap;
        capOpIndex[capEntryCount] = opIndex;
        capDrawStamp[capEntryCount] = drawStamp;
        capIsEnable[capEntryCount] = isEnable;
        capObservedKnown[capEntryCount] = false;
        capObservedEnable[capEntryCount] = false;
        capEntryCount++;
    }

    /**
     * 属性在段中首次出现时先切分图元段，避免同段混用两种数组语义。
     */
    private void activateAttribute(final int flag) {
        if ((definedFlags & flag) != 0) {
            return;
        }
        definedFlags |= flag;
        if (flag == FLAG_NORM) {
            ensureNormBufferAllocated();
        }
        if (openMode == -1) {
            return;
        }
        if (vertexCount > openStart) {
            final int mode = openMode;
            closeOpenSegment();
            openMode = mode;
            openStart = vertexCount;
            openExtraTexStart = extraTexCount;
            openFlags = definedFlags;
        } else {
            openFlags = (openFlags & FLAG_MULTI_TEX) | definedFlags;
        }
    }

    private void appendVertex(final float x, final float y, final float z) {
        final int vi = vertexCount;
        if (vi >= vertexCapacity) {
            growVertexCapacity(vi + 1);
        }
        final int p3 = vi * 3;
        final FloatBuffer pb = Objects.requireNonNull(posBuf);
        pb.put(p3, x);
        pb.put(p3 + 1, y);
        pb.put(p3 + 2, z);
        final int flags = definedFlags;
        if ((flags & FLAG_TEX) != 0) {
            final int p2 = vi << 1;
            final FloatBuffer tb = Objects.requireNonNull(texBuf);
            tb.put(p2, curS);
            tb.put(p2 + 1, curT);
        }
        if ((flags & FLAG_COLOR) != 0) {
            Objects.requireNonNull(colorBuf).putInt(vi << 2, curColorPacked);
        }
        if ((flags & FLAG_NORM) != 0) {
            final FloatBuffer nb = Objects.requireNonNull(normBuf);
            nb.put(p3, curNx);
            nb.put(p3 + 1, curNy);
            nb.put(p3 + 2, curNz);
        }
        vertexCount = vi + 1;
    }

    private void closeOpenSegment() {
        if (openMode == -1) {
            return;
        }
        final int count = vertexCount - openStart;
        final int extraStart = openExtraTexStart;
        final int extraEnd = extraTexCount;
        if (count > 0) {
            if (segmentCount * SEG_STRIDE == segments.length) {
                final int[] grown = new int[segments.length * 2];
                System.arraycopy(segments, 0, grown, 0, segments.length);
                segments = grown;
            }
            final int base = segmentCount * SEG_STRIDE;
            segments[base] = openMode;
            segments[base + 1] = openStart;
            segments[base + 2] = count;
            segments[base + 3] = openFlags;
            segments[base + 4] = extraStart;
            segments[base + 5] = extraEnd;
            segmentCount++;
        } else if (extraEnd > extraStart) {
            // 空图元段内修改了非零纹理单元 current 坐标时不得丢弃，按顺序转为独立多纹理状态指令。
            openMode = -1;
            flushPendingSegmentsOnly();
            final boolean[] is1fs = Objects.requireNonNull(extraTexIs1f);
            final int[] targets = Objects.requireNonNull(extraTexTarget);
            final float[] ss = Objects.requireNonNull(extraTexS);
            final float[] ts = Objects.requireNonNull(extraTexT);
            for (int i = extraStart; i < extraEnd; i++) {
                if (is1fs[i]) {
                    addOp(OP_MULTI_TEXCOORD1F, targets[i], Float.floatToRawIntBits(ss[i]), 0, 0, 0, 0);
                } else {
                    addOp(OP_MULTI_TEXCOORD2F, targets[i],
                            Float.floatToRawIntBits(ss[i]), Float.floatToRawIntBits(ts[i]), 0, 0, 0);
                }
            }
            return;
        }
        openMode = -1;
    }

    private void flushPendingSegmentsOnly() {
        for (int i = 0; i < segmentCount; i++) {
            final int base = i * SEG_STRIDE;
            addOp(OP_DRAW, segments[base], segments[base + 1], segments[base + 2],
                    segments[base + 4], segments[base + 5], segments[base + 3]);
        }
        segmentCount = 0;
    }

    private void flushSegmentsToOps() {
        closeOpenSegment();
        flushPendingSegmentsOnly();
    }

    /**
     * 仅合并固定顶点数且前段对齐图元边界的离散图元，连续图元一律不合并。
     */
    private static boolean canMergeDraw(final int mode, final int prevCount) {
        final int stride = switch (mode) {
            case GL11.GL_POINTS -> 1;
            case GL11.GL_LINES -> 2;
            case GL11.GL_TRIANGLES -> 3;
            case GL11.GL_QUADS -> 4;
            default -> 0;
        };
        return stride > 0 && prevCount % stride == 0;
    }

    private void addOp(final int kind, final int a, final int b, final int c, final int d, final int flags) {
        addOp(kind, a, b, c, d, 0, flags);
    }

    private void addOp(final int kind, final int a, final int b, final int c, final int d, final int e,
                       final int flags) {
        if (kind == OP_DRAW) {
            // 只能跨已抵消状态合并相邻 DRAW，且不得跨矩阵操作或图元边界。
            int prev = opCount - 1;
            while (prev >= 0 && ops[prev * OP_STRIDE] == OP_NOOP) {
                prev--;
            }
            if ((flags & FLAG_MULTI_TEX) == 0
                    && prev >= 0 && ops[prev * OP_STRIDE] == OP_DRAW
                    && ops[prev * OP_STRIDE + 1] == a
                    && opFlags[prev] == flags
                    && ops[prev * OP_STRIDE + 2] + ops[prev * OP_STRIDE + 3] == b
                    && canMergeDraw(a, ops[prev * OP_STRIDE + 3])) {
                ops[prev * OP_STRIDE + 3] += c;
                drawStamp++;
                return;
            }
            drawStamp++;
        }
        if (opCount * OP_STRIDE == ops.length) {
            growOps();
        }
        final int base = opCount * OP_STRIDE;
        ops[base] = kind;
        ops[base + 1] = a;
        ops[base + 2] = b;
        ops[base + 3] = c;
        ops[base + 4] = d;
        ops[base + 5] = e;
        opFlags[opCount] = flags;
        opCount++;
    }

    private void growOps() {
        final int[] grownOps = new int[ops.length * 2];
        System.arraycopy(ops, 0, grownOps, 0, ops.length);
        ops = grownOps;
        final int[] grownFlags = new int[opFlags.length * 2];
        System.arraycopy(opFlags, 0, grownFlags, 0, opFlags.length);
        opFlags = grownFlags;
    }

    private void ensureVertexCapacity(final int required) {
        if (required > vertexCapacity) {
            growVertexCapacity(required);
        }
    }

    private void growVertexCapacity(final int required) {
        int newCapacity = vertexCapacity > 0 ? vertexCapacity : INITIAL_VERTEX_CAPACITY;
        while (newCapacity < required) {
            final int doubled = newCapacity << 1;
            newCapacity = doubled > newCapacity ? doubled : required;
        }
        final int posLen = Math.multiplyExact(newCapacity, 12);
        final int texLen = Math.multiplyExact(newCapacity, 8);
        final int colorLen = Math.multiplyExact(newCapacity, 4);

        posBytes = posOwner.ensureCapacity(posLen, Math.multiplyExact(vertexCount, 12));
        posBytes.clear();
        posBuf = posBytes.asFloatBuffer();

        final int texPreserve = (definedFlags & FLAG_TEX) != 0 ? Math.multiplyExact(vertexCount, 8) : 0;
        texBytes = texOwner.ensureCapacity(texLen, texPreserve);
        texBytes.clear();
        texBuf = texBytes.asFloatBuffer();

        final int colorPreserve = (definedFlags & FLAG_COLOR) != 0 ? Math.multiplyExact(vertexCount, 4) : 0;
        colorBytes = colorOwner.ensureCapacity(colorLen, colorPreserve);
        colorBytes.clear();
        colorBytes.order(ByteOrder.nativeOrder());
        colorBuf = colorBytes;

        if (normBytes != null) {
            final int normLen = Math.multiplyExact(newCapacity, 12);
            final int normPreserve = (definedFlags & FLAG_NORM) != 0 ? Math.multiplyExact(vertexCount, 12) : 0;
            normBytes = normOwner.ensureCapacity(normLen, normPreserve);
            normBytes.clear();
            normBuf = normBytes.asFloatBuffer();
        }

        vertexCapacity = newCapacity;
    }

    int vertexCapacity() {
        return vertexCapacity;
    }

    boolean shouldFlushIntermediate() {
        return openMode == -1
                && (vertexCount >= INTERMEDIATE_FLUSH_VERTICES
                        || opCount >= INTERMEDIATE_FLUSH_OPS
                        || spriteCount >= INTERMEDIATE_FLUSH_SPRITES);
    }

    boolean canSkipSpriteRedundantStateOp(final int startIndex) {
        return canSkipSpriteRedundantStateOp(startIndex, true);
    }

    /**
     * 判断 ops[startIndex] 是否为可被后续 OP_SPRITE 完整覆盖的幂等状态指令。
     * 仅当从 startIndex 起连续仅由可覆盖状态与 OP_NOOP 组成并直达 OP_SPRITE 时返回 true；
     * 若区间内含 OP_BIND_TEXTURE，目标 OP_SPRITE 必须带 SPRITE_FLAG_BIND_TEXTURE。
     * 当活跃纹理单元不是 GL_TEXTURE0 时，不得跳过纹理单元相关操作（OP_BIND_TEXTURE 与 OP_ENABLE(GL_TEXTURE_2D)）。
     */
    boolean canSkipSpriteRedundantStateOp(final int startIndex, final boolean activeTextureUnitZero) {
        boolean sawBindTexture = false;
        for (int j = startIndex; j < opCount; j++) {
            final int base = j * OP_STRIDE;
            switch (ops[base]) {
                case OP_NOOP -> {
                }
                case OP_ENABLE -> {
                    final int cap = ops[base + 1];
                    if (cap == GL11.GL_TEXTURE_2D) {
                        if (!activeTextureUnitZero) {
                            return false;
                        }
                    } else if (cap != GL11.GL_BLEND) {
                        return false;
                    }
                }
                case OP_DISABLE -> {
                    if (ops[base + 1] != GL11.GL_BLEND) {
                        return false;
                    }
                }
                case OP_BLEND_FUNC -> {
                }
                case OP_BIND_TEXTURE -> {
                    if (!activeTextureUnitZero) {
                        return false;
                    }
                    sawBindTexture = true;
                }
                case OP_SPRITE -> {
                    if (!sawBindTexture) {
                        return true;
                    }
                    final int spriteIdx = ops[base + 1];
                    final int flags = spriteInts[spriteIdx * SPRITE_INT_STRIDE];
                    return (flags & VertexStream.SPRITE_FLAG_BIND_TEXTURE) != 0;
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }

    /**
     * 在批内检测所有闭合且纯净的 2D {@code PUSH..POP} 矩阵块，原地变换顶点 xy 坐标并将块内矩阵指令消除，
     * 再合并因此变为相邻的同态离散 {@code OP_DRAW}，减少逐物体矩阵切换与碎批提交。
     */
    void foldPure2dPushPopDrawsAndMerge(final boolean initialCanFold, final boolean programFixed) {
        if (vertexCount <= 0 || opCount < 3) {
            return;
        }
        boolean canFold = initialCanFold;
        boolean stateBlocked = false;
        boolean foldedAny = false;
        for (int i = 0; i < opCount; i++) {
            final int kind = ops[i * OP_STRIDE];
            if (kind == OP_MATRIX_MODE) {
                canFold = programFixed && !stateBlocked && ops[i * OP_STRIDE + 1] == GL11.GL_MODELVIEW;
                continue;
            }
            if (kind == OP_ENABLE) {
                final int cap = ops[i * OP_STRIDE + 1];
                if (isDrawMatrixFoldBlockingCap(cap)) {
                    stateBlocked = true;
                    canFold = false;
                }
                continue;
            }
            if (!canFold || kind != OP_PUSH_MATRIX) {
                continue;
            }
            final int blockEnd = findFoldablePushPopBlockEnd(i);
            if (blockEnd < 0) {
                continue;
            }
            drawFoldStack.reset();
            for (int k = i; k <= blockEnd; k++) {
                final int kb = k * OP_STRIDE;
                switch (ops[kb]) {
                    case OP_PUSH_MATRIX -> {
                        drawFoldStack.tryPush();
                        ops[kb] = OP_NOOP;
                    }
                    case OP_POP_MATRIX -> {
                        drawFoldStack.tryPop();
                        ops[kb] = OP_NOOP;
                    }
                    case OP_TRANSLATE_F -> {
                        drawFoldStack.tryTranslate2d(
                                Float.intBitsToFloat(ops[kb + 1]),
                                Float.intBitsToFloat(ops[kb + 2]),
                                Float.intBitsToFloat(ops[kb + 3]));
                        ops[kb] = OP_NOOP;
                    }
                    case OP_ROTATE_F -> {
                        drawFoldStack.tryRotateZ(
                                Float.intBitsToFloat(ops[kb + 1]),
                                Float.intBitsToFloat(ops[kb + 2]),
                                Float.intBitsToFloat(ops[kb + 3]),
                                Float.intBitsToFloat(ops[kb + 4]));
                        ops[kb] = OP_NOOP;
                    }
                    case OP_SCALE_F -> {
                        drawFoldStack.tryScale2d(
                                Float.intBitsToFloat(ops[kb + 1]),
                                Float.intBitsToFloat(ops[kb + 2]),
                                Float.intBitsToFloat(ops[kb + 3]));
                        ops[kb] = OP_NOOP;
                    }
                    case OP_DRAW -> {
                        if (drawFoldStack.isTotalDirty()) {
                            drawFoldStack.transformXyInPlace(Objects.requireNonNull(posBuf), ops[kb + 2], ops[kb + 3]);
                        }
                    }
                    default -> {
                    }
                }
            }
            foldedAny = true;
            i = blockEnd;
        }
        if (foldedAny) {
            mergeAdjacentDrawsAcrossNoops();
        }
    }

    private int findFoldablePushPopBlockEnd(final int startIdx) {
        int depth = 0;
        boolean hasDraw = false;
        for (int j = startIdx; j < opCount; j++) {
            final int jb = j * OP_STRIDE;
            switch (ops[jb]) {
                case OP_PUSH_MATRIX -> {
                    depth++;
                    if (depth >= SpriteMatrixStack.MAX_DEPTH) {
                        return -1;
                    }
                }
                case OP_POP_MATRIX -> {
                    depth--;
                    if (depth == 0) {
                        return hasDraw ? j : -1;
                    }
                }
                case OP_TRANSLATE_F -> {
                    if (Float.intBitsToFloat(ops[jb + 3]) != 0.0f) {
                        return -1;
                    }
                }
                case OP_ROTATE_F -> {
                    if (Float.intBitsToFloat(ops[jb + 2]) != 0.0f
                            || Float.intBitsToFloat(ops[jb + 3]) != 0.0f
                            || Float.intBitsToFloat(ops[jb + 4]) == 0.0f) {
                        return -1;
                    }
                }
                case OP_SCALE_F -> {
                    if (Float.intBitsToFloat(ops[jb + 3]) != 1.0f) {
                        return -1;
                    }
                }
                case OP_DRAW -> {
                    if ((opFlags[j] & (FLAG_NORM | FLAG_MULTI_TEX)) != 0) {
                        return -1;
                    }
                    hasDraw = true;
                }
                case OP_ENABLE, OP_DISABLE -> {
                    if (isDrawMatrixFoldBlockingCap(ops[jb + 1])) {
                        return -1;
                    }
                }
                case OP_LOAD_IDENTITY, OP_MATRIX_MODE, OP_SPRITE,
                     OP_UNIFORM_1I, OP_UNIFORM_1F, OP_UNIFORM_2F, OP_UNIFORM_3F, OP_UNIFORM_4F -> {
                    return -1;
                }
                default -> {
                }
            }
        }
        return -1;
    }

    private static boolean isDrawMatrixFoldBlockingCap(final int cap) {
        return cap == GL11.GL_LIGHTING
                || (cap >= GL11.GL_CLIP_PLANE0 && cap <= GL11.GL_CLIP_PLANE5)
                || cap == GL11.GL_TEXTURE_GEN_S
                || cap == GL11.GL_TEXTURE_GEN_T
                || cap == GL11.GL_TEXTURE_GEN_R
                || cap == GL11.GL_TEXTURE_GEN_Q;
    }

    private void mergeAdjacentDrawsAcrossNoops() {
        int lastDrawIdx = -1;
        for (int k = 0; k < opCount; k++) {
            final int kb = k * OP_STRIDE;
            final int kind = ops[kb];
            if (kind == OP_NOOP) {
                continue;
            }
            if (kind == OP_DRAW) {
                final int flags = opFlags[k];
                if ((flags & FLAG_MULTI_TEX) == 0 && lastDrawIdx >= 0) {
                    final int lb = lastDrawIdx * OP_STRIDE;
                    final int mode = ops[kb + 1];
                    if (ops[lb + 1] == mode
                            && opFlags[lastDrawIdx] == flags
                            && ops[lb + 2] + ops[lb + 3] == ops[kb + 2]
                            && canMergeDraw(mode, ops[lb + 3])) {
                        ops[lb + 3] += ops[kb + 3];
                        ops[kb] = OP_NOOP;
                        continue;
                    }
                }
                lastDrawIdx = (flags & FLAG_MULTI_TEX) == 0 ? k : -1;
            } else {
                lastDrawIdx = -1;
            }
        }
    }

    /**
     * 执行后恢复客户端数组状态，并同步流内最终 current 值。
     */
    void executeGl() {
        if (opCount == 0) {
            syncCurrentValues();
            lastBatchVertices = vertexCount;
            vertexCount = 0;
            return;
        }
        final RenderExecutionState execState = BridgeSupport.executionState();
        if (vertexCount > 0) {
            foldPure2dPushPopDrawsAndMerge(
                    execState.canFold2dDrawMatrix(),
                    execState.isFixedFunctionProgramForMatrixFold()
                            && execState.isLightingDisabled()
                            && execState.areTexGenDisabled());
            sealBuffers();
        }

        final FlareGlHost host = BridgeSupport.flareHost();
        final GlBackend backend = host.backend();
        final boolean avoidClientArrays = BridgeSupport.driverProfile().avoidClientVertexArrays();
        final boolean usePrivateVao = avoidClientArrays && host.capabilities().vertexArrayObject();
        final boolean supportsBaseVertex = host.capabilities().drawElementsBaseVertex();
        final int streamBinding = BridgeSupport.executedArrayBufferBinding();
        int currentArrayBuffer = streamBinding;
        int savedVaoForClient = 0;
        int savedVaoForPrivate = 0;
        int savedClientActiveTex = 0;
        boolean clientTexUnitPrepared = false;
        boolean privateVaoBound = false;
        boolean privateVaoPointersSet = false;
        int preparedSharedQuadEboId = 0;
        boolean pointersSet = false;
        boolean vertexArrayOn = false;
        boolean texOn = false;
        boolean colorOn = false;
        boolean normOn = false;
        boolean vboPrepared = false;
        final RingSliceCursor uploadedSlice = uploadedSliceCursor;
        uploadedSlice.reset();
        boolean uploaded = false;
        boolean uploadedHasTex = false;
        boolean uploadedHasColor = false;
        boolean uploadedHasNorm = false;
        long uploadedPosOff = 0L;
        long uploadedTexOff = 0L;
        long uploadedColorOff = 0L;
        long uploadedNormOff = 0L;
        boolean completed = false;

        try {
            if (spriteCount >= 2 && spriteBackend.beginPreUploadStaging(spriteCount)) {
                final boolean simProgramFixed = execState.isFixedFunctionProgramForMatrixFold();
                boolean simCanFold = execState.canFold2dMatrix();
                for (int i = 0; i < opCount; i++) {
                    final int base = i * OP_STRIDE;
                    switch (ops[base]) {
                        case OP_SPRITE -> {
                            final int idx = ops[base + 1];
                            final int iBase = idx * SPRITE_INT_STRIDE;
                            final int fBase = idx * SPRITE_FLOAT_STRIDE;
                            spriteBackend.stagePreUploadSprite(
                                    spriteInts[iBase + 2],
                                    spriteFloats[fBase],
                                    spriteFloats[fBase + 1],
                                    spriteFloats[fBase + 2],
                                    spriteFloats[fBase + 3],
                                    spriteFloats[fBase + 4],
                                    spriteFloats[fBase + 5],
                                    spriteFloats[fBase + 6],
                                    spriteFloats[fBase + 7],
                                    spriteFloats[fBase + 8],
                                    spriteFloats[fBase + 9],
                                    spriteFloats[fBase + 10]);
                        }
                        case OP_DRAW, OP_LOAD_IDENTITY -> spriteBackend.simResetMatrix();
                        case OP_PUSH_MATRIX -> {
                            if (!spriteBackend.simTryFoldPushMatrix(simCanFold)) {
                                spriteBackend.simResetMatrix();
                            }
                        }
                        case OP_POP_MATRIX -> {
                            if (!spriteBackend.simTryFoldPopMatrix(simCanFold)) {
                                spriteBackend.simResetMatrix();
                            }
                        }
                        case OP_TRANSLATE_F -> {
                            if (!spriteBackend.simTryFoldTranslate(simCanFold,
                                    Float.intBitsToFloat(ops[base + 1]),
                                    Float.intBitsToFloat(ops[base + 2]),
                                    Float.intBitsToFloat(ops[base + 3]))) {
                                spriteBackend.simResetMatrix();
                            }
                        }
                        case OP_ROTATE_F -> {
                            if (!spriteBackend.simTryFoldRotate(simCanFold,
                                    Float.intBitsToFloat(ops[base + 1]),
                                    Float.intBitsToFloat(ops[base + 2]),
                                    Float.intBitsToFloat(ops[base + 3]),
                                    Float.intBitsToFloat(ops[base + 4]))) {
                                spriteBackend.simResetMatrix();
                            }
                        }
                        case OP_SCALE_F -> {
                            if (!spriteBackend.simTryFoldScale(simCanFold,
                                    Float.intBitsToFloat(ops[base + 1]),
                                    Float.intBitsToFloat(ops[base + 2]),
                                    Float.intBitsToFloat(ops[base + 3]))) {
                                spriteBackend.simResetMatrix();
                            }
                        }
                        case OP_MATRIX_MODE -> {
                            spriteBackend.simResetMatrix();
                            simCanFold = simProgramFixed && ops[base + 1] == GL11.GL_MODELVIEW;
                        }
                        default -> {
                        }
                    }
                }
                spriteBackend.commitPreUploadToGpu();
            }

            for (int i = 0; i < opCount; i++) {
                final int base = i * OP_STRIDE;
                switch (ops[base]) {
                    case OP_SPRITE -> {
                        if (privateVaoBound) {
                            backend.bindVertexArray(savedVaoForPrivate);
                            privateVaoBound = false;
                            savedVaoForPrivate = 0;
                        }
                        if (pointersSet) {
                            disableClientArrays(texOn, colorOn, normOn, vertexArrayOn);
                            pointersSet = false;
                            vertexArrayOn = false;
                            texOn = false;
                            colorOn = false;
                            normOn = false;
                            if (savedVaoForClient != 0) {
                                backend.bindVertexArray(savedVaoForClient);
                                savedVaoForClient = 0;
                            }
                        }
                        if (savedClientActiveTex != 0) {
                            LegacyFixedFunctionDraw.clientActiveTexture(savedClientActiveTex);
                            savedClientActiveTex = 0;
                        }
                        clientTexUnitPrepared = false;
                        if (currentArrayBuffer != streamBinding) {
                            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, streamBinding);
                            currentArrayBuffer = streamBinding;
                        }
                        final int idx = ops[base + 1];
                        final int iBase = idx * SPRITE_INT_STRIDE;
                        final int fBase = idx * SPRITE_FLOAT_STRIDE;
                        final int flags = spriteInts[iBase];
                        spriteBackend.submitSprite(
                                execState,
                                (flags & VertexStream.SPRITE_FLAG_BIND_TEXTURE) != 0,
                                (flags & VertexStream.SPRITE_FLAG_CLAMP) != 0,
                                spriteInts[iBase + 1],
                                spriteInts[iBase + 2],
                                spriteInts[iBase + 3],
                                spriteInts[iBase + 4],
                                spriteFloats[fBase],
                                spriteFloats[fBase + 1],
                                spriteFloats[fBase + 2],
                                spriteFloats[fBase + 3],
                                spriteFloats[fBase + 4],
                                spriteFloats[fBase + 5],
                                spriteFloats[fBase + 6],
                                spriteFloats[fBase + 7],
                                spriteFloats[fBase + 8],
                                spriteFloats[fBase + 9],
                                spriteFloats[fBase + 10]);
                    }
                    case OP_DRAW -> {
                        if (spriteBackend.hasPendingSprites() || spriteBackend.isInSpriteSession()
                                || spriteBackend.hasPendingMatrixState()) {
                            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.OP_DRAW);
                            currentArrayBuffer = -1;
                        }
                        final int mode = ops[base + 1];
                        final int first = ops[base + 2];
                        final int count = ops[base + 3];
                        final int flags = opFlags[i];
                        if ((flags & FLAG_MULTI_TEX) != 0) {
                            if (privateVaoBound) {
                                backend.bindVertexArray(savedVaoForPrivate);
                                privateVaoBound = false;
                                savedVaoForPrivate = 0;
                            }
                            host.replaySession().ensureLegacy();
                            emitImmediateDrawWithMultiTex(
                                    mode, first, count, flags,
                                    ops[base + 4], ops[base + 5]);
                            break;
                        }
                        if (avoidClientArrays && (!usePrivateVao || !canUsePrivateVaoDraw(mode, count, supportsBaseVertex))) {
                            if (privateVaoBound) {
                                backend.bindVertexArray(savedVaoForPrivate);
                                privateVaoBound = false;
                                savedVaoForPrivate = 0;
                            }
                            host.replaySession().ensureLegacy();
                            emitImmediateDraw(mode, first, count, flags);
                            break;
                        }
                        if (!vboPrepared) {
                            host.replaySession().ensureLegacy();
                            vboPrepared = true;
                            int drawFlagsMask = 0;
                            int drawVertexEnd = 0;
                            int maxSharedQuads = 0;
                            for (int j = i; j < opCount; j++) {
                                final int opBase = j * OP_STRIDE;
                                if (ops[opBase] == OP_DRAW && (opFlags[j] & FLAG_MULTI_TEX) == 0) {
                                    final int opMode = ops[opBase + 1];
                                    final int opCountVerts = ops[opBase + 3];
                                    if (avoidClientArrays
                                            && !canUsePrivateVaoDraw(opMode, opCountVerts, supportsBaseVertex)) {
                                        continue;
                                    }
                                    drawFlagsMask |= opFlags[j];
                                    final int end = ops[opBase + 2] + opCountVerts;
                                    if (end > drawVertexEnd) {
                                        drawVertexEnd = end;
                                    }
                                    if (avoidClientArrays && shouldUseSharedQuadEbo(opMode, opCountVerts, supportsBaseVertex)) {
                                        final int quads = Math.min(opCountVerts >>> 2, MAX_SHARED_QUAD_EBO_QUADS);
                                        if (quads > maxSharedQuads) {
                                            maxSharedQuads = quads;
                                        }
                                    }
                                }
                            }
                            if (avoidClientArrays && maxSharedQuads > 0) {
                                // 提前完成共享 Quad EBO 创建/扩容并还原兼容域，避免绑定私有 VAO 后触发 setModernVao(0) 失同步。
                                preparedSharedQuadEboId = host.sharedQuadEbo(maxSharedQuads);
                                host.replaySession().ensureLegacy();
                            }
                            uploadedHasTex = (drawFlagsMask & FLAG_TEX) != 0;
                            uploadedHasColor = (drawFlagsMask & FLAG_COLOR) != 0;
                            uploadedHasNorm = (drawFlagsMask & FLAG_NORM) != 0;
                            final long posLenL = (long) drawVertexEnd * 12L;
                            final long texLenL = uploadedHasTex ? (long) drawVertexEnd * 8L : 0L;
                            final long colorLenL = uploadedHasColor ? (long) drawVertexEnd * 4L : 0L;
                            final long normLenL = uploadedHasNorm ? (long) drawVertexEnd * 12L : 0L;
                            final long totalBytesL = posLenL + texLenL + colorLenL + normLenL;
                            if (totalBytesL > 0L && totalBytesL <= drawRingBuffer.segmentSizeBytes()) {
                                pendingUploadPosBytes = (int) posLenL;
                                pendingUploadTexBytes = (int) texLenL;
                                pendingUploadColorBytes = (int) colorLenL;
                                pendingUploadNormBytes = (int) normLenL;
                                final int bindingBeforeUpload = currentArrayBuffer;
                                currentArrayBuffer = -1;
                                drawRingBuffer.write((int) totalBytesL, 4, drawVboWriter, uploadedSlice);
                                uploaded = true;
                                currentArrayBuffer = drawRingBuffer.lastUploadBoundArrayBuffer()
                                        ? uploadedSlice.bufferId()
                                        : bindingBeforeUpload;
                                uploadedPosOff = uploadedSlice.byteOffset();
                                uploadedTexOff = uploadedPosOff + pendingUploadPosBytes;
                                uploadedColorOff = uploadedTexOff + pendingUploadTexBytes;
                                uploadedNormOff = uploadedColorOff + pendingUploadColorBytes;
                            } else if (totalBytesL > drawRingBuffer.segmentSizeBytes()
                                    && !oversizedDrawBatchLogged) {
                                oversizedDrawBatchLogged = true;
                                LOGGER.warn("[SSOptimizer] VertexArrayBatch 单批字节数 (" + totalBytesL
                                        + ") 超过流式 VBO 单段容量 (" + drawRingBuffer.segmentSizeBytes()
                                        + ")，回退兼容绘制路径");
                            }
                        }
                        if (avoidClientArrays) {
                            if (!uploaded) {
                                if (privateVaoBound) {
                                    backend.bindVertexArray(savedVaoForPrivate);
                                    privateVaoBound = false;
                                    savedVaoForPrivate = 0;
                                }
                                host.replaySession().ensureLegacy();
                                emitImmediateDraw(mode, first, count, flags);
                                break;
                            }
                            if (!privateVaoBound) {
                                host.replaySession().ensureLegacy();
                                execState.stateTracker().captureLegacyVaoIfUnknown();
                                savedVaoForPrivate = execState.boundVao();
                                final int epoch = host.contextEpoch();
                                if (privateDrawVaoId == 0 || privateDrawVaoContextEpoch != epoch) {
                                    resetPrivateDrawVaoState();
                                    privateDrawVaoId = backend.createVertexArray();
                                    privateDrawVaoContextEpoch = epoch;
                                    backend.bindVertexArray(privateDrawVaoId);
                                    LegacyFixedFunctionDraw.enableClientState(GL11.GL_VERTEX_ARRAY);
                                } else {
                                    backend.bindVertexArray(privateDrawVaoId);
                                }
                                privateVaoBound = true;
                            }
                            if (!privateVaoPointersSet) {
                                if (uploadedHasTex && !clientTexUnitPrepared) {
                                    savedClientActiveTex = ensureClientActiveTextureUnitZero(execState, savedClientActiveTex);
                                    clientTexUnitPrepared = true;
                                }
                                final int vboId = uploadedSlice.bufferId();
                                if (currentArrayBuffer != vboId) {
                                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
                                    currentArrayBuffer = vboId;
                                }
                                LegacyFixedFunctionDraw.setSeparateVboClientPointers(
                                        uploadedPosOff,
                                        uploadedHasTex, uploadedTexOff,
                                        uploadedHasColor, uploadedColorOff,
                                        uploadedHasNorm, uploadedNormOff);
                                privateVaoPointersSet = true;
                            }
                            final boolean wantTex = (flags & FLAG_TEX) != 0;
                            if (wantTex != privateDrawVaoTexOn && !clientTexUnitPrepared) {
                                savedClientActiveTex = ensureClientActiveTextureUnitZero(execState, savedClientActiveTex);
                                clientTexUnitPrepared = true;
                            }
                            privateDrawVaoTexOn = switchClientState(
                                    GL11.GL_TEXTURE_COORD_ARRAY, wantTex, privateDrawVaoTexOn);
                            privateDrawVaoColorOn = switchClientState(
                                    GL11.GL_COLOR_ARRAY, (flags & FLAG_COLOR) != 0, privateDrawVaoColorOn);
                            privateDrawVaoNormOn = switchClientState(
                                    GL11.GL_NORMAL_ARRAY, (flags & FLAG_NORM) != 0, privateDrawVaoNormOn);
                            if (shouldUseSharedQuadEbo(mode, count, supportsBaseVertex)) {
                                final int totalQuads = count >>> 2;
                                final int eboId = preparedSharedQuadEboId;
                                if (privateDrawVaoEboId != eboId) {
                                    backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboId);
                                    privateDrawVaoEboId = eboId;
                                }
                                int remaining = totalQuads;
                                int baseVert = first;
                                while (remaining > 0) {
                                    final int chunk = Math.min(remaining, MAX_SHARED_QUAD_EBO_QUADS);
                                    backend.drawElementsBaseVertex(
                                            GL11.GL_TRIANGLES, chunk * 6, GL11.GL_UNSIGNED_SHORT, 0L, baseVert);
                                    remaining -= chunk;
                                    baseVert += chunk << 2;
                                }
                            } else {
                                backend.drawArrays(mode, first, count);
                            }
                            break;
                        }
                        if (!pointersSet) {
                            host.replaySession().ensureLegacy();
                            if (uploadedHasTex && !clientTexUnitPrepared) {
                                savedClientActiveTex = ensureClientActiveTextureUnitZero(execState, savedClientActiveTex);
                                clientTexUnitPrepared = true;
                            }
                            execState.stateTracker().captureLegacyVaoIfUnknown();
                            final int boundVao = execState.boundVao();
                            if (boundVao != 0) {
                                backend.bindVertexArray(0);
                                savedVaoForClient = boundVao;
                            }
                            LegacyFixedFunctionDraw.enableClientState(GL11.GL_VERTEX_ARRAY);
                            vertexArrayOn = true;
                            if (uploaded) {
                                final int vboId = uploadedSlice.bufferId();
                                if (currentArrayBuffer != vboId) {
                                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
                                    currentArrayBuffer = vboId;
                                }
                                LegacyFixedFunctionDraw.setSeparateVboClientPointers(
                                        uploadedPosOff,
                                        uploadedHasTex, uploadedTexOff,
                                        uploadedHasColor, uploadedColorOff,
                                        uploadedHasNorm, uploadedNormOff);
                            } else {
                                if (currentArrayBuffer != 0) {
                                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                                    currentArrayBuffer = 0;
                                }
                                LegacyFixedFunctionDraw.setSeparateMemoryClientPointers(
                                        Objects.requireNonNull(posBuf),
                                        Objects.requireNonNull(texBuf),
                                        Objects.requireNonNull(colorBuf),
                                        normBuf);
                            }
                            pointersSet = true;
                        }
                        final boolean wantClientTex = (flags & FLAG_TEX) != 0;
                        if (wantClientTex != texOn && !clientTexUnitPrepared) {
                            savedClientActiveTex = ensureClientActiveTextureUnitZero(execState, savedClientActiveTex);
                            clientTexUnitPrepared = true;
                        }
                        texOn = switchClientState(GL11.GL_TEXTURE_COORD_ARRAY, wantClientTex, texOn);
                        colorOn = switchClientState(GL11.GL_COLOR_ARRAY, (flags & FLAG_COLOR) != 0, colorOn);
                        normOn = switchClientState(GL11.GL_NORMAL_ARRAY, (flags & FLAG_NORM) != 0, normOn);
                        backend.drawArrays(mode, first, count);
                    }
                    case OP_ENABLE -> {
                        if (canSkipSpriteRedundantStateOp(i, !execState.isActiveTextureUnitBlocking())) {
                            break;
                        }
                        spriteBackend.flushAndEndSession(execState, SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE);
                        final int cap = ops[base + 1];
                        backend.enable(cap);
                        execState.onEnable(cap);
                    }
                    case OP_DISABLE -> {
                        if (canSkipSpriteRedundantStateOp(i, !execState.isActiveTextureUnitBlocking())) {
                            break;
                        }
                        spriteBackend.flushAndEndSession(execState, SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE);
                        final int cap = ops[base + 1];
                        backend.disable(cap);
                        execState.onDisable(cap);
                    }
                    case OP_BLEND_FUNC -> {
                        if (canSkipSpriteRedundantStateOp(i, !execState.isActiveTextureUnitBlocking())) {
                            break;
                        }
                        spriteBackend.flushAndEndSession(execState, SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE);
                        final int src = ops[base + 1];
                        final int dst = ops[base + 2];
                        LegacyFixedFunctionDraw.blendFunc(src, dst);
                        execState.onBlendFunc(src, dst);
                    }
                    case OP_BIND_TEXTURE -> {
                        if (canSkipSpriteRedundantStateOp(i, !execState.isActiveTextureUnitBlocking())) {
                            break;
                        }
                        spriteBackend.flushAndEndSession(execState, SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE);
                        final int tex = ops[base + 1];
                        backend.bindTexture2d(tex);
                        execState.onBindTexture(GL11.GL_TEXTURE_2D, tex);
                    }
                    case OP_PUSH_MATRIX -> {
                        if (!spriteBackend.tryFoldPushMatrix(execState)) {
                            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                            LegacyFixedFunctionDraw.pushMatrix();
                            execState.onPushMatrix();
                        }
                    }
                    case OP_POP_MATRIX -> {
                        if (!spriteBackend.tryFoldPopMatrix(execState)) {
                            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                            LegacyFixedFunctionDraw.popMatrix();
                            execState.onPopMatrix();
                        }
                    }
                    case OP_LOAD_IDENTITY -> {
                        spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                        LegacyFixedFunctionDraw.loadIdentity();
                        execState.onMatrixLoadIdentity();
                    }
                    case OP_TRANSLATE_F -> {
                        final float tx = Float.intBitsToFloat(ops[base + 1]);
                        final float ty = Float.intBitsToFloat(ops[base + 2]);
                        final float tz = Float.intBitsToFloat(ops[base + 3]);
                        if (!spriteBackend.tryFoldTranslate(execState, tx, ty, tz)) {
                            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                            LegacyFixedFunctionDraw.translatef(tx, ty, tz);
                            execState.onMatrixModified();
                        }
                    }
                    case OP_ROTATE_F -> {
                        final float angle = Float.intBitsToFloat(ops[base + 1]);
                        final float rx = Float.intBitsToFloat(ops[base + 2]);
                        final float ry = Float.intBitsToFloat(ops[base + 3]);
                        final float rz = Float.intBitsToFloat(ops[base + 4]);
                        if (!spriteBackend.tryFoldRotate(execState, angle, rx, ry, rz)) {
                            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                            LegacyFixedFunctionDraw.rotatef(angle, rx, ry, rz);
                            execState.onMatrixModified();
                        }
                    }
                    case OP_SCALE_F -> {
                        final float sx = Float.intBitsToFloat(ops[base + 1]);
                        final float sy = Float.intBitsToFloat(ops[base + 2]);
                        final float sz = Float.intBitsToFloat(ops[base + 3]);
                        if (!spriteBackend.tryFoldScale(execState, sx, sy, sz)) {
                            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                            LegacyFixedFunctionDraw.scalef(sx, sy, sz);
                            execState.onMatrixModified();
                        }
                    }
                    case OP_MATRIX_MODE -> {
                        spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.MATRIX_SYNC);
                        final int mode = ops[base + 1];
                        LegacyFixedFunctionDraw.matrixMode(mode);
                        execState.onMatrixMode(mode);
                    }
                    case OP_UNIFORM_1I -> {
                        spriteBackend.flushBeforeUniform(execState);
                        backend.uniform1i(ops[base + 1], ops[base + 2]);
                    }
                    case OP_UNIFORM_1F -> {
                        spriteBackend.flushBeforeUniform(execState);
                        backend.uniform1f(ops[base + 1], Float.intBitsToFloat(ops[base + 2]));
                    }
                    case OP_UNIFORM_2F -> {
                        spriteBackend.flushBeforeUniform(execState);
                        backend.uniform2f(
                                ops[base + 1],
                                Float.intBitsToFloat(ops[base + 2]),
                                Float.intBitsToFloat(ops[base + 3]));
                    }
                    case OP_UNIFORM_3F -> {
                        spriteBackend.flushBeforeUniform(execState);
                        backend.uniform3f(
                                ops[base + 1],
                                Float.intBitsToFloat(ops[base + 2]),
                                Float.intBitsToFloat(ops[base + 3]),
                                Float.intBitsToFloat(ops[base + 4]));
                    }
                    case OP_UNIFORM_4F -> {
                        spriteBackend.flushBeforeUniform(execState);
                        backend.uniform4f(
                                ops[base + 1],
                                Float.intBitsToFloat(ops[base + 2]),
                                Float.intBitsToFloat(ops[base + 3]),
                                Float.intBitsToFloat(ops[base + 4]),
                                Float.intBitsToFloat(ops[base + 5]));
                    }
                    case OP_STENCIL_FUNC -> {
                        flushBeforeNonSpriteStateOp(OP_STENCIL_FUNC, execState);
                        backend.stencilFunc(ops[base + 1], ops[base + 2], ops[base + 3]);
                        execState.onStencilFunc(ops[base + 1], ops[base + 2], ops[base + 3]);
                    }
                    case OP_STENCIL_OP -> {
                        flushBeforeNonSpriteStateOp(OP_STENCIL_OP, execState);
                        backend.stencilOp(ops[base + 1], ops[base + 2], ops[base + 3]);
                        execState.onStencilOp(ops[base + 1], ops[base + 2], ops[base + 3]);
                    }
                    case OP_COLOR_MASK -> {
                        flushBeforeNonSpriteStateOp(OP_COLOR_MASK, execState);
                        final int bits = ops[base + 1];
                        final boolean red = (bits & 1) != 0;
                        final boolean green = (bits & 2) != 0;
                        final boolean blue = (bits & 4) != 0;
                        final boolean alpha = (bits & 8) != 0;
                        backend.colorMask(red, green, blue, alpha);
                        execState.onColorMask(red, green, blue, alpha);
                    }
                    case OP_ALPHA_FUNC -> {
                        flushBeforeNonSpriteStateOp(OP_ALPHA_FUNC, execState);
                        final int func = ops[base + 1];
                        final float ref = Float.intBitsToFloat(ops[base + 2]);
                        backend.alphaFunc(func, ref);
                        execState.onAlphaFunc(func, ref);
                    }
                    case OP_LINE_WIDTH -> {
                        flushBeforeNonSpriteStateOp(OP_LINE_WIDTH, execState);
                        LegacyFixedFunctionDraw.lineWidth(Float.intBitsToFloat(ops[base + 1]));
                    }
                    case OP_HINT -> {
                        flushBeforeNonSpriteStateOp(OP_HINT, execState);
                        LegacyFixedFunctionDraw.hint(ops[base + 1], ops[base + 2]);
                    }
                    case OP_MULTI_TEXCOORD1F -> {
                        flushBeforeNonSpriteStateOp(OP_MULTI_TEXCOORD1F, execState);
                        LegacyFixedFunctionDraw.multiTexCoord1f(ops[base + 1], Float.intBitsToFloat(ops[base + 2]));
                    }
                    case OP_MULTI_TEXCOORD2F -> {
                        flushBeforeNonSpriteStateOp(OP_MULTI_TEXCOORD2F, execState);
                        LegacyFixedFunctionDraw.multiTexCoord2f(
                                ops[base + 1],
                                Float.intBitsToFloat(ops[base + 2]),
                                Float.intBitsToFloat(ops[base + 3]));
                    }
                    case OP_NOOP -> {
                    }
                    default -> throw new IllegalStateException("[SSOptimizer] 顶点数组批次损坏：未知操作种类 " + ops[base]);
                }
            }
            spriteBackend.flushAndSyncMatrix(execState, SpriteBatchPlanner.FlushReason.END_OF_BATCH);
            completed = true;
        } finally {
            try {
                spriteBackend.endSpriteSession(execState);
                spriteBackend.endPreUploadBatch();
                if (privateVaoBound) {
                    backend.bindVertexArray(savedVaoForPrivate);
                    privateVaoBound = false;
                    savedVaoForPrivate = 0;
                }
                disableClientArrays(texOn, colorOn, normOn, vertexArrayOn);
                if (savedClientActiveTex != 0) {
                    LegacyFixedFunctionDraw.clientActiveTexture(savedClientActiveTex);
                    savedClientActiveTex = 0;
                }
                if (currentArrayBuffer != streamBinding) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, streamBinding);
                }
                if (savedVaoForClient != 0) {
                    backend.bindVertexArray(savedVaoForClient);
                    savedVaoForClient = 0;
                }
                if (spriteBackend.hasPendingMatrixState()) {
                    spriteBackend.syncMatrixStackToGl();
                }
                if (completed) {
                    syncCurrentValues();
                }
            } finally {
                lastBatchVertices = vertexCount;
                opCount = 0;
                spriteCount = 0;
                segmentCount = 0;
                vertexCount = 0;
                extraTexCount = 0;
                openExtraTexStart = 0;
            }
        }
    }

    private void flushBeforeNonSpriteStateOp(final int opKind, final RenderExecutionState execState) {
        if (shouldEndSpriteSessionForStateOp(opKind)) {
            spriteBackend.flushAndEndSession(execState, SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE);
        } else {
            spriteBackend.flushSprites(execState, SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE);
        }
    }

    private static boolean shouldEndSpriteSessionForStateOp(final int opKind) {
        return switch (opKind) {
            case OP_ENABLE, OP_DISABLE, OP_BLEND_FUNC, OP_BIND_TEXTURE,
                 OP_STENCIL_FUNC, OP_STENCIL_OP, OP_COLOR_MASK, OP_ALPHA_FUNC,
                 OP_MULTI_TEXCOORD1F, OP_MULTI_TEXCOORD2F ->
                true;
            default -> false;
        };
    }

    private void emitImmediateDrawWithMultiTex(final int mode, final int first, final int count, final int flags,
                                               final int extraStart, final int extraEnd) {
        LegacyFixedFunctionDraw.emitImmediateVerticesWithMultiTex(
                mode,
                first,
                count,
                (flags & FLAG_TEX) != 0,
                (flags & FLAG_COLOR) != 0,
                (flags & FLAG_NORM) != 0,
                Objects.requireNonNull(posBuf),
                Objects.requireNonNull(texBuf),
                Objects.requireNonNull(colorBuf),
                normBuf,
                extraStart,
                extraEnd,
                Objects.requireNonNull(extraTexVertexIdx),
                Objects.requireNonNull(extraTexTarget),
                Objects.requireNonNull(extraTexS),
                Objects.requireNonNull(extraTexT),
                Objects.requireNonNull(extraTexIs1f));
    }

    private void emitImmediateDraw(final int mode, final int first, final int count, final int flags) {
        LegacyFixedFunctionDraw.emitImmediateVertices(
                mode,
                first,
                count,
                (flags & FLAG_TEX) != 0,
                (flags & FLAG_COLOR) != 0,
                (flags & FLAG_NORM) != 0,
                Objects.requireNonNull(posBuf),
                Objects.requireNonNull(texBuf),
                Objects.requireNonNull(colorBuf),
                normBuf);
    }

    private static int ensureClientActiveTextureUnitZero(final RenderExecutionState execState,
                                                         final int currentSaved) {
        final github.kasuminova.flare2d.state.GlStateTracker tracker = execState.stateTracker();
        final int active;
        if (tracker.isLegacyClientActiveTextureUnitKnown()) {
            active = tracker.legacyClientActiveTextureUnit();
        } else {
            active = LegacyFixedFunctionDraw.getClientActiveTexture();
            tracker.onLegacyClientActiveTexture(active);
        }
        if (active != GL13.GL_TEXTURE0) {
            LegacyFixedFunctionDraw.clientActiveTexture(GL13.GL_TEXTURE0);
            return currentSaved == 0 ? active : currentSaved;
        }
        return currentSaved;
    }

    private static void disableClientArrays(final boolean texOn, final boolean colorOn,
                                            final boolean normOn, final boolean vertexArrayOn) {
        if (texOn) {
            LegacyFixedFunctionDraw.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        }
        if (colorOn) {
            LegacyFixedFunctionDraw.disableClientState(GL11.GL_COLOR_ARRAY);
        }
        if (normOn) {
            LegacyFixedFunctionDraw.disableClientState(GL11.GL_NORMAL_ARRAY);
        }
        if (vertexArrayOn) {
            LegacyFixedFunctionDraw.disableClientState(GL11.GL_VERTEX_ARRAY);
        }
    }

    private void writeDrawBatchToRing(final ByteBuffer dst, final int dstOffset) {
        int offset = dstOffset;
        dst.put(offset, Objects.requireNonNull(posBytes), 0, pendingUploadPosBytes);
        offset += pendingUploadPosBytes;
        if (pendingUploadTexBytes > 0) {
            dst.put(offset, Objects.requireNonNull(texBytes), 0, pendingUploadTexBytes);
            offset += pendingUploadTexBytes;
        }
        if (pendingUploadColorBytes > 0) {
            dst.put(offset, Objects.requireNonNull(colorBytes), 0, pendingUploadColorBytes);
            offset += pendingUploadColorBytes;
        }
        if (pendingUploadNormBytes > 0) {
            dst.put(offset, Objects.requireNonNull(normBytes), 0, pendingUploadNormBytes);
        }
    }

    void onContextRecreated() {
        spriteBackend.signalContextRecreated();
        drawRingBuffer.onContextRecreated();
        onExternalStateChange();
    }

    int spriteCount() {
        return spriteCount;
    }

    private void syncCurrentValues() {
        if ((definedFlags & FLAG_COLOR) != 0) {
            LegacyFixedFunctionDraw.color4ub(curR, curG, curB, curA);
        }
        if ((definedFlags & FLAG_TEX) != 0) {
            LegacyFixedFunctionDraw.texCoord2f(curS, curT);
        }
        if ((definedFlags & FLAG_NORM) != 0) {
            LegacyFixedFunctionDraw.normal3f(curNx, curNy, curNz);
        }
    }

    /**
     * 外部逐指令回放后必须作废去重缓存和属性快照。
     */
    void onExternalStateChange() {
        capEntryCount = 0;
        blendKnown = false;
        bindKnown = false;
        stencilFuncKnown = false;
        stencilOpKnown = false;
        colorMaskKnown = false;
        alphaFuncKnown = false;
        lineWidthKnown = false;
        hintEntryCount = 0;
        definedFlags = 0;
    }

    void sealBuffers() {
        Objects.requireNonNull(posBuf).limit(vertexCount * 3);
        Objects.requireNonNull(texBuf).limit(vertexCount * 2);
        Objects.requireNonNull(colorBuf).limit(vertexCount * 4);
        if (normBuf != null) {
            normBuf.limit(vertexCount * 3);
        }
    }

    private static boolean switchClientState(final int array, final boolean want, final boolean current) {
        if (want == current) {
            return current;
        }
        if (want) {
            LegacyFixedFunctionDraw.enableClientState(array);
        } else {
            LegacyFixedFunctionDraw.disableClientState(array);
        }
        return want;
    }

    public int opCount() {
        return opCount;
    }

    public int opKind(final int index) {
        return ops[index * OP_STRIDE];
    }

    public int opArg(final int index, final int slot) {
        return ops[index * OP_STRIDE + 1 + slot];
    }

    int opDrawFlags(final int index) {
        return opFlags[index];
    }

    int vertexCount() {
        return vertexCount;
    }

    float posAt(final int vi, final int component) {
        return Objects.requireNonNull(posBuf).get(vi * 3 + component);
    }

    float texAt(final int vi, final int component) {
        return Objects.requireNonNull(texBuf).get(vi * 2 + component);
    }

    int colorAt(final int vi, final int component) {
        return Objects.requireNonNull(colorBuf).get(vi * 4 + component) & 0xFF;
    }

    int extraTexCount() {
        return extraTexCount;
    }

    int extraTexVertexIndex(final int index) {
        return Objects.requireNonNull(extraTexVertexIdx)[index];
    }

    int extraTexTarget(final int index) {
        return Objects.requireNonNull(extraTexTarget)[index];
    }

    float extraTexS(final int index) {
        return Objects.requireNonNull(extraTexS)[index];
    }

    float extraTexT(final int index) {
        return Objects.requireNonNull(extraTexT)[index];
    }

    boolean extraTexIs1f(final int index) {
        return Objects.requireNonNull(extraTexIs1f)[index];
    }

    private static int packRgbaNative(final byte r, final byte g, final byte b, final byte a) {
        final int rb = r & 0xFF;
        final int gb = g & 0xFF;
        final int bb = b & 0xFF;
        final int ab = a & 0xFF;
        if (IS_LITTLE_ENDIAN) {
            return rb | (gb << 8) | (bb << 16) | (ab << 24);
        }
        return (rb << 24) | (gb << 16) | (bb << 8) | ab;
    }

    private static byte floatToUByte(final float value) {
        final float clamped = Math.max(0.0f, Math.min(1.0f, value));
        return (byte) Math.round(clamped * 255.0f);
    }

}
