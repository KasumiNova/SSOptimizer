package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.util.Arrays;

/**
 * 录制侧状态去重器；实例按生产者线程隔离。
 * 开启 shadow-state 模式时追踪核心 GL 状态并在无冲突/无外部插队时跨命令去重；
 * 关闭时回退为单槽相邻去重。
 */
public final class StateDedup {

    private static final int UNKNOWN = -1;

    private static final int MAX_TRACKED_TEX_UNITS = 8;
    private static final int UNIT_UNKNOWN_STABLE   = -1;
    private static final int UNIT_OUT_OF_RANGE     = -2;

    // sso-audit:ignore-field-alignment
    public static final int TYPE_BIND_TEXTURE        = 0;
    public static final int TYPE_ENABLE              = 1;
    public static final int TYPE_DISABLE             = 2;
    public static final int TYPE_BLEND_FUNC          = 3;
    public static final int TYPE_ALPHA_FUNC          = 4;
    public static final int TYPE_SHADE_MODEL         = 5;
    public static final int TYPE_LINE_WIDTH          = 6;
    public static final int TYPE_POINT_SIZE          = 7;
    public static final int TYPE_POLYGON_MODE        = 8;
    public static final int TYPE_HINT                = 9;
    public static final int TYPE_DEPTH_MASK          = 10;
    public static final int TYPE_DEPTH_FUNC          = 11;
    public static final int TYPE_CULL_FACE           = 12;
    public static final int TYPE_FRONT_FACE          = 13;
    public static final int TYPE_COLOR_MASK          = 14;
    public static final int TYPE_STENCIL_FUNC        = 15;
    public static final int TYPE_STENCIL_OP          = 16;
    public static final int TYPE_STENCIL_MASK        = 17;
    public static final int TYPE_SCISSOR             = 18;
    public static final int TYPE_VIEWPORT            = 19;
    public static final int TYPE_CLEAR_COLOR         = 20;
    public static final int TYPE_CLEAR_STENCIL       = 21;
    public static final int TYPE_PIXEL_STOREI        = 22;
    public static final int TYPE_MATRIX_MODE         = 23;
    public static final int TYPE_CLEAR_DEPTH         = 24;
    public static final int TYPE_DEPTH_RANGE         = 25;
    public static final int TYPE_BLEND_FUNC_SEPARATE = 26;

    private int lastType = UNKNOWN;
    private int lastA;
    private int lastB;
    private int lastC;
    private int lastD;
    private int lastAdjacentCommitSeq;

    private @Nullable RenderFrame trackedFrame;

    private int expectedCommitSeq;

    private int capKnownMask;
    private int capEnabledMask;

    private boolean blendKnown;
    private int     blendSrcRgb;
    private int     blendDstRgb;
    private int     blendSrcAlpha;
    private int     blendDstAlpha;

    private int         activeTexUnit = UNIT_UNKNOWN_STABLE;
    private int         tex2dKnownMask;
    private final int[] boundTex2d    = new int[MAX_TRACKED_TEX_UNITS];
    private boolean     unknownUnitTex2dKnown;
    private int         unknownUnitTex2d;
    private int         tex2dCapKnownMask;
    private int         tex2dCapEnabledMask;
    private boolean     unknownUnitTex2dCapKnown;
    private boolean     unknownUnitTex2dCapEnabled;

    private boolean colorMaskKnown;
    private int     colorMaskBits;
    private boolean stencilFuncKnown;
    private int     stencilFunc;
    private int     stencilRef;
    private int     stencilMask;
    private boolean stencilOpKnown;
    private int     stencilOpFail;
    private int     stencilOpZfail;
    private int     stencilOpZpass;
    private boolean alphaFuncKnown;
    private int     alphaFunc;
    private int     alphaRefBits;
    private boolean depthMaskKnown;
    private boolean depthMaskValue;
    private boolean matrixModeKnown;
    private int     matrixModeValue;
    private boolean lineWidthKnown;
    private int     lineWidthBits;
    private int[]   hintTargets = new int[4];
    private int[]   hintModes   = new int[4];
    private int     hintEntryCount;

    public boolean shouldSkip(RenderFrame frame, int type, int a, int b, int c, int d) {
        return shouldSkip(frame, type, a, b, c, d, BridgeSupport.shadowStateDedupEnabled);
    }

    public boolean shouldSkip(RenderFrame frame, int type, int a, int b, int c, int d, boolean shadowEnabled) {
        final int commitSeq = frame.commitSeq();
        if (trackedFrame != frame || commitSeq != expectedCommitSeq) {
            if (trackedFrame != null) {
                invalidate();
            }
            return false;
        }
        if (shadowEnabled) {
            switch (type) {
                case TYPE_ENABLE -> {
                    if (a == GL11.GL_TEXTURE_2D) {
                        if (activeTexUnit >= 0) {
                            int bit = 1 << activeTexUnit;
                            return (tex2dCapKnownMask & bit) != 0 && (tex2dCapEnabledMask & bit) != 0;
                        }
                        if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
                            return unknownUnitTex2dCapKnown && unknownUnitTex2dCapEnabled;
                        }
                        break;
                    }
                    int bit = capBit(a);
                    if (bit != 0) {
                        return (capKnownMask & bit) != 0 && (capEnabledMask & bit) != 0;
                    }
                }
                case TYPE_DISABLE -> {
                    if (a == GL11.GL_TEXTURE_2D) {
                        if (activeTexUnit >= 0) {
                            int bit = 1 << activeTexUnit;
                            return (tex2dCapKnownMask & bit) != 0 && (tex2dCapEnabledMask & bit) == 0;
                        }
                        if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
                            return unknownUnitTex2dCapKnown && !unknownUnitTex2dCapEnabled;
                        }
                        break;
                    }
                    int bit = capBit(a);
                    if (bit != 0) {
                        return (capKnownMask & bit) != 0 && (capEnabledMask & bit) == 0;
                    }
                }
                case TYPE_BLEND_FUNC -> {
                    return blendKnown
                            && blendSrcRgb == a
                            && blendDstRgb == b
                            && blendSrcAlpha == a
                            && blendDstAlpha == b;
                }
                case TYPE_BLEND_FUNC_SEPARATE -> {
                    return blendKnown
                            && blendSrcRgb == a
                            && blendDstRgb == b
                            && blendSrcAlpha == c
                            && blendDstAlpha == d;
                }
                case TYPE_BIND_TEXTURE -> {
                    if (a == GL11.GL_TEXTURE_2D) {
                        if (activeTexUnit >= 0) {
                            int bit = 1 << activeTexUnit;
                            return (tex2dKnownMask & bit) != 0 && boundTex2d[activeTexUnit] == b;
                        }
                        if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
                            return unknownUnitTex2dKnown && unknownUnitTex2d == b;
                        }
                    }
                }
                case TYPE_COLOR_MASK -> {
                    int bits = packColorMask(a, b, c, d);
                    return colorMaskKnown && colorMaskBits == bits;
                }
                case TYPE_STENCIL_FUNC -> {
                    return stencilFuncKnown
                            && stencilFunc == a
                            && stencilRef == b
                            && stencilMask == c;
                }
                case TYPE_STENCIL_OP -> {
                    return stencilOpKnown
                            && stencilOpFail == a
                            && stencilOpZfail == b
                            && stencilOpZpass == c;
                }
                case TYPE_ALPHA_FUNC -> {
                    return alphaFuncKnown
                            && alphaFunc == a
                            && alphaRefBits == b;
                }
                case TYPE_DEPTH_MASK -> {
                    return depthMaskKnown && depthMaskValue == (a != 0);
                }
                case TYPE_MATRIX_MODE -> {
                    return matrixModeKnown && matrixModeValue == a;
                }
                case TYPE_LINE_WIDTH -> {
                    return lineWidthKnown && lineWidthBits == a;
                }
                case TYPE_HINT -> {
                    for (int i = 0; i < hintEntryCount; i++) {
                        if (hintTargets[i] == a) {
                            return hintModes[i] == b;
                        }
                    }
                    return false;
                }
                default -> {
                    // 未纳入 shadow-state 的命令走下方相邻去重。
                }
            }
        }
        if (lastType != type || lastA != a || lastB != b || lastC != c || lastD != d) {
            return false;
        }
        return commitSeq == lastAdjacentCommitSeq;
    }

    public void record(RenderFrame frame, int type, int a, int b, int c, int d) {
        record(frame, frame.commitSeq(), type, a, b, c, d);
    }

    public void record(RenderFrame frame, int committedSeq, int type, int a, int b, int c, int d) {
        if (trackedFrame != frame
                || (committedSeq != expectedCommitSeq && committedSeq != expectedCommitSeq + 1)) {
            invalidate();
            trackedFrame = frame;
        }
        lastType = type;
        lastA = a;
        lastB = b;
        lastC = c;
        lastD = d;
        lastAdjacentCommitSeq = committedSeq;
        expectedCommitSeq = committedSeq;

        switch (type) {
            case TYPE_ENABLE -> {
                if (a == GL11.GL_TEXTURE_2D) {
                    recordTex2dCap(true);
                } else {
                    int bit = capBit(a);
                    if (bit != 0) {
                        capKnownMask |= bit;
                        capEnabledMask |= bit;
                    }
                }
            }
            case TYPE_DISABLE -> {
                if (a == GL11.GL_TEXTURE_2D) {
                    recordTex2dCap(false);
                } else {
                    int bit = capBit(a);
                    if (bit != 0) {
                        capKnownMask |= bit;
                        capEnabledMask &= ~bit;
                    }
                }
            }
            case TYPE_BLEND_FUNC -> {
                blendKnown = true;
                blendSrcRgb = a;
                blendDstRgb = b;
                blendSrcAlpha = a;
                blendDstAlpha = b;
            }
            case TYPE_BLEND_FUNC_SEPARATE -> {
                blendKnown = true;
                blendSrcRgb = a;
                blendDstRgb = b;
                blendSrcAlpha = c;
                blendDstAlpha = d;
            }
            case TYPE_BIND_TEXTURE -> {
                if (a == GL11.GL_TEXTURE_2D) {
                    if (activeTexUnit >= 0) {
                        boundTex2d[activeTexUnit] = b;
                        tex2dKnownMask |= (1 << activeTexUnit);
                    } else if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
                        unknownUnitTex2d = b;
                        unknownUnitTex2dKnown = true;
                    }
                }
            }
            case TYPE_COLOR_MASK -> {
                colorMaskKnown = true;
                colorMaskBits = packColorMask(a, b, c, d);
            }
            case TYPE_STENCIL_FUNC -> {
                stencilFuncKnown = true;
                stencilFunc = a;
                stencilRef = b;
                stencilMask = c;
            }
            case TYPE_STENCIL_OP -> {
                stencilOpKnown = true;
                stencilOpFail = a;
                stencilOpZfail = b;
                stencilOpZpass = c;
            }
            case TYPE_ALPHA_FUNC -> {
                alphaFuncKnown = true;
                alphaFunc = a;
                alphaRefBits = b;
            }
            case TYPE_DEPTH_MASK -> {
                depthMaskKnown = true;
                depthMaskValue = (a != 0);
            }
            case TYPE_MATRIX_MODE -> {
                matrixModeKnown = true;
                matrixModeValue = a;
            }
            case TYPE_LINE_WIDTH -> {
                lineWidthKnown = true;
                lineWidthBits = a;
            }
            case TYPE_HINT -> recordHintEntry(a, b);
            default -> {
                // 仅由单槽相邻缓存记录。
            }
        }
    }

    /**
     * 主线程提交非冲突命令后同步帧提交序号；若提交前后检测到换帧或 aux 线程插队则全量失效。
     */
    public void onMainCommandSubmitted(RenderFrame frame, int seqBefore, int seqAfter) {
        if (trackedFrame == null) {
            return;
        }
        if (trackedFrame != frame || seqBefore != expectedCommitSeq || seqAfter != seqBefore + 1) {
            invalidate();
            return;
        }
        expectedCommitSeq = seqAfter;
        lastType = UNKNOWN;
    }

    public void onActiveTexture(RenderFrame frame, int committedSeq, int textureEnum) {
        if (trackedFrame != frame
                || (committedSeq != expectedCommitSeq && committedSeq != expectedCommitSeq + 1)) {
            invalidate();
            trackedFrame = frame;
        }
        expectedCommitSeq = committedSeq;
        onActiveTexture(textureEnum);
    }

    public void onActiveTexture(int textureEnum) {
        int unit = textureEnum - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
                unknownUnitTex2dKnown = false;
                tex2dKnownMask = 0;
                unknownUnitTex2dCapKnown = false;
                tex2dCapKnownMask = 0;
                tex2dCapEnabledMask = 0;
            }
            activeTexUnit = unit;
        } else {
            unknownUnitTex2dKnown = false;
            unknownUnitTex2dCapKnown = false;
            activeTexUnit = UNIT_OUT_OF_RANGE;
        }
        lastType = UNKNOWN;
    }

    public void onDeleteTexture(int textureId) {
        if (textureId == 0) {
            return;
        }
        if (unknownUnitTex2dKnown && unknownUnitTex2d == textureId) {
            unknownUnitTex2dKnown = false;
        }
        int mask = tex2dKnownMask;
        if (mask != 0) {
            for (int i = 0; i < MAX_TRACKED_TEX_UNITS; i++) {
                int bit = 1 << i;
                if ((mask & bit) != 0 && boundTex2d[i] == textureId) {
                    tex2dKnownMask &= ~bit;
                }
            }
        }
        if (lastType == TYPE_BIND_TEXTURE && lastB == textureId) {
            lastType = UNKNOWN;
        }
    }

    public void invalidateTex2d() {
        tex2dKnownMask = 0;
        unknownUnitTex2dKnown = false;
        if (lastType == TYPE_BIND_TEXTURE) {
            lastType = UNKNOWN;
        }
    }

    public void invalidateActiveTex2d() {
        if (activeTexUnit >= 0) {
            tex2dKnownMask &= ~(1 << activeTexUnit);
        } else {
            unknownUnitTex2dKnown = false;
        }
        lastType = UNKNOWN;
    }

    public void invalidateCap(int cap) {
        if (cap == GL11.GL_TEXTURE_2D) {
            tex2dCapKnownMask = 0;
            tex2dCapEnabledMask = 0;
            unknownUnitTex2dCapKnown = false;
        } else {
            int bit = capBit(cap);
            if (bit != 0) {
                capKnownMask &= ~bit;
            }
        }
        lastType = UNKNOWN;
    }

    public void invalidateBlend() {
        blendKnown = false;
        lastType = UNKNOWN;
    }

    public void invalidateColorMask() {
        colorMaskKnown = false;
        lastType = UNKNOWN;
    }

    public void invalidateStencilFunc() {
        stencilFuncKnown = false;
        lastType = UNKNOWN;
    }

    public void invalidateStencilOp() {
        stencilOpKnown = false;
        lastType = UNKNOWN;
    }

    public void invalidateMatrixMode() {
        matrixModeKnown = false;
        lastType = UNKNOWN;
    }

    public void breakAdjacency() {
        lastType = UNKNOWN;
    }

    private void ensureSyncedToFrame(RenderFrame frame) {
        final int commitSeq = frame.commitSeq();
        if (trackedFrame != frame || commitSeq != expectedCommitSeq) {
            if (trackedFrame != null) {
                invalidate();
            }
            trackedFrame = frame;
            expectedCommitSeq = commitSeq;
        }
    }

    public void recordStreamSpriteState(RenderFrame frame, boolean bindTexture, int textureId,
                                        int blendSrc, int blendDest) {
        ensureSyncedToFrame(frame);
        final int blendBit = 1 << 0; // GL_BLEND
        capKnownMask |= blendBit;
        capEnabledMask &= ~blendBit;
        blendKnown = true;
        blendSrcRgb = blendSrc;
        blendDstRgb = blendDest;
        blendSrcAlpha = blendSrc;
        blendDstAlpha = blendDest;
        // 渲染线程多纹理合批可能触碰 TEXTURE1..7，且在未知活跃单元下实际绑定的是 TEXTURE0，
        // 因此仅在明确处于 TEXTURE0 时更新 0 号单元缓存，其余情况统一清空纹理与启用态缓存。
        if (activeTexUnit == 0) {
            tex2dCapKnownMask = 1;
            tex2dCapEnabledMask = 1;
            unknownUnitTex2dCapKnown = false;
            tex2dKnownMask &= 1;
            unknownUnitTex2dKnown = false;
            if (bindTexture) {
                boundTex2d[0] = textureId;
                tex2dKnownMask |= 1;
            }
        } else {
            tex2dCapKnownMask = 0;
            tex2dCapEnabledMask = 0;
            unknownUnitTex2dCapKnown = false;
            tex2dKnownMask = 0;
            unknownUnitTex2dKnown = false;
        }
        lastType = UNKNOWN;
    }

    public void recordStreamEnable(RenderFrame frame, int cap) {
        ensureSyncedToFrame(frame);
        if (cap == GL11.GL_TEXTURE_2D) {
            recordTex2dCap(true);
        } else {
            final int bit = capBit(cap);
            if (bit != 0) {
                capKnownMask |= bit;
                capEnabledMask |= bit;
            }
        }
        lastType = UNKNOWN;
    }

    public void recordStreamDisable(RenderFrame frame, int cap) {
        ensureSyncedToFrame(frame);
        if (cap == GL11.GL_TEXTURE_2D) {
            recordTex2dCap(false);
        } else {
            final int bit = capBit(cap);
            if (bit != 0) {
                capKnownMask |= bit;
                capEnabledMask &= ~bit;
            }
        }
        lastType = UNKNOWN;
    }

    public void recordStreamBlendFunc(RenderFrame frame, int src, int dst) {
        ensureSyncedToFrame(frame);
        blendKnown = true;
        blendSrcRgb = src;
        blendDstRgb = dst;
        blendSrcAlpha = src;
        blendDstAlpha = dst;
        lastType = UNKNOWN;
    }

    public void recordStreamBindTexture(RenderFrame frame, int textureId) {
        ensureSyncedToFrame(frame);
        recordBoundTex2d(textureId);
        lastType = UNKNOWN;
    }

    public void recordStreamMatrixMode(RenderFrame frame, int mode) {
        ensureSyncedToFrame(frame);
        matrixModeKnown = true;
        matrixModeValue = mode;
        lastType = UNKNOWN;
    }

    public void recordStreamStencilFunc(RenderFrame frame, int func, int ref, int mask) {
        ensureSyncedToFrame(frame);
        stencilFuncKnown = true;
        stencilFunc = func;
        stencilRef = ref;
        stencilMask = mask;
        lastType = UNKNOWN;
    }

    public void recordStreamStencilOp(RenderFrame frame, int fail, int zfail, int zpass) {
        ensureSyncedToFrame(frame);
        stencilOpKnown = true;
        stencilOpFail = fail;
        stencilOpZfail = zfail;
        stencilOpZpass = zpass;
        lastType = UNKNOWN;
    }

    public void recordStreamColorMask(RenderFrame frame, int maskBits) {
        ensureSyncedToFrame(frame);
        colorMaskKnown = true;
        colorMaskBits = maskBits & 0xF;
        lastType = UNKNOWN;
    }

    public void recordStreamAlphaFunc(RenderFrame frame, int func, int refBits) {
        ensureSyncedToFrame(frame);
        alphaFuncKnown = true;
        alphaFunc = func;
        alphaRefBits = refBits;
        lastType = UNKNOWN;
    }

    public void recordStreamLineWidth(RenderFrame frame, int widthBits) {
        ensureSyncedToFrame(frame);
        lineWidthKnown = true;
        lineWidthBits = widthBits;
        lastType = UNKNOWN;
    }

    public void recordStreamHint(RenderFrame frame, int target, int mode) {
        ensureSyncedToFrame(frame);
        recordHintEntry(target, mode);
        lastType = UNKNOWN;
    }

    private void recordHintEntry(int target, int mode) {
        for (int i = 0; i < hintEntryCount; i++) {
            if (hintTargets[i] == target) {
                hintModes[i] = mode;
                return;
            }
        }
        if (hintEntryCount == hintTargets.length) {
            int grown = hintTargets.length * 2;
            hintTargets = Arrays.copyOf(hintTargets, grown);
            hintModes = Arrays.copyOf(hintModes, grown);
        }
        hintTargets[hintEntryCount] = target;
        hintModes[hintEntryCount] = mode;
        hintEntryCount++;
    }

    public void recordFontTextState(RenderFrame frame, boolean atlas, boolean hasTexture, int lastTextureId,
                                    int blendSrc, int blendDest) {
        ensureSyncedToFrame(frame);
        final int blendBit = 1 << 0;
        capKnownMask |= blendBit;
        capEnabledMask &= ~blendBit;
        if (atlas) {
            recordTex2dCap(true);
            if (hasTexture) {
                recordBoundTex2d(lastTextureId);
            }
        }
        blendKnown = true;
        blendSrcRgb = blendSrc;
        blendDstRgb = blendDest;
        blendSrcAlpha = blendSrc;
        blendDstAlpha = blendDest;
        lastType = UNKNOWN;
    }

    public void applyStateImpact(int mask) {
        if (mask == GlDispatch.STATE_IMPACT_NONE) {
            return;
        }
        if (mask == GlDispatch.STATE_IMPACT_ALL) {
            invalidate();
            return;
        }
        if ((mask & GlDispatch.STATE_IMPACT_TEXTURE_2D) != 0) {
            invalidateCap(GL11.GL_TEXTURE_2D);
        }
        if ((mask & GlDispatch.STATE_IMPACT_BLEND) != 0) {
            invalidateCap(GL11.GL_BLEND);
        }
        if ((mask & GlDispatch.STATE_IMPACT_BLEND_FUNC) != 0) {
            invalidateBlend();
        }
        if ((mask & GlDispatch.STATE_IMPACT_ACTIVE_TEX_2D) != 0) {
            invalidateActiveTex2d();
        }
        if ((mask & GlDispatch.STATE_IMPACT_COLOR_MASK) != 0) {
            invalidateColorMask();
        }
        if ((mask & GlDispatch.STATE_IMPACT_MATRIX_MODE) != 0) {
            invalidateMatrixMode();
        }
    }

    private void recordBoundTex2d(int textureId) {
        if (activeTexUnit >= 0) {
            boundTex2d[activeTexUnit] = textureId;
            tex2dKnownMask |= (1 << activeTexUnit);
        } else if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
            unknownUnitTex2d = textureId;
            unknownUnitTex2dKnown = true;
        }
    }

    private void recordTex2dCap(boolean enabled) {
        if (activeTexUnit >= 0) {
            int bit = 1 << activeTexUnit;
            tex2dCapKnownMask |= bit;
            if (enabled) {
                tex2dCapEnabledMask |= bit;
            } else {
                tex2dCapEnabledMask &= ~bit;
            }
        } else if (activeTexUnit == UNIT_UNKNOWN_STABLE) {
            unknownUnitTex2dCapKnown = true;
            unknownUnitTex2dCapEnabled = enabled;
        }
    }

    public void invalidate() {
        lastType = UNKNOWN;
        trackedFrame = null;
        expectedCommitSeq = 0;
        capKnownMask = 0;
        capEnabledMask = 0;
        blendKnown = false;
        activeTexUnit = UNIT_UNKNOWN_STABLE;
        tex2dKnownMask = 0;
        unknownUnitTex2dKnown = false;
        tex2dCapKnownMask = 0;
        tex2dCapEnabledMask = 0;
        unknownUnitTex2dCapKnown = false;
        colorMaskKnown = false;
        stencilFuncKnown = false;
        stencilOpKnown = false;
        alphaFuncKnown = false;
        depthMaskKnown = false;
        matrixModeKnown = false;
        lineWidthKnown = false;
        hintEntryCount = 0;
    }

    private static int capBit(int cap) {
        return switch (cap) {
            case GL11.GL_BLEND -> 1 << 0;
            case GL11.GL_DEPTH_TEST -> 1 << 2;
            case GL11.GL_ALPHA_TEST -> 1 << 3;
            case GL11.GL_SCISSOR_TEST -> 1 << 4;
            case GL11.GL_CULL_FACE -> 1 << 5;
            case GL11.GL_STENCIL_TEST -> 1 << 6;
            case GL11.GL_LIGHTING -> 1 << 7;
            case GL11.GL_LINE_SMOOTH -> 1 << 8;
            default -> 0;
        };
    }

    private static int packColorMask(int r, int g, int b, int a) {
        return (r != 0 ? 1 : 0)
                | (g != 0 ? 2 : 0)
                | (b != 0 ? 4 : 0)
                | (a != 0 ? 8 : 0);
    }

}
