package github.kasuminova.ssoptimizer.bridge.state;

import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/** 主录制线程本地簿记 GL 状态；aux 提交后必须通过屏障再同步，实例非线程安全。 */
public final class SimulatedGlState {
    private static final Logger LOGGER = Logger.getLogger(SimulatedGlState.class);
    public static final int MAX_TEXTURE_UNITS = 32;
    public static final int MAX_MATRIX_STACK  = 64;
    public static final int MAX_ATTRIB_STACK  = 64;

    private static final int MODE_MODELVIEW  = 0;
    private static final int MODE_PROJECTION = 1;
    private static final int MODE_TEXTURE    = 2;
    private static final int MODE_COUNT      = 3;

    private int currentProgram;
    private int activeTexture = GL13.GL_TEXTURE0;
    private boolean activeTextureValid = true;
    private int drawBuffer = GL11.GL_BACK;
    private boolean drawBufferValid = true;
    private final int[] viewport = new int[4];
    private boolean viewportValid;
    private final int[] scissorBox = new int[4];
    private boolean scissorBoxValid;
    private final int[] texture2dBinding = new int[MAX_TEXTURE_UNITS];
    private int texture2dBindingValidMask = -1;
    private int matrixMode = GL11.GL_MODELVIEW;
    private boolean matrixModeValid = true;

    private final float[][] matrixStacks = new float[MODE_COUNT][MAX_MATRIX_STACK * 16];
    private final int[]     matrixDepths = new int[MODE_COUNT];
    /** 按栈槽位记录矩阵有效性（位 idx 对应深度 idx+1），避免 push + loadIdentity + pop 误恢复底层失效矩阵。 */
    private final long[]    matrixValidMask = {1L, 1L, 1L};
    private final int[] attribMasks = new int[MAX_ATTRIB_STACK];
    private final int[] attribViewportSnaps = new int[MAX_ATTRIB_STACK * 4];
    private final boolean[] attribViewportSnapValid = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribScissorSnaps = new int[MAX_ATTRIB_STACK * 4];
    private final boolean[] attribScissorSnapValid = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribMatrixModeSnaps = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribMatrixModeSnapValid = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribActiveTexSnaps = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribActiveTexSnapValid = new boolean[MAX_ATTRIB_STACK];
    private final int[][] attribTex2dBindingSnaps = new int[MAX_ATTRIB_STACK][MAX_TEXTURE_UNITS];
    private final int[] attribTex2dBindingValidMaskSnaps = new int[MAX_ATTRIB_STACK];
    private final int[] attribDrawBufferSnaps = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribDrawBufferSnapValid = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribTex2dEnabledSnaps = new int[MAX_ATTRIB_STACK];
    private final int[] attribTex2dEnabledValidSnaps = new int[MAX_ATTRIB_STACK];
    private int     attribDepth;

    private static final int CAP_COUNT = 7;
    public static final int[] TRACKED_CAPS = {
            GL11.GL_TEXTURE_2D,
            GL11.GL_BLEND,
            GL11.GL_ALPHA_TEST,
            GL11.GL_STENCIL_TEST,
            GL11.GL_SCISSOR_TEST,
            GL11.GL_DEPTH_TEST,
            GL11.GL_CULL_FACE,
    };
    private boolean unpairedServerPopWarned;
    private boolean unpairedClientPopWarned;
    /** 每个能力同时归属于 GL_ENABLE_BIT 与对应功能组，任一位进入 mask 都需快照恢复。 */
    private static final int[] CAP_PUSH_MASKS = {
            GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT,
            GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT,
            GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT,
            GL11.GL_STENCIL_BUFFER_BIT | GL11.GL_ENABLE_BIT,
            GL11.GL_SCISSOR_BIT | GL11.GL_ENABLE_BIT,
            GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_ENABLE_BIT,
            GL11.GL_POLYGON_BIT | GL11.GL_ENABLE_BIT,
    };
    private final boolean[] capEnabled = new boolean[CAP_COUNT];
    /** pop 恢复未快照能力时失效，绝对设置或采入权威值后重新生效。 */
    private final boolean[] capValid   = {true, true, true, true, true, true, true};
    /** GL_TEXTURE_2D 属于 per-texture-unit 状态，按位记录 0..31 单元的启用态与有效位。 */
    private int tex2dEnabledMask;
    private int tex2dEnabledValidMask = -1;

    private static final int BLEND_SRC_RGB_VALID   = 1 << 0;
    private static final int BLEND_DST_RGB_VALID   = 1 << 1;
    private static final int BLEND_SRC_ALPHA_VALID = 1 << 2;
    private static final int BLEND_DST_ALPHA_VALID = 1 << 3;
    private static final int BLEND_FUNC_ALL_VALID  = 0xF;

    private int blendSrcRgb   = GL11.GL_ONE;
    private int blendDstRgb   = GL11.GL_ZERO;
    private int blendSrcAlpha = GL11.GL_ONE;
    private int blendDstAlpha = GL11.GL_ZERO;
    private int blendFuncValidMask = BLEND_FUNC_ALL_VALID;

    private static final int BLEND_EQ_RGB_VALID   = 1 << 0;
    private static final int BLEND_EQ_ALPHA_VALID = 1 << 1;
    private static final int BLEND_EQ_ALL_VALID   = 0x3;

    private int blendEquationRgb   = GL14.GL_FUNC_ADD;
    private int blendEquationAlpha = GL14.GL_FUNC_ADD;
    private int blendEquationValidMask = BLEND_EQ_ALL_VALID;

    private int     alphaFunc      = GL11.GL_ALWAYS;
    private boolean alphaFuncValid = true;
    private float   alphaRef;
    private boolean alphaRefValid = true;

    private int     colorMaskBits  = 0xF;
    private boolean colorMaskValid = true;

    private boolean depthMask      = true;
    private boolean depthMaskValid = true;
    private int     depthFunc      = GL11.GL_LESS;
    private boolean depthFuncValid = true;

    private static final int STENCIL_FUNC_VALID       = 1 << 0;
    private static final int STENCIL_REF_VALID        = 1 << 1;
    private static final int STENCIL_VALUE_MASK_VALID = 1 << 2;
    private static final int STENCIL_FUNC_ALL_VALID   = 0x7;

    private int stencilFunc      = GL11.GL_ALWAYS;
    private int stencilRef;
    private int stencilValueMask = ~0;
    private int stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;

    private int     stencilWriteMask      = ~0;
    private boolean stencilWriteMaskValid = true;

    private static final int STENCIL_FAIL_VALID            = 1 << 0;
    private static final int STENCIL_PASS_DEPTH_FAIL_VALID = 1 << 1;
    private static final int STENCIL_PASS_DEPTH_PASS_VALID = 1 << 2;
    private static final int STENCIL_OP_ALL_VALID          = 0x7;

    private int stencilFail          = GL11.GL_KEEP;
    private int stencilPassDepthFail = GL11.GL_KEEP;
    private int stencilPassDepthPass = GL11.GL_KEEP;
    private int stencilOpValidMask   = STENCIL_OP_ALL_VALID;

    private int     cullFaceMode      = GL11.GL_BACK;
    private boolean cullFaceModeValid = true;
    private int     frontFace         = GL11.GL_CCW;
    private boolean frontFaceValid    = true;

    private int     arrayBufferBinding;
    private boolean arrayBufferBindingValid = true;
    private int     elementArrayBufferBinding;
    private boolean elementArrayBufferBindingValid = true;
    private int     vertexArrayBinding;
    private boolean vertexArrayBindingValid = true;
    private int     drawFramebufferBinding;
    private boolean drawFramebufferBindingValid = true;
    private int     readFramebufferBinding;
    private boolean readFramebufferBindingValid = true;

    private final boolean[][] attribCapSnaps                = new boolean[MAX_ATTRIB_STACK][CAP_COUNT];
    private final int[]       attribCapSnapSet              = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendSrcRgbSnaps        = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendDstRgbSnaps        = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendSrcAlphaSnaps      = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendDstAlphaSnaps      = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendFuncValidMaskSnaps = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendEqRgbSnaps         = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendEqAlphaSnaps       = new int[MAX_ATTRIB_STACK];
    private final int[]       attribBlendEqValidMaskSnaps   = new int[MAX_ATTRIB_STACK];
    private final int[]       attribAlphaFuncSnaps          = new int[MAX_ATTRIB_STACK];
    private final float[]     attribAlphaRefSnaps           = new float[MAX_ATTRIB_STACK];
    private final boolean[]   attribAlphaSnapValid          = new boolean[MAX_ATTRIB_STACK];
    private final int[]       attribColorMaskSnaps          = new int[MAX_ATTRIB_STACK];
    private final boolean[]   attribColorMaskSnapValid      = new boolean[MAX_ATTRIB_STACK];
    private final boolean[]   attribDepthMaskSnaps          = new boolean[MAX_ATTRIB_STACK];
    private final boolean[]   attribDepthMaskSnapValid      = new boolean[MAX_ATTRIB_STACK];
    private final int[]       attribDepthFuncSnaps          = new int[MAX_ATTRIB_STACK];
    private final boolean[]   attribDepthFuncSnapValid      = new boolean[MAX_ATTRIB_STACK];
    private final int[]       attribStencilFuncSnaps        = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilRefSnaps         = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilValMaskSnaps     = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilFuncValidSnaps   = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilWriteMaskSnaps   = new int[MAX_ATTRIB_STACK];
    private final boolean[]   attribStencilWriteValidSnaps  = new boolean[MAX_ATTRIB_STACK];
    private final int[]       attribStencilFailSnaps        = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilZfailSnaps       = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilZpassSnaps       = new int[MAX_ATTRIB_STACK];
    private final int[]       attribStencilOpValidSnaps     = new int[MAX_ATTRIB_STACK];
    private final int[]       attribCullFaceSnaps           = new int[MAX_ATTRIB_STACK];
    private final boolean[]   attribCullFaceSnapValid       = new boolean[MAX_ATTRIB_STACK];
    private final int[]       attribFrontFaceSnaps          = new int[MAX_ATTRIB_STACK];
    private final boolean[]   attribFrontFaceSnapValid      = new boolean[MAX_ATTRIB_STACK];

    private final int[]     clientMasks          = new int[MAX_ATTRIB_STACK];
    private final int[]     clientArrayBufSnaps  = new int[MAX_ATTRIB_STACK];
    private final boolean[] clientArraySnapValid = new boolean[MAX_ATTRIB_STACK];
    private int     clientDepth;

    private static final int LIST_SIDE_ACTIVE_TEXTURE  = 1 << 0;
    private static final int LIST_SIDE_TEX2D_BINDING   = 1 << 1;
    private static final int LIST_SIDE_DRAW_BUFFER     = 1 << 2;
    private static final int LIST_SIDE_VIEWPORT        = 1 << 3;
    private static final int LIST_SIDE_MATRIX_MODE     = 1 << 4;
    private static final int LIST_SIDE_MATRICES        = 1 << 5;
    private static final int LIST_SIDE_CAPS            = 1 << 6;
    private static final int LIST_SIDE_BLEND_EQ        = 1 << 7;
    private static final int LIST_SIDE_ALPHA_FUNC      = 1 << 8;
    private static final int LIST_SIDE_TEX_PARAMS      = 1 << 9;
    private static final int LIST_SIDE_ATTRIB_UNPAIRED = 1 << 10;
    private static final int LIST_SIDE_BLEND_FUNC      = 1 << 11;
    private static final int LIST_SIDE_COLOR_MASK      = 1 << 12;
    private static final int LIST_SIDE_SCISSOR_BOX     = 1 << 13;
    private static final int LIST_SIDE_DEPTH           = 1 << 14;
    private static final int LIST_SIDE_STENCIL         = 1 << 15;
    private static final int LIST_SIDE_POLYGON         = 1 << 16;
    /** 未知显示列表按保守范围使可变状态失效，不清除既有纹理对象尺寸缓存（除非列表内显式编译了 glTexImage2D）。 */
    private static final int LIST_SIDE_ALL             = LIST_SIDE_ACTIVE_TEXTURE
            | LIST_SIDE_TEX2D_BINDING
            | LIST_SIDE_DRAW_BUFFER
            | LIST_SIDE_VIEWPORT
            | LIST_SIDE_MATRIX_MODE
            | LIST_SIDE_MATRICES
            | LIST_SIDE_CAPS
            | LIST_SIDE_BLEND_EQ
            | LIST_SIDE_ALPHA_FUNC
            | LIST_SIDE_BLEND_FUNC
            | LIST_SIDE_COLOR_MASK
            | LIST_SIDE_SCISSOR_BOX
            | LIST_SIDE_DEPTH
            | LIST_SIDE_STENCIL
            | LIST_SIDE_POLYGON;

    private static final int SLICE_TOUCH_PROGRAM          = 1 << 0;
    private static final int SLICE_TOUCH_ACTIVE_TEXTURE   = 1 << 1;
    private static final int SLICE_TOUCH_DRAW_BUFFER      = 1 << 2;
    private static final int SLICE_TOUCH_VIEWPORT         = 1 << 3;
    private static final int SLICE_TOUCH_SCISSOR_BOX      = 1 << 4;
    private static final int SLICE_TOUCH_BLEND_FUNC       = 1 << 5;
    private static final int SLICE_TOUCH_BLEND_EQ         = 1 << 6;
    private static final int SLICE_TOUCH_ALPHA_FUNC       = 1 << 7;
    private static final int SLICE_TOUCH_COLOR_MASK       = 1 << 8;
    private static final int SLICE_TOUCH_DEPTH_MASK       = 1 << 9;
    private static final int SLICE_TOUCH_DEPTH_FUNC       = 1 << 10;
    private static final int SLICE_TOUCH_STENCIL_FUNC     = 1 << 11;
    private static final int SLICE_TOUCH_STENCIL_MASK     = 1 << 12;
    private static final int SLICE_TOUCH_STENCIL_OP       = 1 << 13;
    private static final int SLICE_TOUCH_CULL_FACE        = 1 << 14;
    private static final int SLICE_TOUCH_FRONT_FACE       = 1 << 15;
    private static final int SLICE_TOUCH_ARRAY_BUFFER     = 1 << 16;
    private static final int SLICE_TOUCH_ELEMENT_BUFFER   = 1 << 17;
    private static final int SLICE_TOUCH_VAO              = 1 << 18;
    private static final int SLICE_TOUCH_DRAW_FBO         = 1 << 19;
    private static final int SLICE_TOUCH_READ_FBO         = 1 << 20;

    private boolean secondarySliceMode;
    private int sliceTouchedMask;
    private int sliceCapTouchedMask;
    private boolean sliceComplexAttrib;
    private boolean sliceTouchedEntryTex2dBinding;
    private int sliceEntryTex2dBinding;
    private boolean sliceTouchedEntryTex2dEnabled;
    private boolean sliceEntryTex2dEnabled;
    private int sliceExplicitTex2dBindingMask;
    private int sliceExplicitTex2dEnabledMask;
    private boolean sliceUnknownTex2dBinding;
    private boolean sliceUnknownTex2dEnabled;

    /** 并行次级切片录制期间产生的状态变更摘要，供主线程按提交顺序精确合入。 */
    public static final class SliceStateDelta {
        int touchedMask;
        int capTouchedMask;
        boolean complexAttrib;
        boolean touchedEntryTex2dBinding;
        int entryTex2dBinding;
        boolean touchedEntryTex2dEnabled;
        boolean entryTex2dEnabled;
        int explicitTex2dBindingMask;
        int explicitTex2dEnabledMask;
        boolean unknownTex2dBinding;
        boolean unknownTex2dEnabled;
        final int[] texture2dBinding = new int[MAX_TEXTURE_UNITS];
        int texture2dBindingValidMask;
        int tex2dEnabledMask;
        int tex2dEnabledValidMask;

        int currentProgram;
        int activeTexture;
        boolean activeTextureValid;
        int drawBuffer;
        boolean drawBufferValid;
        final int[] viewport = new int[4];
        boolean viewportValid;
        final int[] scissorBox = new int[4];
        boolean scissorBoxValid;
        final boolean[] capEnabled = new boolean[CAP_COUNT];
        final boolean[] capValid = new boolean[CAP_COUNT];
        int blendSrcRgb;
        int blendDstRgb;
        int blendSrcAlpha;
        int blendDstAlpha;
        int blendFuncValidMask;
        int blendEquationRgb;
        int blendEquationAlpha;
        int blendEquationValidMask;
        int alphaFunc;
        boolean alphaFuncValid;
        float alphaRef;
        boolean alphaRefValid;
        int colorMaskBits;
        boolean colorMaskValid;
        boolean depthMask;
        boolean depthMaskValid;
        int depthFunc;
        boolean depthFuncValid;
        int stencilFunc;
        int stencilRef;
        int stencilValueMask;
        int stencilFuncValidMask;
        int stencilWriteMask;
        boolean stencilWriteMaskValid;
        int stencilFail;
        int stencilPassDepthFail;
        int stencilPassDepthPass;
        int stencilOpValidMask;
        int cullFaceMode;
        boolean cullFaceModeValid;
        int frontFace;
        boolean frontFaceValid;
        int arrayBufferBinding;
        boolean arrayBufferBindingValid;
        int elementArrayBufferBinding;
        boolean elementArrayBufferBindingValid;
        int vertexArrayBinding;
        boolean vertexArrayBindingValid;
        int drawFramebufferBinding;
        boolean drawFramebufferBindingValid;
        int readFramebufferBinding;
        boolean readFramebufferBindingValid;

        public void reset() {
            touchedMask = 0;
            capTouchedMask = 0;
            complexAttrib = false;
            touchedEntryTex2dBinding = false;
            entryTex2dBinding = 0;
            touchedEntryTex2dEnabled = false;
            entryTex2dEnabled = false;
            explicitTex2dBindingMask = 0;
            explicitTex2dEnabledMask = 0;
            unknownTex2dBinding = false;
            unknownTex2dEnabled = false;
            texture2dBindingValidMask = 0;
            tex2dEnabledMask = 0;
            tex2dEnabledValidMask = 0;
        }
    }

    private final DisplayListEffectTracker displayLists =
            new DisplayListEffectTracker(MAX_ATTRIB_STACK, MAX_ATTRIB_STACK);

    public SimulatedGlState() {
        for (int mode = 0; mode < MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            identity(matrixStacks[mode], 0);
        }
    }

    public void onUseProgram(final int program) {
        currentProgram = program;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_PROGRAM;
        }
        // 使用中删除的 program 在解绑（切换到其他 program）时销毁，名字随之失效
        if (!pendingDeletePrograms.isEmpty()) {
            for (final Integer pending : pendingDeletePrograms) {
                if (pending != program) {
                    programNames.remove(pending);
                }
            }
            pendingDeletePrograms.removeIf(pending -> pending != program);
        }
    }

    private static final int FAST_TEXTURE_ID_LIMIT = 65536;

    private final java.util.Set<Integer> programNames = new java.util.HashSet<>();
    private final java.util.Set<Integer> pendingDeletePrograms = new java.util.HashSet<>();
    private final long[] textureNameWords = new long[FAST_TEXTURE_ID_LIMIT >>> 6];
    private java.util.Set<Integer> overflowTextureNames;
    private final java.util.Map<Integer, int[]> texLevel0Params = new java.util.HashMap<>();
    /** GL_MAX_* 常量缓存，在上下文重建时清空。 */
    private final java.util.Map<Integer, Integer> capsCache = new java.util.HashMap<>();

    public void onCreateProgram(final int program) {
        programNames.add(program);
    }

    /** 使用中删除按 GL 规范延迟销毁（glIsProgram 仍 true 直到解绑），见 {@link #onUseProgram}。 */
    public void onDeleteProgram(final int program) {
        if (program == currentProgram) {
            pendingDeletePrograms.add(program);
        } else {
            programNames.remove(program);
        }
    }

    public boolean isProgram(final int program) {
        return programNames.contains(program);
    }

    public boolean isTexture(final int texture) {
        if (texture >= 0 && texture < FAST_TEXTURE_ID_LIMIT) {
            return (textureNameWords[texture >>> 6] & (1L << texture)) != 0L;
        }
        return overflowTextureNames != null && overflowTextureNames.contains(texture);
    }

    public void onGenTexture(final int texture) {
        addTextureName(texture);
    }

    private void addTextureName(final int texture) {
        if (texture >= 0 && texture < FAST_TEXTURE_ID_LIMIT) {
            final int idx = texture >>> 6;
            final long bit = 1L << texture;
            if ((textureNameWords[idx] & bit) == 0L) {
                textureNameWords[idx] |= bit;
            }
            return;
        }
        if (overflowTextureNames == null) {
            overflowTextureNames = new java.util.HashSet<>();
        }
        overflowTextureNames.add(texture);
    }

    private void removeTextureName(final int texture) {
        if (texture >= 0 && texture < FAST_TEXTURE_ID_LIMIT) {
            final int idx = texture >>> 6;
            final long bit = 1L << texture;
            if ((textureNameWords[idx] & bit) != 0L) {
                textureNameWords[idx] &= ~bit;
            }
            return;
        }
        if (overflowTextureNames != null) {
            overflowTextureNames.remove(texture);
        }
    }

    private void clearTextureNames() {
        java.util.Arrays.fill(textureNameWords, 0L);
        if (overflowTextureNames != null) {
            overflowTextureNames.clear();
        }
    }

    public void onActiveTexture(final int texture) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_ACTIVE_TEXTURE, GL11.GL_TEXTURE_BIT)) {
            return;
        }
        activeTexture = texture;
        activeTextureValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_ACTIVE_TEXTURE;
        }
    }

    public void onDrawBuffer(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DRAW_BUFFER, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        drawBuffer = mode;
        drawBufferValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_DRAW_BUFFER;
        }
    }

    /**
     * glDrawBuffers 簿记：GL_DRAW_BUFFER 单值查询的规范语义即 DRAW_BUFFER0，
     * 记录 buffers 首元素（与模组保存/恢复惯用法逐指令一致）。
     */
    public void onDrawBuffers(final int firstBuffer) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DRAW_BUFFER, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        drawBuffer = firstBuffer;
        drawBufferValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_DRAW_BUFFER;
        }
    }

    public void onViewport(final int x, final int y, final int width, final int height) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_VIEWPORT, GL11.GL_VIEWPORT_BIT)) {
            return;
        }
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
        viewportValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_VIEWPORT;
        }
    }

    public void onScissor(final int x, final int y, final int width, final int height) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_SCISSOR_BOX, GL11.GL_SCISSOR_BIT)) {
            return;
        }
        scissorBox[0] = x;
        scissorBox[1] = y;
        scissorBox[2] = width;
        scissorBox[3] = height;
        scissorBoxValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_SCISSOR_BOX;
        }
    }

    public void onBindTexture(final int target, final int texture) {
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(LIST_SIDE_TEX2D_BINDING, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        // glIsTexture 簿记：名字被 bind 即创建纹理对象（GL1.x 语义），与 target 无关；
        // 名字 0 是「无纹理」占位而非纹理对象，不入册
        if (texture != 0) {
            addTextureName(texture);
        }
        if (target != GL11.GL_TEXTURE_2D) {
            return;
        }
        if (!activeTextureValid) {
            if (secondarySliceMode && (sliceTouchedMask & SLICE_TOUCH_ACTIVE_TEXTURE) == 0) {
                sliceTouchedEntryTex2dBinding = true;
                sliceEntryTex2dBinding = texture;
            } else {
                texture2dBindingValidMask = 0;
                if (secondarySliceMode) {
                    sliceUnknownTex2dBinding = true;
                }
            }
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
            texture2dBinding[unit] = texture;
            final int bit = 1 << unit;
            texture2dBindingValidMask |= bit;
            if (secondarySliceMode) {
                sliceExplicitTex2dBindingMask |= bit;
            }
        } else if (secondarySliceMode) {
            sliceUnknownTex2dBinding = true;
        }
    }

    public void onDeleteTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        removeTextureName(texture);
        texLevel0Params.remove(texture);
        if (secondarySliceMode && sliceTouchedEntryTex2dBinding && sliceEntryTex2dBinding == texture) {
            sliceEntryTex2dBinding = 0;
        }
        for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
            if ((texture2dBindingValidMask & (1 << unit)) != 0 && texture2dBinding[unit] == texture) {
                texture2dBinding[unit] = 0;
            }
        }
        // 已压栈快照若持有被删纹理，pop 时不返回已失效句柄，退回真实查询。
        for (int depth = 0; depth < attribDepth; depth++) {
            final int validMask = attribTex2dBindingValidMaskSnaps[depth];
            if (validMask == 0 || (attribMasks[depth] & GL11.GL_TEXTURE_BIT) == 0) {
                continue;
            }
            final int[] snap = attribTex2dBindingSnaps[depth];
            for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
                final int bit = 1 << unit;
                if ((validMask & bit) != 0 && snap[unit] == texture) {
                    attribTex2dBindingValidMaskSnaps[depth] &= ~bit;
                }
            }
        }
    }

    /**
     * glTexImage2D/glCopyTexImage2D 簿记：TEXTURE_2D + level 0 时记录当前绑定纹理的
     * 尺寸与 internalFormat（参数直出，无需回读）；其余 target/level 不跟踪。
     */
    public void onTexImage2D(final int target, final int level, final int internalformat,
                      final int width, final int height) {
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_2D && level == 0) {
                displayLists.recordSideEffect(LIST_SIDE_TEX_PARAMS, 0);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (target != GL11.GL_TEXTURE_2D || level != 0 || !activeTextureValid) {
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texture2dBindingValidMask & (1 << unit)) == 0) {
            return;
        }
        final int bound = texture2dBinding[unit];
        if (bound != 0) {
            texLevel0Params.put(bound, new int[]{width, height, internalformat});
        }
    }

    /**
     * 记录不改变当前绑定槽位的直接纹理上传（例如内部上传后已恢复原 GL_TEXTURE_BINDING_2D 的图集页），
     * 同步登记纹理句柄与 level 0 参数。
     */
    public void onDirectTextureUploaded(final int texture, final int internalFormat,
                                        final int width, final int height) {
        if (texture <= 0) {
            return;
        }
        addTextureName(texture);
        texLevel0Params.put(texture, new int[]{width, height, internalFormat});
    }

    /**
     * glGetTexLevelParameteri 仿真：仅 TEXTURE_2D + level 0 + 已簿记纹理 +
     * WIDTH/HEIGHT/INTERNAL_FORMAT/BORDER（border 恒 0）；其余返回 null 回退阻塞。
     */
    public Integer getTexLevelParam(final int target, final int level, final int pname) {
        if (target != GL11.GL_TEXTURE_2D || level != 0 || !activeTextureValid) {
            return null;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texture2dBindingValidMask & (1 << unit)) == 0) {
            return null;
        }
        final int[] params = texLevel0Params.get(texture2dBinding[unit]);
        if (params == null) {
            return null;
        }
        switch (pname) {
            case GL11.GL_TEXTURE_WIDTH:
                return params[0];
            case GL11.GL_TEXTURE_HEIGHT:
                return params[1];
            case GL11.GL_TEXTURE_INTERNAL_FORMAT:
                return params[2];
            case GL11.GL_TEXTURE_BORDER:
                return 0;
            default:
                return null;
        }
    }

    /** caps 白名单（GL_MAX_* 族，上下文生命周期内不变的实现常量）。 */
    public static boolean isCapConstant(final int pname) {
        switch (pname) {
            case GL11.GL_MAX_TEXTURE_SIZE:
            case GL11.GL_MAX_CLIP_PLANES:
            case GL11.GL_MAX_LIGHTS:
            case GL11.GL_MAX_MODELVIEW_STACK_DEPTH:
            case GL11.GL_MAX_PROJECTION_STACK_DEPTH:
            case GL11.GL_MAX_TEXTURE_STACK_DEPTH:
            case GL11.GL_MAX_ATTRIB_STACK_DEPTH:
            case GL11.GL_MAX_CLIENT_ATTRIB_STACK_DEPTH:
            case GL20.GL_MAX_TEXTURE_IMAGE_UNITS:
            case GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS:
            case GL20.GL_MAX_TEXTURE_COORDS:
            case GL20.GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS:
                return true;
            default:
                return false;
        }
    }

    /** caps 缓存查询；未缓存返回 null。 */
    public Integer cachedCap(final int pname) {
        return capsCache.get(pname);
    }

    /** caps 首次阻塞读回后采入缓存。 */
    public void adoptCap(final int pname, final int value) {
        capsCache.put(pname, value);
    }

    public void onMatrixMode(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_MATRIX_MODE, GL11.GL_TRANSFORM_BIT)) {
            return;
        }
        matrixMode = mode;
        matrixModeValid = true;
    }

    public void onEnable(final int cap) {
        final int slot = capSlot(cap);
        if (displayLists.isCompiling()) {
            if (slot >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, CAP_PUSH_MASKS[slot]);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_TEXTURE_2D) {
            setActiveTex2dEnabled(true);
            return;
        }
        if (slot >= 0) {
            capEnabled[slot] = true;
            capValid[slot] = true;
            if (secondarySliceMode) {
                sliceCapTouchedMask |= (1 << slot);
            }
        }
    }

    public void onDisable(final int cap) {
        final int slot = capSlot(cap);
        if (displayLists.isCompiling()) {
            if (slot >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, CAP_PUSH_MASKS[slot]);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_TEXTURE_2D) {
            setActiveTex2dEnabled(false);
            return;
        }
        if (slot >= 0) {
            capEnabled[slot] = false;
            capValid[slot] = true;
            if (secondarySliceMode) {
                sliceCapTouchedMask |= (1 << slot);
            }
        }
    }

    /** 索引化 glEnablei/glDisablei 仅按保守策略令对应被跟踪能力失效。 */
    public void invalidateCap(final int cap) {
        final int slot = capSlot(cap);
        if (displayLists.isCompiling()) {
            if (slot >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, CAP_PUSH_MASKS[slot]);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_TEXTURE_2D) {
            tex2dEnabledValidMask = 0;
            if (secondarySliceMode) {
                sliceUnknownTex2dEnabled = true;
            }
            return;
        }
        if (slot >= 0) {
            capValid[slot] = false;
            if (secondarySliceMode) {
                sliceCapTouchedMask |= (1 << slot);
            }
        }
    }

    private void setActiveTex2dEnabled(final boolean enabled) {
        if (!activeTextureValid) {
            if (secondarySliceMode && (sliceTouchedMask & SLICE_TOUCH_ACTIVE_TEXTURE) == 0) {
                sliceTouchedEntryTex2dEnabled = true;
                sliceEntryTex2dEnabled = enabled;
            } else {
                tex2dEnabledValidMask = 0;
                if (secondarySliceMode) {
                    sliceUnknownTex2dEnabled = true;
                }
            }
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
            final int bit = 1 << unit;
            if (enabled) {
                tex2dEnabledMask |= bit;
            } else {
                tex2dEnabledMask &= ~bit;
            }
            tex2dEnabledValidMask |= bit;
            if (secondarySliceMode) {
                sliceExplicitTex2dEnabledMask |= bit;
            }
        } else if (secondarySliceMode) {
            sliceUnknownTex2dEnabled = true;
        }
    }

    public void onBlendFunc(final int sfactor, final int dfactor) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendSrcRgb = sfactor;
        blendDstRgb = dfactor;
        blendSrcAlpha = sfactor;
        blendDstAlpha = dfactor;
        blendFuncValidMask = BLEND_FUNC_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_FUNC;
        }
    }

    public void onBlendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendSrcRgb = srcRgb;
        blendDstRgb = dstRgb;
        blendSrcAlpha = srcAlpha;
        blendDstAlpha = dstAlpha;
        blendFuncValidMask = BLEND_FUNC_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_FUNC;
        }
    }

    public void invalidateBlendFunc() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendFuncValidMask = 0;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_FUNC;
        }
    }

    public void onBlendEquation(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationRgb = mode;
        blendEquationAlpha = mode;
        blendEquationValidMask = BLEND_EQ_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_EQ;
        }
    }

    public void onBlendEquationSeparate(final int modeRgb, final int modeAlpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationRgb = modeRgb;
        blendEquationAlpha = modeAlpha;
        blendEquationValidMask = BLEND_EQ_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_EQ;
        }
    }

    public void invalidateBlendEquation() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationValidMask = 0;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_EQ;
        }
    }

    public void onAlphaFunc(final int func, final float ref) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        alphaFunc = func;
        alphaRef = ref;
        alphaFuncValid = true;
        alphaRefValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_ALPHA_FUNC;
        }
    }

    public void onColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        colorMaskBits = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        colorMaskValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_COLOR_MASK;
        }
    }

    public void invalidateColorMask() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        colorMaskValid = false;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_COLOR_MASK;
        }
    }

    public void onDepthMask(final boolean flag) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DEPTH, GL11.GL_DEPTH_BUFFER_BIT)) {
            return;
        }
        depthMask = flag;
        depthMaskValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_DEPTH_MASK;
        }
    }

    public void onDepthFunc(final int func) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DEPTH, GL11.GL_DEPTH_BUFFER_BIT)) {
            return;
        }
        depthFunc = func;
        depthFuncValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_DEPTH_FUNC;
        }
    }

    public void onStencilFunc(final int func, final int ref, final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFunc = func;
        stencilRef = ref;
        stencilValueMask = mask;
        stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_FUNC;
        }
    }

    public void invalidateStencilFunc() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFuncValidMask = 0;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_FUNC;
        }
    }

    public void onStencilOp(final int fail, final int zfail, final int zpass) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFail = fail;
        stencilPassDepthFail = zfail;
        stencilPassDepthPass = zpass;
        stencilOpValidMask = STENCIL_OP_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_OP;
        }
    }

    public void invalidateStencilOp() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilOpValidMask = 0;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_OP;
        }
    }

    public void onStencilMask(final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilWriteMask = mask;
        stencilWriteMaskValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_MASK;
        }
    }

    public void invalidateStencilMask() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilWriteMaskValid = false;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_MASK;
        }
    }

    public void onCullFace(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        cullFaceMode = mode;
        cullFaceModeValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_CULL_FACE;
        }
    }

    public void onFrontFace(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        frontFace = mode;
        frontFaceValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_FRONT_FACE;
        }
    }

    /** glBindBuffer 簿记；其余 target（PIXEL_PACK 等）不跟踪。 */
    public void onBindBuffer(final int target, final int buffer) {
        if (target == GL15.GL_ARRAY_BUFFER) {
            arrayBufferBinding = buffer;
            arrayBufferBindingValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_ARRAY_BUFFER;
            }
        } else if (target == GL15.GL_ELEMENT_ARRAY_BUFFER) {
            elementArrayBufferBinding = buffer;
            elementArrayBufferBindingValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_ELEMENT_BUFFER;
            }
        }
    }

    public void onDeleteBuffer(final int buffer) {
        if (buffer <= 0) {
            return;
        }
        if (arrayBufferBindingValid && arrayBufferBinding == buffer) {
            arrayBufferBinding = 0;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_ARRAY_BUFFER;
            }
        }
        if (elementArrayBufferBindingValid && elementArrayBufferBinding == buffer) {
            elementArrayBufferBinding = 0;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_ELEMENT_BUFFER;
            }
        }
    }

    public void onBindVertexArray(final int vao) {
        final boolean changed = !vertexArrayBindingValid || vertexArrayBinding != vao;
        vertexArrayBinding = vao;
        vertexArrayBindingValid = true;
        if (changed) {
            // GL_ELEMENT_ARRAY_BUFFER_BINDING 属于 VAO 容器状态，切换 VAO 后原 EBO 缓存失效
            elementArrayBufferBindingValid = false;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_ELEMENT_BUFFER;
            }
        }
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_VAO;
        }
    }

    public void onDeleteVertexArray(final int vao) {
        if (vao <= 0) {
            return;
        }
        if (vertexArrayBindingValid && vertexArrayBinding == vao) {
            vertexArrayBinding = 0;
            elementArrayBufferBindingValid = false;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_VAO | SLICE_TOUCH_ELEMENT_BUFFER;
            }
        }
    }

    public void onDeleteVertexArrays(final IntBuffer arrays) {
        if (arrays == null) {
            return;
        }
        for (int i = arrays.position(); i < arrays.limit(); i++) {
            onDeleteVertexArray(arrays.get(i));
        }
    }

    public int drawFramebufferBinding() {
        return drawFramebufferBinding;
    }

    public void onBindFramebuffer(final int target, final int framebuffer) {
        if (target == GL30.GL_FRAMEBUFFER) {
            final boolean drawChanged = !drawFramebufferBindingValid || drawFramebufferBinding != framebuffer;
            drawFramebufferBinding = framebuffer;
            drawFramebufferBindingValid = true;
            readFramebufferBinding = framebuffer;
            readFramebufferBindingValid = true;
            if (drawChanged) {
                // GL_DRAW_BUFFER 属于当前绑定的 Draw FBO 状态，切换 FBO 后失效
                drawBufferValid = false;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_DRAW_BUFFER;
                }
            }
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_DRAW_FBO | SLICE_TOUCH_READ_FBO;
            }
        } else if (target == GL30.GL_DRAW_FRAMEBUFFER) {
            final boolean drawChanged = !drawFramebufferBindingValid || drawFramebufferBinding != framebuffer;
            drawFramebufferBinding = framebuffer;
            drawFramebufferBindingValid = true;
            if (drawChanged) {
                drawBufferValid = false;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_DRAW_BUFFER;
                }
            }
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_DRAW_FBO;
            }
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            readFramebufferBinding = framebuffer;
            readFramebufferBindingValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_READ_FBO;
            }
        }
    }

    public void onDeleteFramebuffer(final int framebuffer) {
        if (framebuffer <= 0) {
            return;
        }
        if (drawFramebufferBindingValid && drawFramebufferBinding == framebuffer) {
            drawFramebufferBinding = 0;
            drawBufferValid = false;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_DRAW_FBO | SLICE_TOUCH_DRAW_BUFFER;
            }
        }
        if (readFramebufferBindingValid && readFramebufferBinding == framebuffer) {
            readFramebufferBinding = 0;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_READ_FBO;
            }
        }
    }

    public void onDeleteFramebuffers(final IntBuffer framebuffers) {
        if (framebuffers == null) {
            return;
        }
        for (int i = framebuffers.position(); i < framebuffers.limit(); i++) {
            onDeleteFramebuffer(framebuffers.get(i));
        }
    }


    public void onLoadIdentity() {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        identity(matrixStacks[mode], topOffset(mode));
        setTopMatrixValid(mode, true);
    }

    public void onLoadMatrix(final FloatBuffer matrix) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        if (matrix.remaining() < 16) {
            return;
        }
        final float[] stack = matrixStacks[mode];
        final int top = topOffset(mode);
        final int position = matrix.position();
        for (int i = 0; i < 16; i++) {
            stack[top + i] = matrix.get(position + i);
        }
        setTopMatrixValid(mode, true);
    }

    public void onMultMatrix(final FloatBuffer matrix) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        if (matrix.remaining() < 16) {
            return;
        }
        final float[] operand = new float[16];
        final int position = matrix.position();
        for (int i = 0; i < 16; i++) {
            operand[i] = matrix.get(position + i);
        }
        final float[] stack = matrixStacks[mode];
        multiplyInPlace(stack, topOffset(mode), operand);
    }

    public void onLoadMatrix(final DoubleBuffer matrix) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        if (matrix.remaining() < 16) {
            return;
        }
        final float[] stack = matrixStacks[mode];
        final int top = topOffset(mode);
        final int position = matrix.position();
        for (int i = 0; i < 16; i++) {
            stack[top + i] = (float) matrix.get(position + i);
        }
        setTopMatrixValid(mode, true);
    }

    public void onMultMatrix(final DoubleBuffer matrix) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        if (matrix.remaining() < 16) {
            return;
        }
        final float[] operand = new float[16];
        final int position = matrix.position();
        for (int i = 0; i < 16; i++) {
            operand[i] = (float) matrix.get(position + i);
        }
        final float[] stack = matrixStacks[mode];
        multiplyInPlace(stack, topOffset(mode), operand);
    }

    public void onTranslate(final double x, final double y, final double z) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        final float[] stack = matrixStacks[mode];
        final int top = topOffset(mode);
        // M = M * T：新末列 = x*col0 + y*col1 + z*col2 + col3，其余列不变
        for (int row = 0; row < 4; row++) {
            stack[top + 12 + row] = (float) (stack[top + row] * x
                    + stack[top + 4 + row] * y
                    + stack[top + 8 + row] * z
                    + stack[top + 12 + row]);
        }
    }

    public void onScale(final double x, final double y, final double z) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        final float[] stack = matrixStacks[mode];
        final int top = topOffset(mode);
        for (int row = 0; row < 4; row++) {
            stack[top + row] *= (float) x;
            stack[top + 4 + row] *= (float) y;
            stack[top + 8 + row] *= (float) z;
        }
    }

    public void onRotate(final double angleDegrees, final double x, final double y, final double z) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        final double length = Math.sqrt(x * x + y * y + z * z);
        if (length == 0.0) {
            return;
        }
        final double nx = x / length;
        final double ny = y / length;
        final double nz = z / length;
        final double radians = Math.toRadians(angleDegrees);
        final double c = Math.cos(radians);
        final double s = Math.sin(radians);
        final double t = 1.0 - c;
        // 列主序旋转矩阵（GL glRotate 约定）
        final float[] rotation = new float[16];
        rotation[0] = (float) (t * nx * nx + c);
        rotation[1] = (float) (t * nx * ny + s * nz);
        rotation[2] = (float) (t * nx * nz - s * ny);
        rotation[4] = (float) (t * nx * ny - s * nz);
        rotation[5] = (float) (t * ny * ny + c);
        rotation[6] = (float) (t * ny * nz + s * nx);
        rotation[8] = (float) (t * nx * nz + s * ny);
        rotation[9] = (float) (t * ny * nz - s * nx);
        rotation[10] = (float) (t * nz * nz + c);
        rotation[15] = 1.0f;
        final float[] stack = matrixStacks[mode];
        multiplyInPlace(stack, topOffset(mode), rotation);
    }

    public void onOrtho(final double left, final double right, final double bottom, final double top,
                 final double zNear, final double zFar) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        final float[] ortho = new float[16];
        ortho[0] = (float) (2.0 / (right - left));
        ortho[5] = (float) (2.0 / (top - bottom));
        ortho[10] = (float) (-2.0 / (zFar - zNear));
        ortho[12] = (float) (-(right + left) / (right - left));
        ortho[13] = (float) (-(top + bottom) / (top - bottom));
        ortho[14] = (float) (-(zFar + zNear) / (zFar - zNear));
        ortho[15] = 1.0f;
        final float[] stack = matrixStacks[mode];
        multiplyInPlace(stack, topOffset(mode), ortho);
    }

    public void onFrustum(final double left, final double right, final double bottom, final double top,
                          final double zNear, final double zFar) {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        if (right == left || top == bottom || zNear <= 0.0 || zFar <= 0.0 || zNear == zFar) {
            return;
        }
        final float[] frustum = new float[16];
        frustum[0] = (float) ((2.0 * zNear) / (right - left));
        frustum[5] = (float) ((2.0 * zNear) / (top - bottom));
        frustum[8] = (float) ((right + left) / (right - left));
        frustum[9] = (float) ((top + bottom) / (top - bottom));
        frustum[10] = (float) (-(zFar + zNear) / (zFar - zNear));
        frustum[11] = -1.0f;
        frustum[14] = (float) ((-2.0 * zFar * zNear) / (zFar - zNear));
        final float[] stack = matrixStacks[mode];
        multiplyInPlace(stack, topOffset(mode), frustum);
    }

    public void onNewList(final int list, final int mode) {
        displayLists.beginList(list, mode);
    }

    public void onEndList() {
        displayLists.finishList(0, LIST_SIDE_ATTRIB_UNPAIRED);
    }

    public void onDeleteLists(final int list, final int range) {
        displayLists.deleteLists(list, range);
    }

    public void onListBase(final int base) {
        displayLists.setListBase(base);
    }

    /** 未知显示列表的保守全失效入口。 */
    public void onCallList() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_ALL, 0)) {
            return;
        }
        invalidateByListSideEffects(LIST_SIDE_ALL);
    }

    /** 按编译期记录的副作用掩码精确失效；未记录的列表保守执行全失效。 */
    public void onCallList(final int list) {
        if (list == 0) {
            return;
        }
        final Integer recorded = displayLists.recordedEffects(list);
        final int effects = recorded != null ? recorded : LIST_SIDE_ALL;
        if (displayLists.recordAndCheckCompileOnly(effects, 0)) {
            return;
        }
        invalidateByListSideEffects(effects);
    }

    public void onCallLists(final ByteBuffer lists) {
        displayLists.callLists(lists, this::onCallList);
    }

    public void onCallLists(final ShortBuffer lists) {
        displayLists.callLists(lists, this::onCallList);
    }

    public void onCallLists(final IntBuffer lists) {
        displayLists.callLists(lists, this::onCallList);
    }

    private boolean recordMatrixMutationAndCheckCompileOnly() {
        return displayLists.recordAndCheckCompileOnly(LIST_SIDE_MATRICES, 0);
    }

    private void invalidateByListSideEffects(final int effects) {
        if (effects == 0) {
            return;
        }
        final int mask = (effects & LIST_SIDE_ATTRIB_UNPAIRED) != 0 ? LIST_SIDE_ALL : effects;
        if ((mask & LIST_SIDE_ACTIVE_TEXTURE) != 0) {
            activeTextureValid = false;
        }
        if ((mask & LIST_SIDE_TEX2D_BINDING) != 0) {
            texture2dBindingValidMask = 0;
        }
        if ((mask & LIST_SIDE_DRAW_BUFFER) != 0) {
            drawBufferValid = false;
        }
        if ((mask & LIST_SIDE_VIEWPORT) != 0) {
            viewportValid = false;
        }
        if ((mask & LIST_SIDE_MATRIX_MODE) != 0) {
            matrixModeValid = false;
        }
        if ((mask & LIST_SIDE_MATRICES) != 0) {
            for (int mode = 0; mode < MODE_COUNT; mode++) {
                matrixValidMask[mode] = 0L;
            }
        }
        if ((mask & LIST_SIDE_CAPS) != 0) {
            tex2dEnabledValidMask = 0;
            for (int slot = 0; slot < CAP_COUNT; slot++) {
                capValid[slot] = false;
            }
        }
        if ((mask & LIST_SIDE_BLEND_EQ) != 0) {
            blendEquationValidMask = 0;
        }
        if ((mask & LIST_SIDE_BLEND_FUNC) != 0) {
            blendFuncValidMask = 0;
        }
        if ((mask & LIST_SIDE_ALPHA_FUNC) != 0) {
            alphaFuncValid = false;
            alphaRefValid = false;
        }
        if ((mask & LIST_SIDE_COLOR_MASK) != 0) {
            colorMaskValid = false;
        }
        if ((mask & LIST_SIDE_SCISSOR_BOX) != 0) {
            scissorBoxValid = false;
        }
        if ((mask & LIST_SIDE_DEPTH) != 0) {
            depthMaskValid = false;
            depthFuncValid = false;
        }
        if ((mask & LIST_SIDE_STENCIL) != 0) {
            stencilFuncValidMask = 0;
            stencilWriteMaskValid = false;
            stencilOpValidMask = 0;
        }
        if ((mask & LIST_SIDE_POLYGON) != 0) {
            cullFaceModeValid = false;
            frontFaceValid = false;
        }
        if ((mask & LIST_SIDE_TEX_PARAMS) != 0) {
            texLevel0Params.clear();
        }
    }

    public void onPushMatrix() {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        final int depth = matrixDepths[mode];
        if (depth >= MAX_MATRIX_STACK) {
            // 真实 GL 报 GL_STACK_OVERFLOW 且栈不变；簿记保持一致
            return;
        }
        final float[] stack = matrixStacks[mode];
        System.arraycopy(stack, (depth - 1) * 16, stack, depth * 16, 16);
        final boolean topValid = isTopMatrixValid(mode);
        matrixDepths[mode] = depth + 1;
        setTopMatrixValid(mode, topValid);
    }

    public void onPopMatrix() {
        if (recordMatrixMutationAndCheckCompileOnly()) {
            return;
        }
        final int mode = currentMatrixMode();
        if (mode < 0) {
            invalidateAllMatricesIfModeUnknown();
            return;
        }
        if (matrixDepths[mode] > 1) {
            matrixDepths[mode]--;
        }
        // 深度 1 时真实 GL 报 GL_STACK_UNDERFLOW 且栈顶不变，簿记保持一致
    }

    private void invalidateAllMatricesIfModeUnknown() {
        if (!matrixModeValid) {
            for (int m = 0; m < MODE_COUNT; m++) {
                matrixValidMask[m] = 0L;
            }
        }
    }

    private boolean isTopMatrixValid(final int mode) {
        return (matrixValidMask[mode] & (1L << (matrixDepths[mode] - 1))) != 0L;
    }

    private void setTopMatrixValid(final int mode, final boolean valid) {
        final long bit = 1L << (matrixDepths[mode] - 1);
        if (valid) {
            matrixValidMask[mode] |= bit;
        } else {
            matrixValidMask[mode] &= ~bit;
        }
    }


    public void onPushAttrib(final int mask) {
        if (secondarySliceMode) {
            sliceComplexAttrib = true;
        }
        if (displayLists.isCompiling()) {
            displayLists.pushAttrib(mask, LIST_SIDE_ATTRIB_UNPAIRED);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth >= MAX_ATTRIB_STACK) {
            // 真实 GL 报 GL_STACK_OVERFLOW 且栈不变；簿记保持一致（空操作）
            return;
        }
        // 按位快照：pop 时原值恢复，簿记全程不失效
        if ((mask & GL11.GL_VIEWPORT_BIT) != 0 && viewportValid) {
            System.arraycopy(viewport, 0, attribViewportSnaps, attribDepth * 4, 4);
            attribViewportSnapValid[attribDepth] = true;
        } else {
            attribViewportSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0 && scissorBoxValid) {
            System.arraycopy(scissorBox, 0, attribScissorSnaps, attribDepth * 4, 4);
            attribScissorSnapValid[attribDepth] = true;
        } else {
            attribScissorSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0 && matrixModeValid) {
            attribMatrixModeSnaps[attribDepth] = matrixMode;
            attribMatrixModeSnapValid[attribDepth] = true;
        } else {
            attribMatrixModeSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            if (activeTextureValid) {
                attribActiveTexSnaps[attribDepth] = activeTexture;
                attribActiveTexSnapValid[attribDepth] = true;
            } else {
                attribActiveTexSnapValid[attribDepth] = false;
            }
            System.arraycopy(texture2dBinding, 0, attribTex2dBindingSnaps[attribDepth], 0, MAX_TEXTURE_UNITS);
            attribTex2dBindingValidMaskSnaps[attribDepth] = texture2dBindingValidMask;
        } else {
            attribActiveTexSnapValid[attribDepth] = false;
            attribTex2dBindingValidMaskSnaps[attribDepth] = 0;
        }
        if ((mask & CAP_PUSH_MASKS[0]) != 0) {
            attribTex2dEnabledSnaps[attribDepth] = tex2dEnabledMask;
            attribTex2dEnabledValidSnaps[attribDepth] = tex2dEnabledValidMask;
        } else {
            attribTex2dEnabledValidSnaps[attribDepth] = 0;
        }
        int capSet = 0;
        for (int cap = 1; cap < CAP_COUNT; cap++) {
            if ((mask & CAP_PUSH_MASKS[cap]) != 0 && capValid[cap]) {
                attribCapSnaps[attribDepth][cap] = capEnabled[cap];
                capSet |= 1 << cap;
            }
        }
        attribCapSnapSet[attribDepth] = capSet;
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            if (drawBufferValid) {
                attribDrawBufferSnaps[attribDepth] = drawBuffer;
                attribDrawBufferSnapValid[attribDepth] = true;
            } else {
                attribDrawBufferSnapValid[attribDepth] = false;
            }
            attribBlendSrcRgbSnaps[attribDepth] = blendSrcRgb;
            attribBlendDstRgbSnaps[attribDepth] = blendDstRgb;
            attribBlendSrcAlphaSnaps[attribDepth] = blendSrcAlpha;
            attribBlendDstAlphaSnaps[attribDepth] = blendDstAlpha;
            attribBlendFuncValidMaskSnaps[attribDepth] = blendFuncValidMask;
            attribBlendEqRgbSnaps[attribDepth] = blendEquationRgb;
            attribBlendEqAlphaSnaps[attribDepth] = blendEquationAlpha;
            attribBlendEqValidMaskSnaps[attribDepth] = blendEquationValidMask;
            if (alphaFuncValid && alphaRefValid) {
                attribAlphaFuncSnaps[attribDepth] = alphaFunc;
                attribAlphaRefSnaps[attribDepth] = alphaRef;
                attribAlphaSnapValid[attribDepth] = true;
            } else {
                attribAlphaSnapValid[attribDepth] = false;
            }
            if (colorMaskValid) {
                attribColorMaskSnaps[attribDepth] = colorMaskBits;
                attribColorMaskSnapValid[attribDepth] = true;
            } else {
                attribColorMaskSnapValid[attribDepth] = false;
            }
        } else {
            attribDrawBufferSnapValid[attribDepth] = false;
            attribBlendFuncValidMaskSnaps[attribDepth] = 0;
            attribBlendEqValidMaskSnaps[attribDepth] = 0;
            attribAlphaSnapValid[attribDepth] = false;
            attribColorMaskSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0) {
            if (depthMaskValid) {
                attribDepthMaskSnaps[attribDepth] = depthMask;
                attribDepthMaskSnapValid[attribDepth] = true;
            } else {
                attribDepthMaskSnapValid[attribDepth] = false;
            }
            if (depthFuncValid) {
                attribDepthFuncSnaps[attribDepth] = depthFunc;
                attribDepthFuncSnapValid[attribDepth] = true;
            } else {
                attribDepthFuncSnapValid[attribDepth] = false;
            }
        } else {
            attribDepthMaskSnapValid[attribDepth] = false;
            attribDepthFuncSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            attribStencilFuncSnaps[attribDepth] = stencilFunc;
            attribStencilRefSnaps[attribDepth] = stencilRef;
            attribStencilValMaskSnaps[attribDepth] = stencilValueMask;
            attribStencilFuncValidSnaps[attribDepth] = stencilFuncValidMask;
            if (stencilWriteMaskValid) {
                attribStencilWriteMaskSnaps[attribDepth] = stencilWriteMask;
                attribStencilWriteValidSnaps[attribDepth] = true;
            } else {
                attribStencilWriteValidSnaps[attribDepth] = false;
            }
            attribStencilFailSnaps[attribDepth] = stencilFail;
            attribStencilZfailSnaps[attribDepth] = stencilPassDepthFail;
            attribStencilZpassSnaps[attribDepth] = stencilPassDepthPass;
            attribStencilOpValidSnaps[attribDepth] = stencilOpValidMask;
        } else {
            attribStencilFuncValidSnaps[attribDepth] = 0;
            attribStencilWriteValidSnaps[attribDepth] = false;
            attribStencilOpValidSnaps[attribDepth] = 0;
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            if (cullFaceModeValid) {
                attribCullFaceSnaps[attribDepth] = cullFaceMode;
                attribCullFaceSnapValid[attribDepth] = true;
            } else {
                attribCullFaceSnapValid[attribDepth] = false;
            }
            if (frontFaceValid) {
                attribFrontFaceSnaps[attribDepth] = frontFace;
                attribFrontFaceSnapValid[attribDepth] = true;
            } else {
                attribFrontFaceSnapValid[attribDepth] = false;
            }
        } else {
            attribCullFaceSnapValid[attribDepth] = false;
            attribFrontFaceSnapValid[attribDepth] = false;
        }
        attribMasks[attribDepth++] = mask;
    }

    public void onPopAttrib() {
        if (secondarySliceMode) {
            sliceComplexAttrib = true;
        }
        if (displayLists.isCompiling()) {
            displayLists.popAttrib(LIST_SIDE_ATTRIB_UNPAIRED);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth == 0) {
            // GL 栈下溢是不改变状态的空操作，簿记同样保持不变。
            warnUnpairedPopOnce();
            return;
        }
        final int mask = attribMasks[--attribDepth];
        if ((mask & GL11.GL_VIEWPORT_BIT) != 0) {
            if (attribViewportSnapValid[attribDepth]) {
                System.arraycopy(attribViewportSnaps, attribDepth * 4, viewport, 0, 4);
                viewportValid = true;
            } else {
                viewportValid = false;
            }
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            if (attribScissorSnapValid[attribDepth]) {
                System.arraycopy(attribScissorSnaps, attribDepth * 4, scissorBox, 0, 4);
                scissorBoxValid = true;
            } else {
                scissorBoxValid = false;
            }
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            if (attribMatrixModeSnapValid[attribDepth]) {
                matrixMode = attribMatrixModeSnaps[attribDepth];
                matrixModeValid = true;
            } else {
                matrixModeValid = false;
            }
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            if (attribActiveTexSnapValid[attribDepth]) {
                activeTexture = attribActiveTexSnaps[attribDepth];
                activeTextureValid = true;
            } else {
                activeTextureValid = false;
            }
            System.arraycopy(attribTex2dBindingSnaps[attribDepth], 0, texture2dBinding, 0, MAX_TEXTURE_UNITS);
            texture2dBindingValidMask = attribTex2dBindingValidMaskSnaps[attribDepth];
        }
        if ((mask & CAP_PUSH_MASKS[0]) != 0) {
            tex2dEnabledMask = attribTex2dEnabledSnaps[attribDepth];
            tex2dEnabledValidMask = attribTex2dEnabledValidSnaps[attribDepth];
        }
        for (int cap = 1; cap < CAP_COUNT; cap++) {
            if ((mask & CAP_PUSH_MASKS[cap]) != 0) {
                if ((attribCapSnapSet[attribDepth] & (1 << cap)) != 0) {
                    capEnabled[cap] = attribCapSnaps[attribDepth][cap];
                    capValid[cap] = true;
                } else {
                    capValid[cap] = false;
                }
            }
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            if (attribDrawBufferSnapValid[attribDepth]) {
                drawBuffer = attribDrawBufferSnaps[attribDepth];
                drawBufferValid = true;
            } else {
                drawBufferValid = false;
            }
            blendSrcRgb = attribBlendSrcRgbSnaps[attribDepth];
            blendDstRgb = attribBlendDstRgbSnaps[attribDepth];
            blendSrcAlpha = attribBlendSrcAlphaSnaps[attribDepth];
            blendDstAlpha = attribBlendDstAlphaSnaps[attribDepth];
            blendFuncValidMask = attribBlendFuncValidMaskSnaps[attribDepth];
            blendEquationRgb = attribBlendEqRgbSnaps[attribDepth];
            blendEquationAlpha = attribBlendEqAlphaSnaps[attribDepth];
            blendEquationValidMask = attribBlendEqValidMaskSnaps[attribDepth];
            if (attribAlphaSnapValid[attribDepth]) {
                alphaFunc = attribAlphaFuncSnaps[attribDepth];
                alphaRef = attribAlphaRefSnaps[attribDepth];
                alphaFuncValid = true;
                alphaRefValid = true;
            } else {
                alphaFuncValid = false;
                alphaRefValid = false;
            }
            if (attribColorMaskSnapValid[attribDepth]) {
                colorMaskBits = attribColorMaskSnaps[attribDepth];
                colorMaskValid = true;
            } else {
                colorMaskValid = false;
            }
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0) {
            if (attribDepthMaskSnapValid[attribDepth]) {
                depthMask = attribDepthMaskSnaps[attribDepth];
                depthMaskValid = true;
            } else {
                depthMaskValid = false;
            }
            if (attribDepthFuncSnapValid[attribDepth]) {
                depthFunc = attribDepthFuncSnaps[attribDepth];
                depthFuncValid = true;
            } else {
                depthFuncValid = false;
            }
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            stencilFunc = attribStencilFuncSnaps[attribDepth];
            stencilRef = attribStencilRefSnaps[attribDepth];
            stencilValueMask = attribStencilValMaskSnaps[attribDepth];
            stencilFuncValidMask = attribStencilFuncValidSnaps[attribDepth];
            if (attribStencilWriteValidSnaps[attribDepth]) {
                stencilWriteMask = attribStencilWriteMaskSnaps[attribDepth];
                stencilWriteMaskValid = true;
            } else {
                stencilWriteMaskValid = false;
            }
            stencilFail = attribStencilFailSnaps[attribDepth];
            stencilPassDepthFail = attribStencilZfailSnaps[attribDepth];
            stencilPassDepthPass = attribStencilZpassSnaps[attribDepth];
            stencilOpValidMask = attribStencilOpValidSnaps[attribDepth];
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            if (attribCullFaceSnapValid[attribDepth]) {
                cullFaceMode = attribCullFaceSnaps[attribDepth];
                cullFaceModeValid = true;
            } else {
                cullFaceModeValid = false;
            }
            if (attribFrontFaceSnapValid[attribDepth]) {
                frontFace = attribFrontFaceSnaps[attribDepth];
                frontFaceValid = true;
            } else {
                frontFaceValid = false;
            }
        }
    }

    /** glPushClientAttrib 簿记：仅 CLIENT_VERTEX_ARRAY_BIT 覆盖的 ARRAY_BUFFER 绑定。 */
    public void onPushClientAttrib(final int mask) {
        if (secondarySliceMode) {
            sliceComplexAttrib = true;
        }
        if (clientDepth >= MAX_ATTRIB_STACK) {
            // 真实 GL 报 GL_STACK_OVERFLOW 且栈不变；簿记保持一致（空操作）
            return;
        }
        if ((mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0 && arrayBufferBindingValid) {
            clientArrayBufSnaps[clientDepth] = arrayBufferBinding;
            clientArraySnapValid[clientDepth] = true;
        } else {
            clientArraySnapValid[clientDepth] = false;
        }
        clientMasks[clientDepth++] = mask;
    }

    public void onPopClientAttrib() {
        if (secondarySliceMode) {
            sliceComplexAttrib = true;
        }
        if (clientDepth == 0) {
            // 与 server 栈同理：真实 GL 下溢为空操作，簿记保持不变
            if (!unpairedClientPopWarned) {
                unpairedClientPopWarned = true;
                LOGGER.warn("[SSOptimizer] GL client attrib 栈下溢（无配对 push 的 pop），"
                        + "按 GL 规范为空操作，簿记保持不变");
            }
            return;
        }
        final int mask = clientMasks[--clientDepth];
        if ((mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            if (clientArraySnapValid[clientDepth]) {
                arrayBufferBinding = clientArrayBufSnaps[clientDepth];
                arrayBufferBindingValid = true;
            } else {
                arrayBufferBindingValid = false;
            }
        }
    }

    /** 显示模式/全屏切换重建上下文后：全部状态回到全新上下文默认值。 */
    public void onContextRecreated() {
        secondarySliceMode = false;
        currentProgram = 0;
        activeTexture = GL13.GL_TEXTURE0;
        activeTextureValid = true;
        drawBuffer = GL11.GL_BACK;
        drawBufferValid = true;
        viewportValid = false;
        scissorBoxValid = false;
        java.util.Arrays.fill(texture2dBinding, 0);
        texture2dBindingValidMask = -1;
        matrixMode = GL11.GL_MODELVIEW;
        matrixModeValid = true;
        for (int mode = 0; mode < MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            matrixValidMask[mode] = 1L;
            identity(matrixStacks[mode], 0);
        }
        attribDepth = 0;
        java.util.Arrays.fill(capEnabled, false);
        java.util.Arrays.fill(capValid, true);
        tex2dEnabledMask = 0;
        tex2dEnabledValidMask = -1;
        blendSrcRgb = GL11.GL_ONE;
        blendDstRgb = GL11.GL_ZERO;
        blendSrcAlpha = GL11.GL_ONE;
        blendDstAlpha = GL11.GL_ZERO;
        blendFuncValidMask = BLEND_FUNC_ALL_VALID;
        blendEquationRgb = GL14.GL_FUNC_ADD;
        blendEquationAlpha = GL14.GL_FUNC_ADD;
        blendEquationValidMask = BLEND_EQ_ALL_VALID;
        alphaFunc = GL11.GL_ALWAYS;
        alphaRef = 0.0f;
        alphaFuncValid = true;
        alphaRefValid = true;
        colorMaskBits = 0xF;
        colorMaskValid = true;
        depthMask = true;
        depthMaskValid = true;
        depthFunc = GL11.GL_LESS;
        depthFuncValid = true;
        stencilFunc = GL11.GL_ALWAYS;
        stencilRef = 0;
        stencilValueMask = ~0;
        stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilWriteMask = ~0;
        stencilWriteMaskValid = true;
        stencilFail = GL11.GL_KEEP;
        stencilPassDepthFail = GL11.GL_KEEP;
        stencilPassDepthPass = GL11.GL_KEEP;
        stencilOpValidMask = STENCIL_OP_ALL_VALID;
        cullFaceMode = GL11.GL_BACK;
        cullFaceModeValid = true;
        frontFace = GL11.GL_CCW;
        frontFaceValid = true;
        arrayBufferBinding = 0;
        arrayBufferBindingValid = true;
        elementArrayBufferBinding = 0;
        elementArrayBufferBindingValid = true;
        vertexArrayBinding = 0;
        vertexArrayBindingValid = true;
        drawFramebufferBinding = 0;
        drawFramebufferBindingValid = true;
        readFramebufferBinding = 0;
        readFramebufferBindingValid = true;
        clientDepth = 0;
        programNames.clear();
        pendingDeletePrograms.clear();
        clearTextureNames();
        texLevel0Params.clear();
        capsCache.clear();
        displayLists.reset(MAX_ATTRIB_STACK);
    }


    /** 单值 glGetInteger 仿真；未跟踪或失效返回 null。 */
    public Integer getInteger(final int pname) {
        switch (pname) {
            case GL20.GL_CURRENT_PROGRAM:
                return currentProgram;
            case GL13.GL_ACTIVE_TEXTURE:
                return activeTextureValid ? activeTexture : null;
            case GL11.GL_DRAW_BUFFER:
                return drawBufferValid ? drawBuffer : null;
            case GL11.GL_TEXTURE_BINDING_2D: {
                if (!activeTextureValid) {
                    return null;
                }
                final int unit = activeTexture - GL13.GL_TEXTURE0;
                if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texture2dBindingValidMask & (1 << unit)) == 0) {
                    return null;
                }
                return texture2dBinding[unit];
            }
            case GL11.GL_MATRIX_MODE:
                return matrixModeValid ? matrixMode : null;
            case GL11.GL_VIEWPORT:
                return viewportValid ? viewport[0] : null;
            case GL11.GL_SCISSOR_BOX:
                return scissorBoxValid ? scissorBox[0] : null;
            case GL11.GL_BLEND_SRC:
            case GL14.GL_BLEND_SRC_RGB:
                return (blendFuncValidMask & BLEND_SRC_RGB_VALID) != 0 ? blendSrcRgb : null;
            case GL11.GL_BLEND_DST:
            case GL14.GL_BLEND_DST_RGB:
                return (blendFuncValidMask & BLEND_DST_RGB_VALID) != 0 ? blendDstRgb : null;
            case GL14.GL_BLEND_SRC_ALPHA:
                return (blendFuncValidMask & BLEND_SRC_ALPHA_VALID) != 0 ? blendSrcAlpha : null;
            case GL14.GL_BLEND_DST_ALPHA:
                return (blendFuncValidMask & BLEND_DST_ALPHA_VALID) != 0 ? blendDstAlpha : null;
            case GL14.GL_BLEND_EQUATION:
                return (blendEquationValidMask & BLEND_EQ_RGB_VALID) != 0 ? blendEquationRgb : null;
            case GL20.GL_BLEND_EQUATION_ALPHA:
                return (blendEquationValidMask & BLEND_EQ_ALPHA_VALID) != 0 ? blendEquationAlpha : null;
            case GL11.GL_ALPHA_TEST_FUNC:
                return alphaFuncValid ? alphaFunc : null;
            case GL11.GL_DEPTH_WRITEMASK:
                return depthMaskValid ? (depthMask ? 1 : 0) : null;
            case GL11.GL_DEPTH_FUNC:
                return depthFuncValid ? depthFunc : null;
            case GL11.GL_STENCIL_FUNC:
                return (stencilFuncValidMask & STENCIL_FUNC_VALID) != 0 ? stencilFunc : null;
            case GL11.GL_STENCIL_REF:
                return (stencilFuncValidMask & STENCIL_REF_VALID) != 0 ? stencilRef : null;
            case GL11.GL_STENCIL_VALUE_MASK:
                return (stencilFuncValidMask & STENCIL_VALUE_MASK_VALID) != 0 ? stencilValueMask : null;
            case GL11.GL_STENCIL_WRITEMASK:
                return stencilWriteMaskValid ? stencilWriteMask : null;
            case GL11.GL_STENCIL_FAIL:
                return (stencilOpValidMask & STENCIL_FAIL_VALID) != 0 ? stencilFail : null;
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL:
                return (stencilOpValidMask & STENCIL_PASS_DEPTH_FAIL_VALID) != 0 ? stencilPassDepthFail : null;
            case GL11.GL_STENCIL_PASS_DEPTH_PASS:
                return (stencilOpValidMask & STENCIL_PASS_DEPTH_PASS_VALID) != 0 ? stencilPassDepthPass : null;
            case GL11.GL_CULL_FACE_MODE:
                return cullFaceModeValid ? cullFaceMode : null;
            case GL11.GL_FRONT_FACE:
                return frontFaceValid ? frontFace : null;
            case GL15.GL_ARRAY_BUFFER_BINDING:
                return arrayBufferBindingValid ? arrayBufferBinding : null;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING:
                return elementArrayBufferBindingValid ? elementArrayBufferBinding : null;
            case GL30.GL_VERTEX_ARRAY_BINDING:
                return vertexArrayBindingValid ? vertexArrayBinding : null;
            case GL30.GL_DRAW_FRAMEBUFFER_BINDING:
                return drawFramebufferBindingValid ? drawFramebufferBinding : null;
            case GL30.GL_READ_FRAMEBUFFER_BINDING:
                return readFramebufferBindingValid ? readFramebufferBinding : null;
            default:
                return null;
        }
    }

    public Boolean getBoolean(final int pname) {
        if (pname == GL11.GL_DEPTH_WRITEMASK) {
            return depthMaskValid ? depthMask : null;
        }
        if (pname == GL11.GL_TEXTURE_2D) {
            if (!activeTextureValid) {
                return null;
            }
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (tex2dEnabledValidMask & (1 << unit)) == 0) {
                return null;
            }
            return (tex2dEnabledMask & (1 << unit)) != 0;
        }
        final int slot = capSlot(pname);
        if (slot < 0 || !capValid[slot]) {
            return null;
        }
        return capEnabled[slot];
    }

    /** glGetBoolean(pname, ByteBuffer) 仿真：支持 4 值 GL_COLOR_WRITEMASK 以及已跟踪单值布尔状态。 */
    public boolean getBoolean(final int pname, final ByteBuffer params) {
        if (pname == GL11.GL_COLOR_WRITEMASK) {
            if (!colorMaskValid || params.remaining() < 4) {
                return false;
            }
            final int pos = params.position();
            params.put(pos, (byte) ((colorMaskBits & 1) != 0 ? 1 : 0));
            params.put(pos + 1, (byte) ((colorMaskBits & 2) != 0 ? 1 : 0));
            params.put(pos + 2, (byte) ((colorMaskBits & 4) != 0 ? 1 : 0));
            params.put(pos + 3, (byte) ((colorMaskBits & 8) != 0 ? 1 : 0));
            return true;
        }
        if (params.remaining() < 1) {
            return false;
        }
        final Boolean single = getBoolean(pname);
        if (single == null) {
            return false;
        }
        params.put(params.position(), (byte) (single ? 1 : 0));
        return true;
    }

    /** glGetInteger(pname, IntBuffer) 仿真：支持 4 值状态与所有已跟踪单值枚举，不推进 position。 */
    public boolean getInteger(final int pname, final IntBuffer params) {
        if (pname == GL11.GL_VIEWPORT) {
            if (!viewportValid || params.remaining() < 4) {
                return false;
            }
            params.put(params.position(), viewport, 0, 4);
            return true;
        }
        if (pname == GL11.GL_SCISSOR_BOX) {
            if (!scissorBoxValid || params.remaining() < 4) {
                return false;
            }
            params.put(params.position(), scissorBox, 0, 4);
            return true;
        }
        if (pname == GL11.GL_COLOR_WRITEMASK) {
            if (!colorMaskValid || params.remaining() < 4) {
                return false;
            }
            final int pos = params.position();
            params.put(pos, (colorMaskBits & 1) != 0 ? 1 : 0);
            params.put(pos + 1, (colorMaskBits & 2) != 0 ? 1 : 0);
            params.put(pos + 2, (colorMaskBits & 4) != 0 ? 1 : 0);
            params.put(pos + 3, (colorMaskBits & 8) != 0 ? 1 : 0);
            return true;
        }
        if (params.remaining() < 1) {
            return false;
        }
        final Integer single = getInteger(pname);
        if (single == null) {
            return false;
        }
        params.put(params.position(), single);
        return true;
    }


    public void adoptBoolean(final int pname, final boolean value) {
        if (pname == GL11.GL_DEPTH_WRITEMASK) {
            depthMask = value;
            depthMaskValid = true;
            return;
        }
        if (pname == GL11.GL_TEXTURE_2D) {
            setActiveTex2dEnabled(value);
            return;
        }
        final int slot = capSlot(pname);
        if (slot >= 0) {
            capEnabled[slot] = value;
            capValid[slot] = true;
        }
    }

    public void adoptColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        colorMaskBits = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        colorMaskValid = true;
    }

    public void adoptScissorBox(final int x, final int y, final int width, final int height) {
        scissorBox[0] = x;
        scissorBox[1] = y;
        scissorBox[2] = width;
        scissorBox[3] = height;
        scissorBoxValid = true;
    }

    public void adoptInteger(final int pname, final int value) {
        switch (pname) {
            case GL13.GL_ACTIVE_TEXTURE:
                activeTexture = value;
                activeTextureValid = true;
                break;
            case GL11.GL_DRAW_BUFFER:
                drawBuffer = value;
                drawBufferValid = true;
                break;
            case GL11.GL_TEXTURE_BINDING_2D:
                if (activeTextureValid) {
                    final int unit = activeTexture - GL13.GL_TEXTURE0;
                    if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                        texture2dBinding[unit] = value;
                        texture2dBindingValidMask |= (1 << unit);
                    }
                }
                break;
            case GL11.GL_MATRIX_MODE:
                matrixMode = value;
                matrixModeValid = true;
                break;
            case GL11.GL_BLEND_SRC:
            case GL14.GL_BLEND_SRC_RGB:
                blendSrcRgb = value;
                blendFuncValidMask |= BLEND_SRC_RGB_VALID;
                break;
            case GL11.GL_BLEND_DST:
            case GL14.GL_BLEND_DST_RGB:
                blendDstRgb = value;
                blendFuncValidMask |= BLEND_DST_RGB_VALID;
                break;
            case GL14.GL_BLEND_SRC_ALPHA:
                blendSrcAlpha = value;
                blendFuncValidMask |= BLEND_SRC_ALPHA_VALID;
                break;
            case GL14.GL_BLEND_DST_ALPHA:
                blendDstAlpha = value;
                blendFuncValidMask |= BLEND_DST_ALPHA_VALID;
                break;
            case GL14.GL_BLEND_EQUATION:
                blendEquationRgb = value;
                blendEquationValidMask |= BLEND_EQ_RGB_VALID;
                break;
            case GL20.GL_BLEND_EQUATION_ALPHA:
                blendEquationAlpha = value;
                blendEquationValidMask |= BLEND_EQ_ALPHA_VALID;
                break;
            case GL11.GL_ALPHA_TEST_FUNC:
                alphaFunc = value;
                alphaFuncValid = true;
                break;
            case GL11.GL_DEPTH_WRITEMASK:
                depthMask = value != 0;
                depthMaskValid = true;
                break;
            case GL11.GL_DEPTH_FUNC:
                depthFunc = value;
                depthFuncValid = true;
                break;
            case GL11.GL_STENCIL_FUNC:
                stencilFunc = value;
                stencilFuncValidMask |= STENCIL_FUNC_VALID;
                break;
            case GL11.GL_STENCIL_REF:
                stencilRef = value;
                stencilFuncValidMask |= STENCIL_REF_VALID;
                break;
            case GL11.GL_STENCIL_VALUE_MASK:
                stencilValueMask = value;
                stencilFuncValidMask |= STENCIL_VALUE_MASK_VALID;
                break;
            case GL11.GL_STENCIL_WRITEMASK:
                stencilWriteMask = value;
                stencilWriteMaskValid = true;
                break;
            case GL11.GL_STENCIL_FAIL:
                stencilFail = value;
                stencilOpValidMask |= STENCIL_FAIL_VALID;
                break;
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL:
                stencilPassDepthFail = value;
                stencilOpValidMask |= STENCIL_PASS_DEPTH_FAIL_VALID;
                break;
            case GL11.GL_STENCIL_PASS_DEPTH_PASS:
                stencilPassDepthPass = value;
                stencilOpValidMask |= STENCIL_PASS_DEPTH_PASS_VALID;
                break;
            case GL11.GL_CULL_FACE_MODE:
                cullFaceMode = value;
                cullFaceModeValid = true;
                break;
            case GL11.GL_FRONT_FACE:
                frontFace = value;
                frontFaceValid = true;
                break;
            case GL15.GL_ARRAY_BUFFER_BINDING:
                arrayBufferBinding = value;
                arrayBufferBindingValid = true;
                break;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING:
                elementArrayBufferBinding = value;
                elementArrayBufferBindingValid = true;
                break;
            case GL30.GL_VERTEX_ARRAY_BINDING:
                vertexArrayBinding = value;
                vertexArrayBindingValid = true;
                break;
            case GL30.GL_DRAW_FRAMEBUFFER_BINDING:
                drawFramebufferBinding = value;
                drawFramebufferBindingValid = true;
                break;
            case GL30.GL_READ_FRAMEBUFFER_BINDING:
                readFramebufferBinding = value;
                readFramebufferBindingValid = true;
                break;
            default:
                break;
        }
    }

    /** 并行舰船录制段拼接完成后（复杂 attrib 栈或无增量信息时的保守回退），仅使易变状态失效，保留视口、矩阵栈与对象名簿记。 */
    public void invalidateAfterParallelRender() {
        activeTextureValid = false;
        texture2dBindingValidMask = 0;
        tex2dEnabledValidMask = 0;
        for (int slot = 1; slot < CAP_COUNT; slot++) {
            capValid[slot] = false;
        }
        blendFuncValidMask = 0;
        blendEquationValidMask = 0;
        alphaFuncValid = false;
        alphaRefValid = false;
        colorMaskValid = false;
        scissorBoxValid = false;
        depthMaskValid = false;
        depthFuncValid = false;
        stencilFuncValidMask = 0;
        stencilWriteMaskValid = false;
        stencilOpValidMask = 0;
        cullFaceModeValid = false;
        frontFaceValid = false;
    }

    /** 软件列表原始字节重放后使易变状态失效；若列表包含矩阵或矩阵模式指令，同步使矩阵栈与矩阵模式失效。 */
    public void invalidateAfterRetainedListReplay(final boolean mutatesMatrices) {
        invalidateAfterParallelRender();
        if (mutatesMatrices) {
            matrixModeValid = false;
            for (int mode = 0; mode < MODE_COUNT; mode++) {
                matrixValidMask[mode] = 0L;
            }
        }
    }

    /** 复位次级切片独占上下文的矩阵/属性栈深度与易变状态，开启增量追踪。 */
    public void resetForSecondarySlice() {
        secondarySliceMode = true;
        sliceTouchedMask = 0;
        sliceCapTouchedMask = 0;
        sliceComplexAttrib = false;
        sliceTouchedEntryTex2dBinding = false;
        sliceEntryTex2dBinding = 0;
        sliceTouchedEntryTex2dEnabled = false;
        sliceEntryTex2dEnabled = false;
        sliceExplicitTex2dBindingMask = 0;
        sliceExplicitTex2dEnabledMask = 0;
        sliceUnknownTex2dBinding = false;
        sliceUnknownTex2dEnabled = false;
        matrixMode = GL11.GL_MODELVIEW;
        matrixModeValid = true;
        for (int mode = 0; mode < MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            matrixValidMask[mode] = 0L;
        }
        attribDepth = 0;
        clientDepth = 0;
        arrayBufferBinding = 0;
        arrayBufferBindingValid = false;
        elementArrayBufferBinding = 0;
        elementArrayBufferBindingValid = false;
        vertexArrayBinding = 0;
        vertexArrayBindingValid = false;
        drawFramebufferBinding = 0;
        drawFramebufferBindingValid = false;
        readFramebufferBinding = 0;
        readFramebufferBindingValid = false;
        invalidateAfterParallelRender();
    }

    /** 将次级切片录制期间产生的状态变更导出至复用容器，在工作线程结束切片前调用。 */
    public void exportSecondarySliceDelta(final SliceStateDelta out) {
        out.touchedMask = sliceTouchedMask;
        out.capTouchedMask = sliceCapTouchedMask;
        out.complexAttrib = sliceComplexAttrib;
        out.touchedEntryTex2dBinding = sliceTouchedEntryTex2dBinding;
        out.entryTex2dBinding = sliceEntryTex2dBinding;
        out.touchedEntryTex2dEnabled = sliceTouchedEntryTex2dEnabled;
        out.entryTex2dEnabled = sliceEntryTex2dEnabled;
        out.explicitTex2dBindingMask = sliceExplicitTex2dBindingMask;
        out.explicitTex2dEnabledMask = sliceExplicitTex2dEnabledMask;
        out.unknownTex2dBinding = sliceUnknownTex2dBinding;
        out.unknownTex2dEnabled = sliceUnknownTex2dEnabled;
        if (sliceExplicitTex2dBindingMask != 0) {
            System.arraycopy(texture2dBinding, 0, out.texture2dBinding, 0, MAX_TEXTURE_UNITS);
            out.texture2dBindingValidMask = texture2dBindingValidMask;
        }
        if (sliceExplicitTex2dEnabledMask != 0) {
            out.tex2dEnabledMask = tex2dEnabledMask;
            out.tex2dEnabledValidMask = tex2dEnabledValidMask;
        }
        out.currentProgram = currentProgram;
        out.activeTexture = activeTexture;
        out.activeTextureValid = activeTextureValid;
        out.drawBuffer = drawBuffer;
        out.drawBufferValid = drawBufferValid;
        if ((sliceTouchedMask & SLICE_TOUCH_VIEWPORT) != 0) {
            System.arraycopy(viewport, 0, out.viewport, 0, 4);
            out.viewportValid = viewportValid;
        }
        if ((sliceTouchedMask & SLICE_TOUCH_SCISSOR_BOX) != 0) {
            System.arraycopy(scissorBox, 0, out.scissorBox, 0, 4);
            out.scissorBoxValid = scissorBoxValid;
        }
        if (sliceCapTouchedMask != 0) {
            for (int slot = 1; slot < CAP_COUNT; slot++) {
                if ((sliceCapTouchedMask & (1 << slot)) != 0) {
                    out.capEnabled[slot] = capEnabled[slot];
                    out.capValid[slot] = capValid[slot];
                }
            }
        }
        out.blendSrcRgb = blendSrcRgb;
        out.blendDstRgb = blendDstRgb;
        out.blendSrcAlpha = blendSrcAlpha;
        out.blendDstAlpha = blendDstAlpha;
        out.blendFuncValidMask = blendFuncValidMask;
        out.blendEquationRgb = blendEquationRgb;
        out.blendEquationAlpha = blendEquationAlpha;
        out.blendEquationValidMask = blendEquationValidMask;
        out.alphaFunc = alphaFunc;
        out.alphaFuncValid = alphaFuncValid;
        out.alphaRef = alphaRef;
        out.alphaRefValid = alphaRefValid;
        out.colorMaskBits = colorMaskBits;
        out.colorMaskValid = colorMaskValid;
        out.depthMask = depthMask;
        out.depthMaskValid = depthMaskValid;
        out.depthFunc = depthFunc;
        out.depthFuncValid = depthFuncValid;
        out.stencilFunc = stencilFunc;
        out.stencilRef = stencilRef;
        out.stencilValueMask = stencilValueMask;
        out.stencilFuncValidMask = stencilFuncValidMask;
        out.stencilWriteMask = stencilWriteMask;
        out.stencilWriteMaskValid = stencilWriteMaskValid;
        out.stencilFail = stencilFail;
        out.stencilPassDepthFail = stencilPassDepthFail;
        out.stencilPassDepthPass = stencilPassDepthPass;
        out.stencilOpValidMask = stencilOpValidMask;
        out.cullFaceMode = cullFaceMode;
        out.cullFaceModeValid = cullFaceModeValid;
        out.frontFace = frontFace;
        out.frontFaceValid = frontFaceValid;
        out.arrayBufferBinding = arrayBufferBinding;
        out.arrayBufferBindingValid = arrayBufferBindingValid;
        out.elementArrayBufferBinding = elementArrayBufferBinding;
        out.elementArrayBufferBindingValid = elementArrayBufferBindingValid;
        out.vertexArrayBinding = vertexArrayBinding;
        out.vertexArrayBindingValid = vertexArrayBindingValid;
        out.drawFramebufferBinding = drawFramebufferBinding;
        out.drawFramebufferBindingValid = drawFramebufferBindingValid;
        out.readFramebufferBinding = readFramebufferBinding;
        out.readFramebufferBindingValid = readFramebufferBindingValid;
    }

    /** 按提交顺序将并行切片的状态变更精确合入主录制线程，避免无差别全量失效导致后续查询阻塞。 */
    public void applySecondarySliceDelta(final SliceStateDelta delta) {
        final int touched = delta.touchedMask;
        if ((touched & SLICE_TOUCH_PROGRAM) != 0) {
            currentProgram = delta.currentProgram;
        }
        if ((touched & SLICE_TOUCH_VAO) != 0) {
            final boolean vaoChanged = !vertexArrayBindingValid || !delta.vertexArrayBindingValid
                    || vertexArrayBinding != delta.vertexArrayBinding;
            vertexArrayBinding = delta.vertexArrayBinding;
            vertexArrayBindingValid = delta.vertexArrayBindingValid;
            if (vaoChanged && (touched & SLICE_TOUCH_ELEMENT_BUFFER) == 0) {
                elementArrayBufferBindingValid = false;
            }
        }
        if ((touched & SLICE_TOUCH_DRAW_FBO) != 0) {
            final boolean drawFboChanged = !drawFramebufferBindingValid || !delta.drawFramebufferBindingValid
                    || drawFramebufferBinding != delta.drawFramebufferBinding;
            drawFramebufferBinding = delta.drawFramebufferBinding;
            drawFramebufferBindingValid = delta.drawFramebufferBindingValid;
            if (drawFboChanged && (touched & SLICE_TOUCH_DRAW_BUFFER) == 0) {
                drawBufferValid = false;
            }
        }
        if ((touched & SLICE_TOUCH_READ_FBO) != 0) {
            readFramebufferBinding = delta.readFramebufferBinding;
            readFramebufferBindingValid = delta.readFramebufferBindingValid;
        }
        if ((touched & SLICE_TOUCH_ELEMENT_BUFFER) != 0) {
            elementArrayBufferBinding = delta.elementArrayBufferBinding;
            elementArrayBufferBindingValid = delta.elementArrayBufferBindingValid;
        }
        if (delta.complexAttrib) {
            invalidateAfterParallelRender();
            drawBufferValid = false;
            if ((touched & SLICE_TOUCH_VIEWPORT) != 0) {
                viewportValid = false;
            }
            arrayBufferBindingValid = false;
            return;
        }
        if ((touched & SLICE_TOUCH_ARRAY_BUFFER) != 0) {
            arrayBufferBinding = delta.arrayBufferBinding;
            arrayBufferBindingValid = delta.arrayBufferBindingValid;
        }
        // 1) 切片在首次显式 glActiveTexture 之前，所有 TEXTURE_2D 绑定与启用均作用于进入切片时的当前纹理单元
        if (delta.touchedEntryTex2dBinding) {
            if (delta.entryTex2dBinding != 0) {
                addTextureName(delta.entryTex2dBinding);
            }
            if (activeTextureValid) {
                final int unit = activeTexture - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                    texture2dBinding[unit] = delta.entryTex2dBinding;
                    texture2dBindingValidMask |= (1 << unit);
                } else {
                    texture2dBindingValidMask = 0;
                }
            } else {
                texture2dBindingValidMask = 0;
            }
        }
        if (delta.touchedEntryTex2dEnabled) {
            if (activeTextureValid) {
                final int unit = activeTexture - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                    final int bit = 1 << unit;
                    if (delta.entryTex2dEnabled) {
                        tex2dEnabledMask |= bit;
                    } else {
                        tex2dEnabledMask &= ~bit;
                    }
                    tex2dEnabledValidMask |= bit;
                } else {
                    tex2dEnabledValidMask = 0;
                }
            } else {
                tex2dEnabledValidMask = 0;
            }
        }
        // 2) 切片在显式 glActiveTexture 之后修改的具名纹理单元
        if (delta.unknownTex2dBinding) {
            texture2dBindingValidMask = 0;
        } else if (delta.explicitTex2dBindingMask != 0) {
            int mask = delta.explicitTex2dBindingMask;
            while (mask != 0) {
                final int unit = Integer.numberOfTrailingZeros(mask);
                final int bit = 1 << unit;
                mask &= mask - 1;
                if ((delta.texture2dBindingValidMask & bit) != 0) {
                    final int tex = delta.texture2dBinding[unit];
                    texture2dBinding[unit] = tex;
                    texture2dBindingValidMask |= bit;
                    if (tex != 0) {
                        addTextureName(tex);
                    }
                } else {
                    texture2dBindingValidMask &= ~bit;
                }
            }
        }
        if (delta.unknownTex2dEnabled) {
            tex2dEnabledValidMask = 0;
        } else if (delta.explicitTex2dEnabledMask != 0) {
            int mask = delta.explicitTex2dEnabledMask;
            while (mask != 0) {
                final int unit = Integer.numberOfTrailingZeros(mask);
                final int bit = 1 << unit;
                mask &= mask - 1;
                if ((delta.tex2dEnabledValidMask & bit) != 0) {
                    if ((delta.tex2dEnabledMask & bit) != 0) {
                        tex2dEnabledMask |= bit;
                    } else {
                        tex2dEnabledMask &= ~bit;
                    }
                    tex2dEnabledValidMask |= bit;
                } else {
                    tex2dEnabledValidMask &= ~bit;
                }
            }
        }
        // 3) 切片末态 activeTexture 与其余独立状态
        if ((touched & SLICE_TOUCH_ACTIVE_TEXTURE) != 0) {
            activeTexture = delta.activeTexture;
            activeTextureValid = delta.activeTextureValid;
        }
        if ((touched & SLICE_TOUCH_DRAW_BUFFER) != 0) {
            drawBuffer = delta.drawBuffer;
            drawBufferValid = delta.drawBufferValid;
        }
        if ((touched & SLICE_TOUCH_VIEWPORT) != 0) {
            System.arraycopy(delta.viewport, 0, viewport, 0, 4);
            viewportValid = delta.viewportValid;
        }
        if ((touched & SLICE_TOUCH_SCISSOR_BOX) != 0) {
            System.arraycopy(delta.scissorBox, 0, scissorBox, 0, 4);
            scissorBoxValid = delta.scissorBoxValid;
        }
        if (delta.capTouchedMask != 0) {
            for (int slot = 1; slot < CAP_COUNT; slot++) {
                if ((delta.capTouchedMask & (1 << slot)) != 0) {
                    capEnabled[slot] = delta.capEnabled[slot];
                    capValid[slot] = delta.capValid[slot];
                }
            }
        }
        if ((touched & SLICE_TOUCH_BLEND_FUNC) != 0) {
            blendSrcRgb = delta.blendSrcRgb;
            blendDstRgb = delta.blendDstRgb;
            blendSrcAlpha = delta.blendSrcAlpha;
            blendDstAlpha = delta.blendDstAlpha;
            blendFuncValidMask = delta.blendFuncValidMask;
        }
        if ((touched & SLICE_TOUCH_BLEND_EQ) != 0) {
            blendEquationRgb = delta.blendEquationRgb;
            blendEquationAlpha = delta.blendEquationAlpha;
            blendEquationValidMask = delta.blendEquationValidMask;
        }
        if ((touched & SLICE_TOUCH_ALPHA_FUNC) != 0) {
            alphaFunc = delta.alphaFunc;
            alphaFuncValid = delta.alphaFuncValid;
            alphaRef = delta.alphaRef;
            alphaRefValid = delta.alphaRefValid;
        }
        if ((touched & SLICE_TOUCH_COLOR_MASK) != 0) {
            colorMaskBits = delta.colorMaskBits;
            colorMaskValid = delta.colorMaskValid;
        }
        if ((touched & SLICE_TOUCH_DEPTH_MASK) != 0) {
            depthMask = delta.depthMask;
            depthMaskValid = delta.depthMaskValid;
        }
        if ((touched & SLICE_TOUCH_DEPTH_FUNC) != 0) {
            depthFunc = delta.depthFunc;
            depthFuncValid = delta.depthFuncValid;
        }
        if ((touched & SLICE_TOUCH_STENCIL_FUNC) != 0) {
            stencilFunc = delta.stencilFunc;
            stencilRef = delta.stencilRef;
            stencilValueMask = delta.stencilValueMask;
            stencilFuncValidMask = delta.stencilFuncValidMask;
        }
        if ((touched & SLICE_TOUCH_STENCIL_MASK) != 0) {
            stencilWriteMask = delta.stencilWriteMask;
            stencilWriteMaskValid = delta.stencilWriteMaskValid;
        }
        if ((touched & SLICE_TOUCH_STENCIL_OP) != 0) {
            stencilFail = delta.stencilFail;
            stencilPassDepthFail = delta.stencilPassDepthFail;
            stencilPassDepthPass = delta.stencilPassDepthPass;
            stencilOpValidMask = delta.stencilOpValidMask;
        }
        if ((touched & SLICE_TOUCH_CULL_FACE) != 0) {
            cullFaceMode = delta.cullFaceMode;
            cullFaceModeValid = delta.cullFaceModeValid;
        }
        if ((touched & SLICE_TOUCH_FRONT_FACE) != 0) {
            frontFace = delta.frontFace;
            frontFaceValid = delta.frontFaceValid;
        }
    }

    /** glGetInteger(GL_VIEWPORT, buf) 回退读回后采入（4 值），语义同 {@link #adoptBoolean}。 */
    public void adoptViewport(final int x, final int y, final int width, final int height) {
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
        viewportValid = true;
    }

    /** glGetFloat(GL_ALPHA_TEST_REF, buf) 回退读回后采入，语义同 {@link #adoptBoolean}。 */
    public void adoptAlphaRef(final float value) {
        alphaRef = value;
        alphaRefValid = true;
    }

    /** 屏障后的权威快照覆盖全部跟踪状态，矩阵深度重置为 1。 */
    public void adoptSnapshot(final GlStateSnapshot snapshot) {
        currentProgram = snapshot.currentProgram;
        activeTexture = snapshot.activeTexture;
        activeTextureValid = true;
        drawBuffer = snapshot.drawBuffer;
        drawBufferValid = true;
        System.arraycopy(snapshot.viewport, 0, viewport, 0, 4);
        viewportValid = true;
        System.arraycopy(snapshot.scissorBox, 0, scissorBox, 0, 4);
        scissorBoxValid = true;
        System.arraycopy(snapshot.texture2dBinding, 0, texture2dBinding, 0, MAX_TEXTURE_UNITS);
        texture2dBindingValidMask = -1;
        matrixMode = snapshot.matrixMode;
        matrixModeValid = true;
        adoptMatrixTop(MODE_MODELVIEW, snapshot.modelviewTop);
        adoptMatrixTop(MODE_PROJECTION, snapshot.projectionTop);
        adoptMatrixTop(MODE_TEXTURE, snapshot.textureMatrixTop);
        tex2dEnabledMask = snapshot.tex2dEnabledMask;
        tex2dEnabledValidMask = -1;
        for (int slot = 1; slot < CAP_COUNT; slot++) {
            capEnabled[slot] = snapshot.capEnabled[slot];
            capValid[slot] = true;
        }
        blendSrcRgb = snapshot.blendSrcRgb;
        blendDstRgb = snapshot.blendDstRgb;
        blendSrcAlpha = snapshot.blendSrcAlpha;
        blendDstAlpha = snapshot.blendDstAlpha;
        blendFuncValidMask = BLEND_FUNC_ALL_VALID;
        blendEquationRgb = snapshot.blendEquationRgb;
        blendEquationAlpha = snapshot.blendEquationAlpha;
        blendEquationValidMask = BLEND_EQ_ALL_VALID;
        alphaFunc = snapshot.alphaFunc;
        alphaFuncValid = true;
        alphaRef = snapshot.alphaRef;
        alphaRefValid = true;
        colorMaskBits = snapshot.colorMaskBits;
        colorMaskValid = true;
        depthMask = snapshot.depthMask;
        depthMaskValid = true;
        depthFunc = snapshot.depthFunc;
        depthFuncValid = true;
        stencilFunc = snapshot.stencilFunc;
        stencilRef = snapshot.stencilRef;
        stencilValueMask = snapshot.stencilValueMask;
        stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilWriteMask = snapshot.stencilWriteMask;
        stencilWriteMaskValid = true;
        stencilFail = snapshot.stencilFail;
        stencilPassDepthFail = snapshot.stencilPassDepthFail;
        stencilPassDepthPass = snapshot.stencilPassDepthPass;
        stencilOpValidMask = STENCIL_OP_ALL_VALID;
        cullFaceMode = snapshot.cullFaceMode;
        cullFaceModeValid = true;
        frontFace = snapshot.frontFace;
        frontFaceValid = true;
        arrayBufferBinding = snapshot.arrayBufferBinding;
        arrayBufferBindingValid = true;
        elementArrayBufferBinding = snapshot.elementArrayBufferBinding;
        elementArrayBufferBindingValid = true;
        vertexArrayBinding = snapshot.vertexArrayBinding;
        vertexArrayBindingValid = snapshot.vertexArrayBindingValid;
        drawFramebufferBinding = snapshot.drawFramebufferBinding;
        drawFramebufferBindingValid = snapshot.drawFramebufferBindingValid;
        readFramebufferBinding = snapshot.readFramebufferBinding;
        readFramebufferBindingValid = snapshot.readFramebufferBindingValid;
    }

    private void adoptMatrixTop(final int mode, final float[] top) {
        matrixDepths[mode] = 1;
        matrixValidMask[mode] = 1L;
        System.arraycopy(top, 0, matrixStacks[mode], 0, 16);
    }

    /** glGetFloat(pname, FloatBuffer) 仿真：三个矩阵栈顶（16 值）与 GL_ALPHA_TEST_REF（单值）。 */
    public boolean getFloat(final int pname, final FloatBuffer params) {
        if (pname == GL11.GL_ALPHA_TEST_REF) {
            if (!alphaRefValid || params.remaining() < 1) {
                return false;
            }
            params.put(params.position(), alphaRef);
            return true;
        }
        final int mode;
        switch (pname) {
            case GL11.GL_MODELVIEW_MATRIX:
                mode = MODE_MODELVIEW;
                break;
            case GL11.GL_PROJECTION_MATRIX:
                mode = MODE_PROJECTION;
                break;
            case GL11.GL_TEXTURE_MATRIX:
                mode = MODE_TEXTURE;
                break;
            default:
                return false;
        }
        if (!isTopMatrixValid(mode) || params.remaining() < 16) {
            return false;
        }
        params.put(params.position(), matrixStacks[mode], topOffset(mode), 16);
        return true;
    }


    private void warnUnpairedPopOnce() {
        if (!unpairedServerPopWarned) {
            unpairedServerPopWarned = true;
            LOGGER.warn("[SSOptimizer] GL attrib 栈下溢（无配对 push 的 pop），"
                    + "按 GL 规范为空操作，状态簿记保持不变");
        }
    }

    private int currentMatrixMode() {
        if (!matrixModeValid) {
            return -1;
        }
        switch (matrixMode) {
            case GL11.GL_MODELVIEW:
                return MODE_MODELVIEW;
            case GL11.GL_PROJECTION:
                return MODE_PROJECTION;
            case GL11.GL_TEXTURE:
                return MODE_TEXTURE;
            default:
                return -1;
        }
    }

    private static int capSlot(final int cap) {
        switch (cap) {
            case GL11.GL_TEXTURE_2D:
                return 0;
            case GL11.GL_BLEND:
                return 1;
            case GL11.GL_ALPHA_TEST:
                return 2;
            case GL11.GL_STENCIL_TEST:
                return 3;
            case GL11.GL_SCISSOR_TEST:
                return 4;
            case GL11.GL_DEPTH_TEST:
                return 5;
            case GL11.GL_CULL_FACE:
                return 6;
            default:
                return -1;
        }
    }

    private int topOffset(final int mode) {
        return (matrixDepths[mode] - 1) * 16;
    }

    private static void identity(final float[] matrix, final int offset) {
        for (int i = 0; i < 16; i++) {
            matrix[offset + i] = 0.0f;
        }
        matrix[offset] = 1.0f;
        matrix[offset + 5] = 1.0f;
        matrix[offset + 10] = 1.0f;
        matrix[offset + 15] = 1.0f;
    }

    /** 列主序 4x4 原地右乘：{@code stack[top] = stack[top] * operand}。 */
    private static void multiplyInPlace(final float[] stack, final int top, final float[] operand) {
        final float[] result = new float[16];
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                result[col * 4 + row] = stack[top + row] * operand[col * 4]
                        + stack[top + 4 + row] * operand[col * 4 + 1]
                        + stack[top + 8 + row] * operand[col * 4 + 2]
                        + stack[top + 12 + row] * operand[col * 4 + 3];
            }
        }
        System.arraycopy(result, 0, stack, top, 16);
    }
}
