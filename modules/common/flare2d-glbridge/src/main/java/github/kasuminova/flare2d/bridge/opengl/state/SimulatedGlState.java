package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL41;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * 主录制线程本地簿记 OpenGL 1.1～4.6 标准渲染状态；aux 提交后必须通过屏障再同步，实例非线程安全。
 */
public final class SimulatedGlState {

    private static final Logger LOGGER = Logger.getLogger(SimulatedGlState.class);

    public static final int MAX_TEXTURE_UNITS = 32;
    public static final int MAX_MATRIX_STACK  = 64;
    public static final int MAX_ATTRIB_STACK  = 64;

    private static final int MODE_MODELVIEW     = 0;
    private static final int MODE_PROJECTION    = 1;
    private static final int MODE_TEXTURE       = 2;
    private static final int NON_TEX_MODE_COUNT = 2;

    // 除 GL_TEXTURE_2D 外的 6 个常用纹理目标（按活跃纹理单元独立追踪绑定句柄）
    private static final int AUX_TEX_1D        = 0;
    private static final int AUX_TEX_3D        = 1;
    private static final int AUX_TEX_CUBE_MAP  = 2;
    private static final int AUX_TEX_2D_ARRAY  = 3;
    private static final int AUX_TEX_RECTANGLE = 4;
    private static final int AUX_TEX_BUFFER    = 5;
    private static final int AUX_TEX_COUNT     = 6;

    // 12 项标准 glPixelStorei 参数下标
    private static final int PIXEL_UNPACK_ALIGNMENT   = 0;
    private static final int PIXEL_PACK_ALIGNMENT     = 1;
    private static final int PIXEL_UNPACK_ROW_LENGTH  = 2;
    private static final int PIXEL_PACK_ROW_LENGTH    = 3;
    private static final int PIXEL_UNPACK_SKIP_ROWS   = 4;
    private static final int PIXEL_PACK_SKIP_ROWS     = 5;
    private static final int PIXEL_UNPACK_SKIP_PIXELS = 6;
    private static final int PIXEL_PACK_SKIP_PIXELS   = 7;
    private static final int PIXEL_UNPACK_LSB_FIRST   = 8;
    private static final int PIXEL_PACK_LSB_FIRST     = 9;
    private static final int PIXEL_UNPACK_SWAP_BYTES  = 10;
    private static final int PIXEL_PACK_SWAP_BYTES    = 11;
    private static final int PIXEL_STORE_COUNT        = 12;
    private static final int PIXEL_STORE_ALL_VALID    = (1 << PIXEL_STORE_COUNT) - 1;

    private static final int BLEND_SRC_RGB_VALID   = 1 << 0;
    private static final int BLEND_DST_RGB_VALID   = 1 << 1;
    private static final int BLEND_SRC_ALPHA_VALID = 1 << 2;
    private static final int BLEND_DST_ALPHA_VALID = 1 << 3;
    private static final int BLEND_FUNC_ALL_VALID  = 0xF;

    private static final int BLEND_EQ_RGB_VALID   = 1 << 0;
    private static final int BLEND_EQ_ALPHA_VALID = 1 << 1;
    private static final int BLEND_EQ_ALL_VALID   = 0x3;

    private static final int STENCIL_FUNC_VALID       = 1 << 0;
    private static final int STENCIL_REF_VALID        = 1 << 1;
    private static final int STENCIL_VALUE_MASK_VALID = 1 << 2;
    private static final int STENCIL_FUNC_ALL_VALID   = 0x7;

    // sso-audit:ignore-field-alignment
    private static final int STENCIL_FAIL_VALID            = 1 << 0;
    private static final int STENCIL_PASS_DEPTH_FAIL_VALID = 1 << 1;
    private static final int STENCIL_PASS_DEPTH_PASS_VALID = 1 << 2;
    private static final int STENCIL_OP_ALL_VALID          = 0x7;

    // sso-audit:ignore-field-alignment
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
    private static final int LIST_SIDE_LINE_POINT      = 1 << 17;
    private static final int LIST_SIDE_SHADE_LOGIC     = 1 << 18;
    private static final int LIST_SIDE_CLEAR_BLEND_COL = 1 << 19;
    private static final int LIST_SIDE_AUX_TEX_BINDING = 1 << 20;
    private static final int LIST_SIDE_TEX_MATRIX      = 1 << 21;
    private static final int LIST_SIDE_TEX_ENV         = 1 << 22;
    /**
     * 未知显示列表按保守范围使可变状态失效，不清除既有纹理对象尺寸缓存（除非列表内显式编译了 glTexImage2D）。
     */
    private static final int LIST_SIDE_ALL             = LIST_SIDE_ACTIVE_TEXTURE
            | LIST_SIDE_TEX2D_BINDING
            | LIST_SIDE_DRAW_BUFFER
            | LIST_SIDE_VIEWPORT
            | LIST_SIDE_MATRIX_MODE
            | LIST_SIDE_MATRICES
            | LIST_SIDE_TEX_MATRIX
            | LIST_SIDE_TEX_ENV
            | LIST_SIDE_CAPS
            | LIST_SIDE_BLEND_EQ
            | LIST_SIDE_ALPHA_FUNC
            | LIST_SIDE_BLEND_FUNC
            | LIST_SIDE_COLOR_MASK
            | LIST_SIDE_SCISSOR_BOX
            | LIST_SIDE_DEPTH
            | LIST_SIDE_STENCIL
            | LIST_SIDE_POLYGON
            | LIST_SIDE_LINE_POINT
            | LIST_SIDE_SHADE_LOGIC
            | LIST_SIDE_CLEAR_BLEND_COL
            | LIST_SIDE_AUX_TEX_BINDING;

    private static final int FAST_TEXTURE_ID_LIMIT = 65536;

    // 预分配 glPushAttrib 栈槽位，避免压栈时堆分配
    private static final class AttribSnap {

        int mask;

        final int[] viewport   = new int[4];
        boolean     viewportValid;
        double      depthRangeNear;
        double      depthRangeFar;
        boolean     depthRangeValid;
        final int[] scissorBox = new int[4];
        boolean     scissorBoxValid;

        int         matrixMode;
        boolean     matrixModeValid;
        int         activeTexture;
        boolean     activeTextureValid;
        final int[] texture2dBinding  = new int[MAX_TEXTURE_UNITS];
        int         texture2dBindingValidMask;
        int         tex2dEnabledMask;
        int         tex2dEnabledValidMask;
        final int[] texGenEnabledMask = new int[GlCapRegistry.TEX_GEN_COUNT];
        final int[] texGenValidMask   = new int[GlCapRegistry.TEX_GEN_COUNT];
        int         texEnvNonDefaultMask;
        int         texEnvValidMask;

        long    capEnabledBits;
        long    capValidBits;
        int     drawBuffer;
        boolean drawBufferValid;

        int     blendSrcRgb;
        int     blendDstRgb;
        int     blendSrcAlpha;
        int     blendDstAlpha;
        int     blendFuncValidMask;
        int     blendEquationRgb;
        int     blendEquationAlpha;
        int     blendEquationValidMask;
        int     alphaFunc;
        float   alphaRef;
        boolean alphaValid;
        int     colorMaskBits;
        boolean colorMaskValid;
        int     logicOpMode;
        boolean logicOpModeValid;

        final float[] blendColor = new float[4];
        boolean       blendColorValid;
        final float[] clearColor = new float[4];
        boolean       clearColorValid;

        boolean depthMask;
        boolean depthMaskValid;
        int     depthFunc;
        boolean depthFuncValid;
        double  clearDepth;
        boolean clearDepthValid;
        int     stencilFunc;
        int     stencilRef;
        int     stencilValueMask;
        int     stencilFuncValidMask;
        int     stencilBackFunc;
        int     stencilBackRef;
        int     stencilBackValueMask;
        int     stencilBackFuncValidMask;
        int     stencilWriteMask;
        boolean stencilWriteMaskValid;
        int     stencilBackWriteMask;
        boolean stencilBackWriteMaskValid;
        int     stencilFail;
        int     stencilPassDepthFail;
        int     stencilPassDepthPass;
        int     stencilOpValidMask;
        int     stencilBackFail;
        int     stencilBackPassDepthFail;
        int     stencilBackPassDepthPass;
        int     stencilBackOpValidMask;
        int     clearStencil;
        boolean clearStencilValid;

        int     cullFaceMode;
        boolean cullFaceModeValid;
        int     frontFace;
        boolean frontFaceValid;
        int     polygonModeFront;
        int     polygonModeBack;
        boolean polygonModeValid;
        float   polygonOffsetFactor;
        float   polygonOffsetUnits;
        boolean polygonOffsetValid;
        float   lineWidth;
        boolean lineWidthValid;
        float   pointSize;
        boolean pointSizeValid;
        int     shadeModel;
        boolean shadeModelValid;

        IndexedGlState.@Nullable AttribSnap indexed;

        IndexedGlState.AttribSnap ensureIndexed() {
            if (indexed == null) {
                indexed = new IndexedGlState.AttribSnap();
            }
            return indexed;
        }

    }

    private static final class ClientAttribSnap {

        int         mask;
        int         arrayBufferBinding;
        boolean     arrayBufferBindingValid;
        final int[] pixelStoreValues = new int[PIXEL_STORE_COUNT];
        int         pixelStoreValidMask;

    }

    private int     currentProgram;
    private int     programPipelineBinding;
    private boolean programPipelineBindingValid = true;

    private int     activeTexture      = GL13.GL_TEXTURE0;
    private boolean activeTextureValid = true;
    private int     drawBuffer         = GL11.GL_BACK;
    private boolean drawBufferValid    = true;

    private final int[] viewport        = new int[4];
    private boolean     viewportValid;
    private double      depthRangeNear  = 0.0;
    private double      depthRangeFar   = 1.0;
    private boolean     depthRangeValid = true;
    private final int[] scissorBox      = new int[4];
    private boolean     scissorBoxValid;

    private final int[]   texture2dBinding          = new int[MAX_TEXTURE_UNITS];
    private int           texture2dBindingValidMask = -1;
    private final int[][] auxTextureBindings        = new int[AUX_TEX_COUNT][MAX_TEXTURE_UNITS];
    private final int[]   auxTextureValidMask       = {-1, -1, -1, -1, -1, -1};

    private final int[] samplerBindings         = new int[MAX_TEXTURE_UNITS];
    private int         samplerBindingValidMask = -1;

    private int     matrixMode      = GL11.GL_MODELVIEW;
    private boolean matrixModeValid = true;

    private final float[][] matrixStacks          = new float[NON_TEX_MODE_COUNT][MAX_MATRIX_STACK * 16];
    private final int[]     matrixDepths          = new int[NON_TEX_MODE_COUNT];
    private boolean         matrixStackDepthValid = true;
    /**
     * 按栈槽位记录矩阵有效性（位 idx 对应深度 idx+1），避免 push + loadIdentity + pop 误恢复底层失效矩阵。
     */
    private final long[]    matrixValidMask       = {1L, 1L};

    private final float[] @Nullable [] texMatrixStacks = new float[MAX_TEXTURE_UNITS][];

    private final int[]  texMatrixDepths    = new int[MAX_TEXTURE_UNITS];
    private final long[] texMatrixValidMask = new long[MAX_TEXTURE_UNITS];

    private int texMatrixDepthValidMask = -1;

    private final AttribSnap[] attribStack = createAttribStack();

    private int     attribDepth;
    private boolean attribStackDepthValid = true;

    private final ClientAttribSnap[] clientStack = createClientStack();

    private int     clientDepth;
    private boolean clientStackDepthValid = true;
    private boolean unpairedServerPopWarned;
    private boolean unpairedClientPopWarned;

    /**
     * GL_TEXTURE_2D 与 GL_TEXTURE_GEN_S/T/R/Q 按纹理单元独立追踪；其余标准全局能力收入 64-bit 位图。
     */
    private int         tex2dEnabledMask;
    private int         tex2dEnabledValidMask = -1;
    private final int[] texGenEnabledMask     = new int[GlCapRegistry.TEX_GEN_COUNT];
    private final int[] texGenValidMask       = {-1, -1, -1, -1};
    private int         texEnvNonDefaultMask;
    private int         texEnvValidMask       = -1;
    private long        capEnabledBits        = GlCapRegistry.DEFAULT_ENABLED_MASK;
    private long        capValidBits          = GlCapRegistry.ALL_VALID_MASK;

    private int blendSrcRgb        = GL11.GL_ONE;
    private int blendDstRgb        = GL11.GL_ZERO;
    private int blendSrcAlpha      = GL11.GL_ONE;
    private int blendDstAlpha      = GL11.GL_ZERO;
    private int blendFuncValidMask = BLEND_FUNC_ALL_VALID;

    private int blendEquationRgb       = GL14.GL_FUNC_ADD;
    private int blendEquationAlpha     = GL14.GL_FUNC_ADD;
    private int blendEquationValidMask = BLEND_EQ_ALL_VALID;

    private int     alphaFunc      = GL11.GL_ALWAYS;
    private boolean alphaFuncValid = true;
    private float   alphaRef;
    private boolean alphaRefValid  = true;

    private int           colorMaskBits    = 0xF;
    private boolean       colorMaskValid   = true;
    private int           logicOpMode      = GL11.GL_COPY;
    private boolean       logicOpModeValid = true;
    private final float[] blendColor       = new float[4];
    private boolean       blendColorValid  = true;
    private final float[] clearColor       = new float[4];
    private boolean       clearColorValid  = true;

    private boolean depthMask       = true;
    private boolean depthMaskValid  = true;
    private int     depthFunc       = GL11.GL_LESS;
    private boolean depthFuncValid  = true;
    private double  clearDepth      = 1.0;
    private boolean clearDepthValid = true;

    private int stencilFunc          = GL11.GL_ALWAYS;
    private int stencilRef;
    private int stencilValueMask     = ~0;
    private int stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;

    private int stencilBackFunc          = GL11.GL_ALWAYS;
    private int stencilBackRef;
    private int stencilBackValueMask     = ~0;
    private int stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;

    private int     stencilWriteMask          = ~0;
    private boolean stencilWriteMaskValid     = true;
    private int     stencilBackWriteMask      = ~0;
    private boolean stencilBackWriteMaskValid = true;

    private int stencilFail          = GL11.GL_KEEP;
    private int stencilPassDepthFail = GL11.GL_KEEP;
    private int stencilPassDepthPass = GL11.GL_KEEP;
    private int stencilOpValidMask   = STENCIL_OP_ALL_VALID;

    private int stencilBackFail          = GL11.GL_KEEP;
    private int stencilBackPassDepthFail = GL11.GL_KEEP;
    private int stencilBackPassDepthPass = GL11.GL_KEEP;
    private int stencilBackOpValidMask   = STENCIL_OP_ALL_VALID;

    private int     clearStencil;
    private boolean clearStencilValid = true;

    private int     cullFaceMode       = GL11.GL_BACK;
    private boolean cullFaceModeValid  = true;
    private int     frontFace          = GL11.GL_CCW;
    private boolean frontFaceValid     = true;
    private int     polygonModeFront   = GL11.GL_FILL;
    private int     polygonModeBack    = GL11.GL_FILL;
    private boolean polygonModeValid   = true;
    private float   polygonOffsetFactor;
    private float   polygonOffsetUnits;
    private boolean polygonOffsetValid = true;
    private float   lineWidth          = 1.0f;
    private boolean lineWidthValid     = true;
    private float   pointSize          = 1.0f;
    private boolean pointSizeValid     = true;
    private int     shadeModel         = GL11.GL_SMOOTH;
    private boolean shadeModelValid    = true;

    private final int[] pixelStoreValues    = createDefaultPixelStore();
    private int         pixelStoreValidMask = PIXEL_STORE_ALL_VALID;

    private int     arrayBufferBinding;
    private boolean arrayBufferBindingValid         = true;
    private int     elementArrayBufferBinding;
    private boolean elementArrayBufferBindingValid  = true;
    private int     uniformBufferBinding;
    private boolean uniformBufferBindingValid       = true;
    private int     shaderStorageBufferBinding;
    private boolean shaderStorageBufferBindingValid = true;

    private int     pixelPackBufferBinding;
    private boolean pixelPackBufferBindingValid   = true;
    private int     pixelUnpackBufferBinding;
    private boolean pixelUnpackBufferBindingValid = true;
    private int     textureBufferBinding;
    private boolean textureBufferBindingValid     = true;
    private int     copyReadBufferBinding;
    private boolean copyReadBufferBindingValid    = true;
    private int     copyWriteBufferBinding;
    private boolean copyWriteBufferBindingValid   = true;

    private int     transformFeedbackBufferBinding;
    private boolean transformFeedbackBufferBindingValid = true;
    private int     atomicCounterBufferBinding;
    private boolean atomicCounterBufferBindingValid     = true;

    private int     drawIndirectBufferBinding;
    private boolean drawIndirectBufferBindingValid     = true;
    private int     dispatchIndirectBufferBinding;
    private boolean dispatchIndirectBufferBindingValid = true;

    private int     queryBufferBinding;
    private boolean queryBufferBindingValid = true;

    private final IndexedGlState indexedState = new IndexedGlState();

    private int     vertexArrayBinding;
    private boolean vertexArrayBindingValid     = true;
    private int     vao0ElementArrayBuffer;
    private boolean vao0ElementArrayBufferValid = true;

    private final Int2IntOpenHashMap vaoElementArrayBindings = createVaoEboMap();

    private int     drawFramebufferBinding;
    private boolean drawFramebufferBindingValid = true;
    private int     readFramebufferBinding;
    private boolean readFramebufferBindingValid = true;
    private int     renderbufferBinding;
    private boolean renderbufferBindingValid    = true;

    private final DisplayListEffectTracker displayLists = new DisplayListEffectTracker(MAX_ATTRIB_STACK, MAX_ATTRIB_STACK);

    private boolean compilingListSwitchedToTextureMode;

    private final IntOpenHashSet programNames          = new IntOpenHashSet();
    private final IntOpenHashSet pendingDeletePrograms = new IntOpenHashSet();

    private final long[] textureNameWords   = new long[FAST_TEXTURE_ID_LIMIT >>> 6];
    private final long[] knownTex2dWords    = new long[FAST_TEXTURE_ID_LIMIT >>> 6];
    private final long[] knownNon2dTexWords = new long[FAST_TEXTURE_ID_LIMIT >>> 6];

    private @Nullable IntOpenHashSet     overflowTextureNames;
    private @Nullable IntOpenHashSet     overflowKnownTex2dIds;
    private @Nullable IntOpenHashSet     overflowKnownNon2dTexIds;
    private @Nullable Int2IntOpenHashMap knownAuxTexSlots;

    private boolean knownTex2dWordsDirty;
    private boolean knownNon2dTexWordsDirty;

    private final Int2ObjectOpenHashMap<int[]> texLevel0Params = new Int2ObjectOpenHashMap<>();

    // 只读实现常量缓存（上下文重建时清空）
    private final Int2IntOpenHashMap   intConstantCache        = new Int2IntOpenHashMap();
    private final Int2LongOpenHashMap  longConstantCache       = new Int2LongOpenHashMap();
    private final Long2IntOpenHashMap  indexedIntConstantCache = new Long2IntOpenHashMap();
    private final Int2FloatOpenHashMap floatConstantCache      = new Int2FloatOpenHashMap();
    private final Long2IntOpenHashMap  fbConstantCache         = new Long2IntOpenHashMap();

    private final Int2ObjectOpenHashMap<int[]>   int2ConstantCache   = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<float[]> float2ConstantCache = new Int2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<String> stringIndexedCache  = new Long2ObjectOpenHashMap<>();

    private final float[] matrixOperandScratch = new float[16];
    private final float[] matrixResultScratch  = new float[16];

    public SimulatedGlState() {
        for (int mode = 0; mode < NON_TEX_MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            identity(matrixStacks[mode], 0);
        }
        Arrays.fill(texMatrixDepths, 1);
        Arrays.fill(texMatrixValidMask, 1L);
        final float[] unit0Stack = new float[MAX_MATRIX_STACK * 16];
        identity(unit0Stack, 0);
        texMatrixStacks[0] = unit0Stack;
    }

    private static Int2IntOpenHashMap createVaoEboMap() {
        final Int2IntOpenHashMap map = new Int2IntOpenHashMap();
        map.defaultReturnValue(-1);
        return map;
    }

    private static AttribSnap[] createAttribStack() {
        final AttribSnap[] stack = new AttribSnap[MAX_ATTRIB_STACK];
        for (int i = 0; i < stack.length; i++) {
            stack[i] = new AttribSnap();
        }
        return stack;
    }

    private static ClientAttribSnap[] createClientStack() {
        final ClientAttribSnap[] stack = new ClientAttribSnap[MAX_ATTRIB_STACK];
        for (int i = 0; i < stack.length; i++) {
            stack[i] = new ClientAttribSnap();
        }
        return stack;
    }

    private static int[] createDefaultPixelStore() {
        final int[] values = new int[PIXEL_STORE_COUNT];
        values[PIXEL_UNPACK_ALIGNMENT] = 4;
        values[PIXEL_PACK_ALIGNMENT] = 4;
        return values;
    }

    public static boolean isCapConstant(final int pname) {
        return GlConstantRegistry.isContextConstant(pname);
    }

    public static boolean isFramebufferConstant(final int pname) {
        return GlConstantRegistry.isFramebufferConstant(pname);
    }

    public @Nullable Integer cachedCap(final int pname) {
        return intConstantCache.containsKey(pname) ? intConstantCache.get(pname) : null;
    }

    public void adoptCap(final int pname, final int value) {
        intConstantCache.put(pname, value);
    }

    public int @Nullable [] cachedInt2Constant(final int pname) {
        return int2ConstantCache.get(pname);
    }

    public void adoptInt2Constant(final int pname, final int v0, final int v1) {
        int2ConstantCache.put(pname, new int[] {v0, v1});
    }

    public @Nullable Float cachedFloatConstant(final int pname) {
        return floatConstantCache.containsKey(pname) ? floatConstantCache.get(pname) : null;
    }

    public void adoptFloatConstant(final int pname, final float value) {
        floatConstantCache.put(pname, value);
    }

    public float @Nullable [] cachedFloat2Constant(final int pname) {
        return float2ConstantCache.get(pname);
    }

    public void adoptFloat2Constant(final int pname, final float v0, final float v1) {
        float2ConstantCache.put(pname, new float[] {v0, v1});
    }

    public @Nullable Integer cachedFramebufferConstant(final int pname) {
        if (!drawFramebufferBindingValid) {
            return null;
        }
        final long key = fbConstantKey(drawFramebufferBinding, pname);
        return fbConstantCache.containsKey(key) ? fbConstantCache.get(key) : null;
    }

    public void adoptFramebufferConstant(final int pname, final int value) {
        if (!drawFramebufferBindingValid) {
            return;
        }
        fbConstantCache.put(fbConstantKey(drawFramebufferBinding, pname), value);
    }

    private static long fbConstantKey(final int fbo, final int pname) {
        return (((long) fbo) << 32) | (pname & 0xFFFFFFFFL);
    }

    public void onUseProgram(final int program) {
        onUseProgram(program, null);
    }

    public void onUseProgram(final int program, final @Nullable IntConsumer onRetiredPendingDelete) {
        currentProgram = program;
        if (!pendingDeletePrograms.isEmpty()) {
            final IntIterator it = pendingDeletePrograms.iterator();
            while (it.hasNext()) {
                final int pending = it.nextInt();
                if (pending != program) {
                    programNames.remove(pending);
                    if (onRetiredPendingDelete != null) {
                        onRetiredPendingDelete.accept(pending);
                    }
                    it.remove();
                }
            }
        }
    }

    public void onBindProgramPipeline(final int pipeline) {
        programPipelineBinding = pipeline;
        programPipelineBindingValid = true;
    }

    public void onDeleteProgramPipeline(final int pipeline) {
        if (pipeline > 0 && programPipelineBindingValid && programPipelineBinding == pipeline) {
            programPipelineBinding = 0;
        }
    }

    public void onCreateProgram(final int program) {
        programNames.add(program);
    }

    /**
     * 使用中删除按 GL 规范延迟销毁（glIsProgram 仍 true 直到解绑），见 {@link #onUseProgram}。
     */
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
            overflowTextureNames = new IntOpenHashSet();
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

    private void clearTextureTargets() {
        if (knownTex2dWordsDirty) {
            Arrays.fill(knownTex2dWords, 0L);
            knownTex2dWordsDirty = false;
        }
        if (knownNon2dTexWordsDirty) {
            Arrays.fill(knownNon2dTexWords, 0L);
            knownNon2dTexWordsDirty = false;
        }
        if (overflowKnownTex2dIds != null && !overflowKnownTex2dIds.isEmpty()) {
            overflowKnownTex2dIds.clear();
        }
        if (overflowKnownNon2dTexIds != null && !overflowKnownNon2dTexIds.isEmpty()) {
            overflowKnownNon2dTexIds.clear();
        }
        if (knownAuxTexSlots != null && !knownAuxTexSlots.isEmpty()) {
            knownAuxTexSlots.clear();
        }
    }

    private void clearTextureNames() {
        Arrays.fill(textureNameWords, 0L);
        if (overflowTextureNames != null) {
            overflowTextureNames.clear();
        }
        clearTextureTargets();
    }

    private boolean isKnownTexture2d(final int texture) {
        if (texture <= 0) {
            return false;
        }
        if (texture < FAST_TEXTURE_ID_LIMIT) {
            return (knownTex2dWords[texture >>> 6] & (1L << texture)) != 0L;
        }
        return overflowKnownTex2dIds != null && overflowKnownTex2dIds.contains(texture);
    }

    private boolean isKnownNon2dTexture(final int texture) {
        if (texture <= 0) {
            return false;
        }
        if (texture < FAST_TEXTURE_ID_LIMIT) {
            return (knownNon2dTexWords[texture >>> 6] & (1L << texture)) != 0L;
        }
        return overflowKnownNon2dTexIds != null && overflowKnownNon2dTexIds.contains(texture);
    }

    private void markTexture2d(final int texture) {
        if (texture <= 0) {
            return;
        }
        if (texture < FAST_TEXTURE_ID_LIMIT) {
            final int idx = texture >>> 6;
            final long bit = 1L << texture;
            if ((knownTex2dWords[idx] & bit) != 0L) {
                return;
            }
            knownTex2dWords[idx] |= bit;
            knownTex2dWordsDirty = true;
            knownNon2dTexWords[idx] &= ~bit;
            if (knownAuxTexSlots != null) {
                knownAuxTexSlots.remove(texture);
            }
            return;
        }
        if (overflowKnownTex2dIds == null) {
            overflowKnownTex2dIds = new IntOpenHashSet();
        }
        if (!overflowKnownTex2dIds.add(texture)) {
            return;
        }
        if (overflowKnownNon2dTexIds != null) {
            overflowKnownNon2dTexIds.remove(texture);
        }
        if (knownAuxTexSlots != null) {
            knownAuxTexSlots.remove(texture);
        }
    }

    private void markNon2dTexture(final int texture, final int auxSlot) {
        if (texture <= 0) {
            return;
        }
        if (texture < FAST_TEXTURE_ID_LIMIT) {
            final int idx = texture >>> 6;
            final long bit = 1L << texture;
            knownTex2dWords[idx] &= ~bit;
            knownNon2dTexWords[idx] |= bit;
            knownNon2dTexWordsDirty = true;
        } else {
            if (overflowKnownTex2dIds != null) {
                overflowKnownTex2dIds.remove(texture);
            }
            if (overflowKnownNon2dTexIds == null) {
                overflowKnownNon2dTexIds = new IntOpenHashSet();
            }
            overflowKnownNon2dTexIds.add(texture);
        }
        if (auxSlot >= 0) {
            if (knownAuxTexSlots == null) {
                knownAuxTexSlots = new Int2IntOpenHashMap(16);
                knownAuxTexSlots.defaultReturnValue(-1);
            }
            knownAuxTexSlots.put(texture, auxSlot);
        } else if (knownAuxTexSlots != null) {
            knownAuxTexSlots.remove(texture);
        }
    }

    private void clearTextureTarget(final int texture) {
        if (texture <= 0) {
            return;
        }
        if (texture < FAST_TEXTURE_ID_LIMIT) {
            final int idx = texture >>> 6;
            final long bit = 1L << texture;
            knownTex2dWords[idx] &= ~bit;
            knownNon2dTexWords[idx] &= ~bit;
        } else {
            if (overflowKnownTex2dIds != null) {
                overflowKnownTex2dIds.remove(texture);
            }
            if (overflowKnownNon2dTexIds != null) {
                overflowKnownNon2dTexIds.remove(texture);
            }
        }
        if (knownAuxTexSlots != null) {
            knownAuxTexSlots.remove(texture);
        }
    }

    public void onCreateTexture(final int target, final int texture) {
        if (texture <= 0) {
            return;
        }
        addTextureName(texture);
        if (target == GL11.GL_TEXTURE_2D) {
            markTexture2d(texture);
        } else {
            markNon2dTexture(texture, auxTexTargetSlot(target));
        }
    }

    public void onActiveTexture(final int texture) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_ACTIVE_TEXTURE, GL11.GL_TEXTURE_BIT)) {
            return;
        }
        activeTexture = texture;
        activeTextureValid = true;
    }

    public void onDrawBuffer(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DRAW_BUFFER, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        if (!drawBufferValid || drawBuffer != mode) {
            if (drawFramebufferBindingValid) {
                invalidateFramebufferConstants(drawFramebufferBinding);
            } else {
                invalidateFramebufferConstantsAll();
            }
        }
        drawBuffer = mode;
        drawBufferValid = true;
    }

    public void onDrawBuffers(final int firstBuffer) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DRAW_BUFFER, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        if (!drawBufferValid || drawBuffer != firstBuffer) {
            if (drawFramebufferBindingValid) {
                invalidateFramebufferConstants(drawFramebufferBinding);
            } else {
                invalidateFramebufferConstantsAll();
            }
        }
        drawBuffer = firstBuffer;
        drawBufferValid = true;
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
        indexedState.onBroadcastViewport(x, y, width, height);
    }

    public void onViewportIndexed(final int index, final float x, final float y, final float width, final float height) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_VIEWPORT, GL11.GL_VIEWPORT_BIT)) {
            return;
        }
        indexedState.onViewportIndexed(index, x, y, width, height);
        if (index == 0) {
            viewport[0] = Math.round(x);
            viewport[1] = Math.round(y);
            viewport[2] = Math.round(width);
            viewport[3] = Math.round(height);
            viewportValid = true;
        }
    }

    public void onViewportIndexed(final int index, final @Nullable FloatBuffer v) {
        if (v == null || v.remaining() < 4) {
            return;
        }
        final int pos = v.position();
        onViewportIndexed(index, v.get(pos), v.get(pos + 1), v.get(pos + 2), v.get(pos + 3));
    }

    public void onViewportArray(final int first, final @Nullable FloatBuffer v) {
        if (v == null) {
            return;
        }
        final int count = v.remaining() / 4;
        final int base = v.position();
        for (int i = 0; i < count; i++) {
            final int off = base + i * 4;
            onViewportIndexed(first + i, v.get(off), v.get(off + 1), v.get(off + 2), v.get(off + 3));
        }
    }

    public void onDepthRange(final double zNear, final double zFar) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_VIEWPORT, GL11.GL_VIEWPORT_BIT)) {
            return;
        }
        depthRangeNear = Math.max(0.0, Math.min(1.0, zNear));
        depthRangeFar = Math.max(0.0, Math.min(1.0, zFar));
        depthRangeValid = true;
        indexedState.onBroadcastDepthRange(depthRangeNear, depthRangeFar);
    }

    public void onDepthRangeIndexed(final int index, final double zNear, final double zFar) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_VIEWPORT, GL11.GL_VIEWPORT_BIT)) {
            return;
        }
        final double clampedNear = Math.max(0.0, Math.min(1.0, zNear));
        final double clampedFar = Math.max(0.0, Math.min(1.0, zFar));
        indexedState.onDepthRangeIndexed(index, clampedNear, clampedFar);
        if (index == 0) {
            depthRangeNear = clampedNear;
            depthRangeFar = clampedFar;
            depthRangeValid = true;
        }
    }

    public void onDepthRangeArray(final int first, final @Nullable DoubleBuffer v) {
        if (v == null) {
            return;
        }
        final int count = v.remaining() / 2;
        final int base = v.position();
        for (int i = 0; i < count; i++) {
            final int off = base + i * 2;
            onDepthRangeIndexed(first + i, v.get(off), v.get(off + 1));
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
        indexedState.onBroadcastScissorBox(x, y, width, height);
    }

    public void onScissorIndexed(final int index, final int x, final int y, final int width, final int height) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_SCISSOR_BOX, GL11.GL_SCISSOR_BIT)) {
            return;
        }
        indexedState.onScissorBoxIndexed(index, x, y, width, height);
        if (index == 0) {
            scissorBox[0] = x;
            scissorBox[1] = y;
            scissorBox[2] = width;
            scissorBox[3] = height;
            scissorBoxValid = true;
        }
    }

    public void onScissorIndexed(final int index, final @Nullable IntBuffer v) {
        if (v == null || v.remaining() < 4) {
            return;
        }
        final int pos = v.position();
        onScissorIndexed(index, v.get(pos), v.get(pos + 1), v.get(pos + 2), v.get(pos + 3));
    }

    public void onScissorArray(final int first, final @Nullable IntBuffer v) {
        if (v == null) {
            return;
        }
        final int count = v.remaining() / 4;
        final int base = v.position();
        for (int i = 0; i < count; i++) {
            final int off = base + i * 4;
            onScissorIndexed(first + i, v.get(off), v.get(off + 1), v.get(off + 2), v.get(off + 3));
        }
    }

    public void onBindTexture(final int target, final int texture) {
        final int auxSlot = auxTexTargetSlot(target);
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(LIST_SIDE_TEX2D_BINDING, GL11.GL_TEXTURE_BIT);
            } else if (auxSlot >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_AUX_TEX_BINDING, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (texture != 0) {
            addTextureName(texture);
            if (target == GL11.GL_TEXTURE_2D) {
                markTexture2d(texture);
            } else {
                markNon2dTexture(texture, auxSlot);
            }
        }
        if (target == GL11.GL_TEXTURE_2D) {
            if (!activeTextureValid) {
                texture2dBindingValidMask = 0;
                return;
            }
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                texture2dBinding[unit] = texture;
                final int bit = 1 << unit;
                texture2dBindingValidMask |= bit;
            }
            return;
        }
        if (auxSlot >= 0) {
            if (!activeTextureValid) {
                auxTextureValidMask[auxSlot] = 0;
                return;
            }
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                auxTextureBindings[auxSlot][unit] = texture;
                auxTextureValidMask[auxSlot] |= (1 << unit);
            }
        }
    }

    public void onBindTextureUnit(final int unit, final int texture) {
        if (texture < 0) {
            return;
        }
        if (texture > 0) {
            addTextureName(texture);
        }
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            return;
        }
        final int bit = 1 << unit;
        if (texture == 0) {
            // 按 OpenGL 4.4/4.5 规范，将 0 绑定至纹理单元会解绑该单元上的全部目标。
            texture2dBinding[unit] = 0;
            texture2dBindingValidMask |= bit;
            for (int t = 0; t < AUX_TEX_COUNT; t++) {
                auxTextureBindings[t][unit] = 0;
                auxTextureValidMask[t] |= bit;
            }
            return;
        }
        if (isKnownTexture2d(texture) || BridgeSupport.isSharedTexture2d(texture)) {
            markTexture2d(texture);
            texture2dBinding[unit] = texture;
            texture2dBindingValidMask |= bit;
            return;
        }
        if (isKnownNon2dTexture(texture)) {
            // 已知非 2D 纹理（如 TEXTURE_BUFFER、TEXTURE_3D、CUBE_MAP）不改变该单元的 TEXTURE_2D 绑定。
            final int auxSlot = knownAuxTexSlots != null ? knownAuxTexSlots.get(texture) : -1;
            if (auxSlot >= 0) {
                auxTextureBindings[auxSlot][unit] = texture;
                auxTextureValidMask[auxSlot] |= bit;
            } else {
                final int clearBit = ~bit;
                for (int t = 0; t < AUX_TEX_COUNT; t++) {
                    auxTextureValidMask[t] &= clearBit;
                }
            }
            return;
        }
        final int clearBit = ~bit;
        texture2dBindingValidMask &= clearBit;
        for (int t = 0; t < AUX_TEX_COUNT; t++) {
            auxTextureValidMask[t] &= clearBit;
        }
    }

    public void onBindTextures(final int first, final int count, final @Nullable IntBuffer textures) {
        if (count <= 0) {
            return;
        }
        final int base = textures != null ? textures.position() : 0;
        final int limit = textures != null ? textures.limit() : 0;
        for (int i = 0; i < count; i++) {
            final int tex = (textures != null && base + i < limit) ? textures.get(base + i) : 0;
            onBindTextureUnit(first + i, tex);
        }
    }

    public void onBindTextures(final int first, final int @Nullable [] textures) {
        if (textures == null || textures.length == 0) {
            return;
        }
        for (int i = 0; i < textures.length; i++) {
            onBindTextureUnit(first + i, textures[i]);
        }
    }

    public void onBindMultiTexture(final int texunit, final int target, final int texture) {
        final int unit = texunit - GL13.GL_TEXTURE0;
        final int auxSlot = auxTexTargetSlot(target);
        if (texture > 0) {
            addTextureName(texture);
            if (target == GL11.GL_TEXTURE_2D) {
                markTexture2d(texture);
            } else {
                markNon2dTexture(texture, auxSlot);
            }
        }
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            return;
        }
        final int bit = 1 << unit;
        if (target == GL11.GL_TEXTURE_2D) {
            texture2dBinding[unit] = texture;
            texture2dBindingValidMask |= bit;
        } else if (auxSlot >= 0) {
            auxTextureBindings[auxSlot][unit] = texture;
            auxTextureValidMask[auxSlot] |= bit;
        }
    }

    public void onBindSampler(final int unit, final int sampler) {
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
            samplerBindings[unit] = sampler;
            samplerBindingValidMask |= (1 << unit);
        }
    }

    public void onBindSamplers(final int first, final int count, final @Nullable IntBuffer samplers) {
        if (first < 0 || count <= 0) {
            return;
        }
        if (samplers == null) {
            for (int i = 0; i < count; i++) {
                onBindSampler(first + i, 0);
            }
            return;
        }
        final int base = samplers.position();
        final int avail = samplers.remaining();
        for (int i = 0; i < count; i++) {
            final int unit = first + i;
            if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                if (i < avail) {
                    samplerBindings[unit] = samplers.get(base + i);
                    samplerBindingValidMask |= (1 << unit);
                } else {
                    samplerBindingValidMask &= ~(1 << unit);
                }
            }
        }
    }

    public void onBindImageTexture(final int unit, final int texture, final int level, final boolean layered,
                                   final int layer, final int access, final int format) {
        indexedState.onBindImageTexture(unit, texture, level, layered, layer, access, format);
    }

    public void onBindImageTextures(final int first, final int count, final @Nullable IntBuffer textures) {
        indexedState.onBindImageTextures(first, count, textures, tex -> {
            final int[] params = texLevel0Params.get(tex);
            return params != null ? params[2] : 0;
        }, this::knownImageLayeredState);
    }

    private int knownImageLayeredState(final int texture) {
        if (texture <= 0) {
            return -1;
        }
        if (isKnownTexture2d(texture)) {
            return 0;
        }
        if (isKnownNon2dTexture(texture) && knownAuxTexSlots != null && knownAuxTexSlots.containsKey(texture)) {
            final int slot = knownAuxTexSlots.get(texture);
            return (slot == AUX_TEX_3D || slot == AUX_TEX_CUBE_MAP || slot == AUX_TEX_2D_ARRAY) ? 1 : 0;
        }
        return -1;
    }

    public void onDeleteSampler(final int sampler) {
        if (sampler <= 0) {
            return;
        }
        for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
            if ((samplerBindingValidMask & (1 << unit)) != 0 && samplerBindings[unit] == sampler) {
                samplerBindings[unit] = 0;
            }
        }
    }

    public void onDeleteSamplers(final @Nullable IntBuffer samplers) {
        if (samplers == null) {
            return;
        }
        for (int i = samplers.position(); i < samplers.limit(); i++) {
            onDeleteSampler(samplers.get(i));
        }
    }

    public void onDeleteTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        removeTextureName(texture);
        clearTextureTarget(texture);
        texLevel0Params.remove(texture);
        fbConstantCache.clear();
        indexedState.onDeleteTexture(texture);
        for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
            final int bit = 1 << unit;
            if ((texture2dBindingValidMask & bit) != 0 && texture2dBinding[unit] == texture) {
                texture2dBinding[unit] = 0;
            }
            for (int t = 0; t < AUX_TEX_COUNT; t++) {
                if ((auxTextureValidMask[t] & bit) != 0 && auxTextureBindings[t][unit] == texture) {
                    auxTextureBindings[t][unit] = 0;
                }
            }
        }
        for (int depth = 0; depth < attribDepth; depth++) {
            final AttribSnap snap = attribStack[depth];
            if ((snap.mask & GL11.GL_TEXTURE_BIT) == 0) {
                continue;
            }
            final int validMask = snap.texture2dBindingValidMask;
            if (validMask == 0) {
                continue;
            }
            for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
                final int bit = 1 << unit;
                if ((validMask & bit) != 0 && snap.texture2dBinding[unit] == texture) {
                    snap.texture2dBindingValidMask &= ~bit;
                }
            }
        }
    }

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
            texLevel0Params.put(bound, new int[] {width, height, internalformat});
            fbConstantCache.clear();
        }
    }

    public void onTexStorage2D(final int target, final int internalformat, final int width, final int height) {
        invalidateFramebufferConstantsAll();
        if (target == GL11.GL_TEXTURE_2D && width > 0 && height > 0) {
            onTexImage2D(target, 0, internalformat, width, height);
        }
    }

    public void onDirectTextureUploaded(final int texture, final int internalFormat,
                                        final int width, final int height) {
        if (texture <= 0) {
            return;
        }
        if (displayLists.isCompiling() && displayLists.isCompileOnly()) {
            return;
        }
        addTextureName(texture);
        markTexture2d(texture);
        texLevel0Params.put(texture, new int[] {width, height, internalFormat});
        fbConstantCache.clear();
    }

    public @Nullable Integer getTexLevelParam(final int target, final int level, final int pname) {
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
            case GL11.GL_TEXTURE_WIDTH :
                return params[0];
            case GL11.GL_TEXTURE_HEIGHT :
                return params[1];
            case GL11.GL_TEXTURE_INTERNAL_FORMAT :
                return params[2];
            case GL11.GL_TEXTURE_BORDER :
                return 0;
            default :
                return null;
        }
    }

    public void onMatrixMode(final int mode) {
        if (displayLists.isCompiling()) {
            if (mode == GL11.GL_TEXTURE) {
                compilingListSwitchedToTextureMode = true;
            }
            if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_MATRIX_MODE, GL11.GL_TRANSFORM_BIT)) {
                return;
            }
        }
        matrixMode = mode;
        matrixModeValid = true;
    }

    public void onEnable(final int cap) {
        if (cap == GL11.GL_TEXTURE_2D) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            setActiveTex2dEnabled(true);
            return;
        }
        final int texGenIdx = GlCapRegistry.texGenIndex(cap);
        if (texGenIdx >= 0) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            setActiveTexGenEnabled(texGenIdx, true);
            return;
        }
        final int bit = GlCapRegistry.bitIndexOf(cap);
        if (displayLists.isCompiling()) {
            if (bit >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GlCapRegistry.pushAttribMaskOfBit(bit));
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (bit >= 0) {
            final long mask = 1L << bit;
            capEnabledBits |= mask;
            capValidBits |= mask;
            if (cap == GL11.GL_BLEND) {
                indexedState.onBroadcastBlendEnabled(true);
            } else if (cap == GL11.GL_SCISSOR_TEST) {
                indexedState.onBroadcastScissorEnabled(true);
            }
        }
    }

    public void onDisable(final int cap) {
        if (cap == GL11.GL_TEXTURE_2D) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            setActiveTex2dEnabled(false);
            return;
        }
        final int texGenIdx = GlCapRegistry.texGenIndex(cap);
        if (texGenIdx >= 0) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            setActiveTexGenEnabled(texGenIdx, false);
            return;
        }
        final int bit = GlCapRegistry.bitIndexOf(cap);
        if (displayLists.isCompiling()) {
            if (bit >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GlCapRegistry.pushAttribMaskOfBit(bit));
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (bit >= 0) {
            final long mask = 1L << bit;
            capEnabledBits &= ~mask;
            capValidBits |= mask;
            if (cap == GL11.GL_BLEND) {
                indexedState.onBroadcastBlendEnabled(false);
            } else if (cap == GL11.GL_SCISSOR_TEST) {
                indexedState.onBroadcastScissorEnabled(false);
            }
        }
    }

    public void onEnablei(final int cap, final int index) {
        onIndexedCapability(cap, index, true);
    }

    public void onDisablei(final int cap, final int index) {
        onIndexedCapability(cap, index, false);
    }

    private void onIndexedCapability(final int cap, final int index, final boolean enabled) {
        final int bit = GlCapRegistry.bitIndexOf(cap);
        if (displayLists.isCompiling()) {
            if (bit >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GlCapRegistry.pushAttribMaskOfBit(bit));
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_BLEND) {
            indexedState.onEnableDisableBlendIndexed(index, enabled);
            if (index == 0) {
                final long mask = GlCapRegistry.CAP_MASK_BLEND;
                capEnabledBits = enabled ? (capEnabledBits | mask) : (capEnabledBits & ~mask);
                capValidBits |= mask;
            }
            return;
        }
        if (cap == GL11.GL_SCISSOR_TEST) {
            indexedState.onEnableDisableScissorIndexed(index, enabled);
            if (index == 0 && bit >= 0) {
                final long mask = 1L << bit;
                capEnabledBits = enabled ? (capEnabledBits | mask) : (capEnabledBits & ~mask);
                capValidBits |= mask;
            }
            return;
        }
        invalidateCap(cap);
    }

    public void invalidateCap(final int cap) {
        if (cap == GL11.GL_TEXTURE_2D) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            tex2dEnabledValidMask = 0;
            return;
        }
        final int texGenIdx = GlCapRegistry.texGenIndex(cap);
        if (texGenIdx >= 0) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            texGenValidMask[texGenIdx] = 0;
            return;
        }
        final int bit = GlCapRegistry.bitIndexOf(cap);
        if (displayLists.isCompiling()) {
            if (bit >= 0) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GlCapRegistry.pushAttribMaskOfBit(bit));
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (bit >= 0) {
            final long mask = 1L << bit;
            capValidBits &= ~mask;
            if (cap == GL11.GL_BLEND) {
                indexedState.invalidateBlendEnabledAll();
            } else if (cap == GL11.GL_SCISSOR_TEST) {
                indexedState.invalidateScissorEnabledAll();
            }
        }
    }

    private void setActiveTex2dEnabled(final boolean enabled) {
        if (!activeTextureValid) {
            tex2dEnabledValidMask = 0;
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
        } else {
            tex2dEnabledValidMask &= 1;
        }
    }

    private void setActiveTexGenEnabled(final int genIdx, final boolean enabled) {
        if (!activeTextureValid) {
            texGenValidMask[genIdx] = 0;
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            texGenValidMask[genIdx] = 0;
            return;
        }
        final int bit = 1 << unit;
        if (enabled) {
            texGenEnabledMask[genIdx] |= bit;
        } else {
            texGenEnabledMask[genIdx] &= ~bit;
        }
        texGenValidMask[genIdx] |= bit;
    }

    public void onTexEnv(final int target, final int pname, final int param) {
        if (target != GL11.GL_TEXTURE_ENV) {
            return;
        }
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT)) {
            return;
        }
        if (!activeTextureValid) {
            texEnvValidMask = 0;
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            texEnvValidMask = 0;
            return;
        }
        final int bit = 1 << unit;
        if (pname == GL11.GL_TEXTURE_ENV_MODE && param == GL11.GL_MODULATE) {
            texEnvNonDefaultMask &= ~bit;
        } else {
            texEnvNonDefaultMask |= bit;
        }
        texEnvValidMask |= bit;
    }

    public void onTexEnvBuffer(final int target, final int pname) {
        if (target != GL11.GL_TEXTURE_ENV) {
            return;
        }
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT)) {
            return;
        }
        if (!activeTextureValid) {
            texEnvValidMask = 0;
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            texEnvValidMask = 0;
            return;
        }
        final int bit = 1 << unit;
        texEnvNonDefaultMask |= bit;
        texEnvValidMask |= bit;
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
        indexedState.onBroadcastBlendFunc(sfactor, dfactor, sfactor, dfactor);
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
        indexedState.onBroadcastBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public void onBlendFunci(final int buf, final int src, final int dst) {
        onBlendFuncSeparatei(buf, src, dst, src, dst);
    }

    public void onBlendFuncSeparatei(final int buf, final int srcRgb, final int dstRgb,
                                     final int srcAlpha, final int dstAlpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        indexedState.onBlendFuncIndexed(buf, srcRgb, dstRgb, srcAlpha, dstAlpha);
        if (buf == 0) {
            blendSrcRgb = srcRgb;
            blendDstRgb = dstRgb;
            blendSrcAlpha = srcAlpha;
            blendDstAlpha = dstAlpha;
            blendFuncValidMask = BLEND_FUNC_ALL_VALID;
        }
    }

    public void invalidateBlendFunc() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendFuncValidMask = 0;
        indexedState.invalidateBlendFuncAll();
    }

    public void onBlendEquation(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationRgb = mode;
        blendEquationAlpha = mode;
        blendEquationValidMask = BLEND_EQ_ALL_VALID;
        indexedState.onBroadcastBlendEquation(mode, mode);
    }

    public void onBlendEquationSeparate(final int modeRgb, final int modeAlpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationRgb = modeRgb;
        blendEquationAlpha = modeAlpha;
        blendEquationValidMask = BLEND_EQ_ALL_VALID;
        indexedState.onBroadcastBlendEquation(modeRgb, modeAlpha);
    }

    public void onBlendEquationi(final int buf, final int mode) {
        onBlendEquationSeparatei(buf, mode, mode);
    }

    public void onBlendEquationSeparatei(final int buf, final int modeRgb, final int modeAlpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        indexedState.onBlendEquationIndexed(buf, modeRgb, modeAlpha);
        if (buf == 0) {
            blendEquationRgb = modeRgb;
            blendEquationAlpha = modeAlpha;
            blendEquationValidMask = BLEND_EQ_ALL_VALID;
        }
    }

    public void invalidateBlendEquation() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationValidMask = 0;
        indexedState.invalidateBlendEquationAll();
    }

    public void onBlendColor(final float red, final float green, final float blue, final float alpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_CLEAR_BLEND_COL, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendColor[0] = red;
        blendColor[1] = green;
        blendColor[2] = blue;
        blendColor[3] = alpha;
        blendColorValid = true;
    }

    public void onAlphaFunc(final int func, final float ref) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        alphaFunc = func;
        alphaRef = ref;
        alphaFuncValid = true;
        alphaRefValid = true;
    }

    public void onColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        colorMaskBits = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        colorMaskValid = true;
        indexedState.onBroadcastColorMask(colorMaskBits);
    }

    public void onColorMaski(final int buf, final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        final int bits = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        indexedState.onColorMaskIndexed(buf, bits);
        if (buf == 0) {
            colorMaskBits = bits;
            colorMaskValid = true;
        }
    }

    public void invalidateColorMask() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        colorMaskValid = false;
        indexedState.invalidateColorMaskAll();
    }

    public void onLogicOp(final int opcode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_SHADE_LOGIC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        logicOpMode = opcode;
        logicOpModeValid = true;
    }

    public void onClearColor(final float red, final float green, final float blue, final float alpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_CLEAR_BLEND_COL, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        clearColor[0] = red;
        clearColor[1] = green;
        clearColor[2] = blue;
        clearColor[3] = alpha;
        clearColorValid = true;
    }

    public void onClearDepth(final double depth) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DEPTH, GL11.GL_DEPTH_BUFFER_BIT)) {
            return;
        }
        clearDepth = Math.max(0.0, Math.min(1.0, depth));
        clearDepthValid = true;
    }

    public void onClearStencil(final int s) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        clearStencil = s;
        clearStencilValid = true;
    }

    public void onDepthMask(final boolean flag) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DEPTH, GL11.GL_DEPTH_BUFFER_BIT)) {
            return;
        }
        depthMask = flag;
        depthMaskValid = true;
    }

    public void onDepthFunc(final int func) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DEPTH, GL11.GL_DEPTH_BUFFER_BIT)) {
            return;
        }
        depthFunc = func;
        depthFuncValid = true;
    }

    public void onStencilFunc(final int func, final int ref, final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFunc = func;
        stencilRef = ref;
        stencilValueMask = mask;
        stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilBackFunc = func;
        stencilBackRef = ref;
        stencilBackValueMask = mask;
        stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;
    }

    public void onStencilFuncSeparate(final int face, final int func, final int ref, final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilFunc = func;
            stencilRef = ref;
            stencilValueMask = mask;
            stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackFunc = func;
            stencilBackRef = ref;
            stencilBackValueMask = mask;
            stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;
        }
    }

    public void invalidateStencilFunc() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFuncValidMask = 0;
        stencilBackFuncValidMask = 0;
    }

    public void onStencilOp(final int fail, final int zfail, final int zpass) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFail = fail;
        stencilPassDepthFail = zfail;
        stencilPassDepthPass = zpass;
        stencilOpValidMask = STENCIL_OP_ALL_VALID;
        stencilBackFail = fail;
        stencilBackPassDepthFail = zfail;
        stencilBackPassDepthPass = zpass;
        stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
    }

    public void onStencilOpSeparate(final int face, final int fail, final int zfail, final int zpass) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilFail = fail;
            stencilPassDepthFail = zfail;
            stencilPassDepthPass = zpass;
            stencilOpValidMask = STENCIL_OP_ALL_VALID;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackFail = fail;
            stencilBackPassDepthFail = zfail;
            stencilBackPassDepthPass = zpass;
            stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
        }
    }

    public void invalidateStencilOp() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilOpValidMask = 0;
        stencilBackOpValidMask = 0;
    }

    public void onStencilMask(final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilWriteMask = mask;
        stencilWriteMaskValid = true;
        stencilBackWriteMask = mask;
        stencilBackWriteMaskValid = true;
    }

    public void onStencilMaskSeparate(final int face, final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilWriteMask = mask;
            stencilWriteMaskValid = true;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackWriteMask = mask;
            stencilBackWriteMaskValid = true;
        }
    }

    public void invalidateStencilMask() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilWriteMaskValid = false;
        stencilBackWriteMaskValid = false;
    }

    public void onCullFace(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        cullFaceMode = mode;
        cullFaceModeValid = true;
    }

    public void onFrontFace(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        frontFace = mode;
        frontFaceValid = true;
    }

    public void onPolygonMode(final int face, final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        if (face == GL11.GL_FRONT_AND_BACK) {
            polygonModeFront = mode;
            polygonModeBack = mode;
            polygonModeValid = true;
        } else if (face == GL11.GL_FRONT) {
            polygonModeFront = mode;
            // 若背面原本已失效，继续保持失效避免误报
        } else if (face == GL11.GL_BACK) {
            polygonModeBack = mode;
        }
    }

    public void onPolygonOffset(final float factor, final float units) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        polygonOffsetFactor = factor;
        polygonOffsetUnits = units;
        polygonOffsetValid = true;
    }

    public void onLineWidth(final float width) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_LINE_POINT, GL11.GL_LINE_BIT)) {
            return;
        }
        if (width > 0.0f) {
            lineWidth = width;
            lineWidthValid = true;
        }
    }

    public void onPointSize(final float size) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_LINE_POINT, GL11.GL_POINT_BIT)) {
            return;
        }
        if (size > 0.0f) {
            pointSize = size;
            pointSizeValid = true;
        }
    }

    public void onShadeModel(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_SHADE_LOGIC, GL11.GL_LIGHTING_BIT)) {
            return;
        }
        shadeModel = mode;
        shadeModelValid = true;
    }

    /**
     * glPixelStorei 属于客户端像素存储状态，不编入显示列表。
     */
    public void onPixelStorei(final int pname, final int param) {
        final int slot = pixelStoreSlot(pname);
        if (slot < 0) {
            return;
        }
        pixelStoreValues[slot] = param;
        pixelStoreValidMask |= (1 << slot);
    }

    public void onBindBuffer(final int target, final int buffer) {
        switch (target) {
            case GL15.GL_ARRAY_BUFFER :
                arrayBufferBinding = buffer;
                arrayBufferBindingValid = true;
                break;
            case GL15.GL_ELEMENT_ARRAY_BUFFER :
                elementArrayBufferBinding = buffer;
                elementArrayBufferBindingValid = true;
                if (vertexArrayBindingValid) {
                    if (vertexArrayBinding == 0) {
                        vao0ElementArrayBuffer = buffer;
                        vao0ElementArrayBufferValid = true;
                    } else {
                        vaoElementArrayBindings.put(vertexArrayBinding, buffer);
                    }
                }
                break;
            case GL31.GL_UNIFORM_BUFFER :
                uniformBufferBinding = buffer;
                uniformBufferBindingValid = true;
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER :
                shaderStorageBufferBinding = buffer;
                shaderStorageBufferBindingValid = true;
                break;
            case GL21.GL_PIXEL_PACK_BUFFER :
                pixelPackBufferBinding = buffer;
                pixelPackBufferBindingValid = true;
                break;
            case GL21.GL_PIXEL_UNPACK_BUFFER :
                pixelUnpackBufferBinding = buffer;
                pixelUnpackBufferBindingValid = true;
                break;
            case GL31.GL_TEXTURE_BUFFER :
                textureBufferBinding = buffer;
                textureBufferBindingValid = true;
                break;
            case GL31.GL_COPY_READ_BUFFER :
                copyReadBufferBinding = buffer;
                copyReadBufferBindingValid = true;
                break;
            case GL31.GL_COPY_WRITE_BUFFER :
                copyWriteBufferBinding = buffer;
                copyWriteBufferBindingValid = true;
                break;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER :
                transformFeedbackBufferBinding = buffer;
                transformFeedbackBufferBindingValid = true;
                break;
            case GL42.GL_ATOMIC_COUNTER_BUFFER :
                atomicCounterBufferBinding = buffer;
                atomicCounterBufferBindingValid = true;
                break;
            case GL40.GL_DRAW_INDIRECT_BUFFER :
                drawIndirectBufferBinding = buffer;
                drawIndirectBufferBindingValid = true;
                break;
            case GL43.GL_DISPATCH_INDIRECT_BUFFER :
                dispatchIndirectBufferBinding = buffer;
                dispatchIndirectBufferBindingValid = true;
                break;
            case GL44.GL_QUERY_BUFFER :
                queryBufferBinding = buffer;
                queryBufferBindingValid = true;
                break;
            default :
                break;
        }
    }

    public void onBindBufferBase(final int target, final int index, final int buffer) {
        onBindBuffer(target, buffer);
        indexedState.onBindBufferBase(target, index, buffer);
    }

    public void onBindBufferRange(final int target, final int index, final int buffer,
                                  final long offset, final long size) {
        onBindBuffer(target, buffer);
        indexedState.onBindBufferRange(target, index, buffer, offset, size);
    }

    public void onBindBufferOffset(final int target, final int index, final int buffer, final long offset) {
        onBindBuffer(target, buffer);
        indexedState.onBindBufferOffset(target, index, buffer, offset);
    }

    public void onBindBuffersBase(final int target, final int first, final int count, final IntBuffer buffers) {
        // 按 OpenGL 4.4 规范，glBindBuffersBase 仅更新索引槽位，不修改 generic binding。
        indexedState.onBindBuffersBase(target, first, count, buffers);
    }

    public void onBindBuffersRange(final int target, final int first, final int count,
                                   final int @Nullable [] buffers, final long @Nullable [] offsets,
                                   final long @Nullable [] sizes) {
        indexedState.onBindBuffersRange(target, first, count, buffers, offsets, sizes);
    }

    public void onDeleteBuffer(final int buffer) {
        if (buffer <= 0) {
            return;
        }
        if (arrayBufferBindingValid && arrayBufferBinding == buffer) {
            arrayBufferBinding = 0;
        }
        if (elementArrayBufferBindingValid && elementArrayBufferBinding == buffer) {
            elementArrayBufferBinding = 0;
            if (vertexArrayBindingValid) {
                if (vertexArrayBinding == 0) {
                    vao0ElementArrayBuffer = 0;
                    vao0ElementArrayBufferValid = true;
                } else {
                    vaoElementArrayBindings.put(vertexArrayBinding, 0);
                }
            }
        }
        if ((!vertexArrayBindingValid || vertexArrayBinding != 0)
                && vao0ElementArrayBufferValid && vao0ElementArrayBuffer == buffer) {
            vao0ElementArrayBufferValid = false;
        }
        if (!vaoElementArrayBindings.isEmpty()) {
            final int activeVao = vertexArrayBindingValid ? vertexArrayBinding : -1;
            final ObjectIterator<Int2IntOpenHashMap.Entry> it = vaoElementArrayBindings.int2IntEntrySet()
                    .fastIterator();
            while (it.hasNext()) {
                final Int2IntOpenHashMap.Entry entry = it.next();
                if (entry.getIntKey() != activeVao && entry.getIntValue() == buffer) {
                    it.remove();
                }
            }
        }
        if (uniformBufferBindingValid && uniformBufferBinding == buffer) {
            uniformBufferBinding = 0;
        }
        if (shaderStorageBufferBindingValid && shaderStorageBufferBinding == buffer) {
            shaderStorageBufferBinding = 0;
        }
        if (pixelPackBufferBindingValid && pixelPackBufferBinding == buffer) {
            pixelPackBufferBinding = 0;
        }
        if (pixelUnpackBufferBindingValid && pixelUnpackBufferBinding == buffer) {
            pixelUnpackBufferBinding = 0;
        }
        if (textureBufferBindingValid && textureBufferBinding == buffer) {
            textureBufferBinding = 0;
        }
        if (copyReadBufferBindingValid && copyReadBufferBinding == buffer) {
            copyReadBufferBinding = 0;
        }
        if (copyWriteBufferBindingValid && copyWriteBufferBinding == buffer) {
            copyWriteBufferBinding = 0;
        }
        if (transformFeedbackBufferBindingValid && transformFeedbackBufferBinding == buffer) {
            transformFeedbackBufferBinding = 0;
        }
        if (atomicCounterBufferBindingValid && atomicCounterBufferBinding == buffer) {
            atomicCounterBufferBinding = 0;
        }
        if (drawIndirectBufferBindingValid && drawIndirectBufferBinding == buffer) {
            drawIndirectBufferBinding = 0;
        }
        if (dispatchIndirectBufferBindingValid && dispatchIndirectBufferBinding == buffer) {
            dispatchIndirectBufferBinding = 0;
        }
        if (queryBufferBindingValid && queryBufferBinding == buffer) {
            queryBufferBinding = 0;
        }
        indexedState.onDeleteBuffer(buffer);
    }

    public void onGenVertexArray(final int vao) {
        if (vao > 0) {
            vaoElementArrayBindings.put(vao, 0);
        }
    }

    public void onVertexArrayElementBuffer(final int vao, final int buffer) {
        if (vao == 0) {
            vao0ElementArrayBuffer = buffer;
            vao0ElementArrayBufferValid = true;
            if (vertexArrayBindingValid && vertexArrayBinding == 0) {
                elementArrayBufferBinding = buffer;
                elementArrayBufferBindingValid = true;
            }
            return;
        }
        if (vao > 0) {
            vaoElementArrayBindings.put(vao, buffer);
            if (vertexArrayBindingValid && vertexArrayBinding == vao) {
                elementArrayBufferBinding = buffer;
                elementArrayBufferBindingValid = true;
            }
        }
    }

    public void onBindVertexArray(final int vao) {
        final boolean changed = !vertexArrayBindingValid || vertexArrayBinding != vao;
        vertexArrayBinding = vao;
        vertexArrayBindingValid = true;
        if (!changed) {
            return;
        }
        if (vao == 0) {
            if (vao0ElementArrayBufferValid) {
                elementArrayBufferBinding = vao0ElementArrayBuffer;
                elementArrayBufferBindingValid = true;
            } else {
                elementArrayBufferBindingValid = false;
            }
            return;
        }
        final int knownEbo = vaoElementArrayBindings.get(vao);
        if (knownEbo >= 0) {
            elementArrayBufferBinding = knownEbo;
            elementArrayBufferBindingValid = true;
        } else {
            elementArrayBufferBindingValid = false;
        }
    }

    public void onDeleteVertexArray(final int vao) {
        if (vao <= 0) {
            return;
        }
        vaoElementArrayBindings.remove(vao);
        if (vertexArrayBindingValid && vertexArrayBinding == vao) {
            vertexArrayBinding = 0;
            if (vao0ElementArrayBufferValid) {
                elementArrayBufferBinding = vao0ElementArrayBuffer;
                elementArrayBufferBindingValid = true;
            } else {
                elementArrayBufferBindingValid = false;
            }
        }
    }

    public void onDeleteVertexArrays(final @Nullable IntBuffer arrays) {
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
                drawBufferValid = false;
            }
        } else if (target == GL30.GL_DRAW_FRAMEBUFFER) {
            final boolean drawChanged = !drawFramebufferBindingValid || drawFramebufferBinding != framebuffer;
            drawFramebufferBinding = framebuffer;
            drawFramebufferBindingValid = true;
            if (drawChanged) {
                drawBufferValid = false;
            }
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            readFramebufferBinding = framebuffer;
            readFramebufferBindingValid = true;
        }
    }

    public void onDeleteFramebuffer(final int framebuffer) {
        if (framebuffer <= 0) {
            return;
        }
        invalidateFramebufferConstants(framebuffer);
        if (drawFramebufferBindingValid && drawFramebufferBinding == framebuffer) {
            drawFramebufferBinding = 0;
            drawBufferValid = false;
        }
        if (readFramebufferBindingValid && readFramebufferBinding == framebuffer) {
            readFramebufferBinding = 0;
        }
    }

    public void onDeleteFramebuffers(final @Nullable IntBuffer framebuffers) {
        if (framebuffers == null) {
            return;
        }
        for (int i = framebuffers.position(); i < framebuffers.limit(); i++) {
            onDeleteFramebuffer(framebuffers.get(i));
        }
    }

    /**
     * FBO 附件发生变更时清除该 FBO 缓存的位深与采样数常量。
     */
    public void onFramebufferAttachmentChanged(final int target) {
        if (target == GL30.GL_FRAMEBUFFER || target == GL30.GL_DRAW_FRAMEBUFFER) {
            if (drawFramebufferBindingValid) {
                invalidateFramebufferConstants(drawFramebufferBinding);
            } else {
                fbConstantCache.clear();
            }
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            if (readFramebufferBindingValid) {
                invalidateFramebufferConstants(readFramebufferBinding);
            } else {
                fbConstantCache.clear();
            }
        }
    }

    private void invalidateFramebufferConstants(final int fbo) {
        if (fbConstantCache.isEmpty()) {
            return;
        }
        final LongIterator it = fbConstantCache.keySet().iterator();
        while (it.hasNext()) {
            if ((int) (it.nextLong() >>> 32) == fbo) {
                it.remove();
            }
        }
    }

    /**
     * FBO 附件存储或参数发生变更时清除全部帧缓冲位深与采样数缓存。
     */
    public void invalidateFramebufferConstantsAll() {
        fbConstantCache.clear();
    }

    public void onBindRenderbuffer(final int target, final int renderbuffer) {
        if (target == GL30.GL_RENDERBUFFER) {
            renderbufferBinding = renderbuffer;
            renderbufferBindingValid = true;
        }
    }

    public void onDeleteRenderbuffer(final int renderbuffer) {
        if (renderbuffer <= 0) {
            return;
        }
        fbConstantCache.clear();
        if (renderbufferBindingValid && renderbufferBinding == renderbuffer) {
            renderbufferBinding = 0;
        }
    }

    public void onDeleteRenderbuffers(final @Nullable IntBuffer renderbuffers) {
        if (renderbuffers == null) {
            return;
        }
        for (int i = renderbuffers.position(); i < renderbuffers.limit(); i++) {
            onDeleteRenderbuffer(renderbuffers.get(i));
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        identity(stack, activeMatrixTopOffset(mode));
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final int top = activeMatrixTopOffset(mode);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final float[] operand = matrixOperandScratch;
        final int position = matrix.position();
        for (int i = 0; i < 16; i++) {
            operand[i] = matrix.get(position + i);
        }
        multiplyInPlace(stack, activeMatrixTopOffset(mode), operand);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final int top = activeMatrixTopOffset(mode);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final float[] operand = matrixOperandScratch;
        final int position = matrix.position();
        for (int i = 0; i < 16; i++) {
            operand[i] = (float) matrix.get(position + i);
        }
        multiplyInPlace(stack, activeMatrixTopOffset(mode), operand);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final int top = activeMatrixTopOffset(mode);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final int top = activeMatrixTopOffset(mode);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final double nx = x / length;
        final double ny = y / length;
        final double nz = z / length;
        final double radians = Math.toRadians(angleDegrees);
        final double c = Math.cos(radians);
        final double s = Math.sin(radians);
        final double t = 1.0 - c;
        final float[] rotation = matrixOperandScratch;
        Arrays.fill(rotation, 0.0f);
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
        multiplyInPlace(stack, activeMatrixTopOffset(mode), rotation);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final float[] ortho = matrixOperandScratch;
        Arrays.fill(ortho, 0.0f);
        ortho[0] = (float) (2.0 / (right - left));
        ortho[5] = (float) (2.0 / (top - bottom));
        ortho[10] = (float) (-2.0 / (zFar - zNear));
        ortho[12] = (float) (-(right + left) / (right - left));
        ortho[13] = (float) (-(top + bottom) / (top - bottom));
        ortho[14] = (float) (-(zFar + zNear) / (zFar - zNear));
        ortho[15] = 1.0f;
        multiplyInPlace(stack, activeMatrixTopOffset(mode), ortho);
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
        final float[] stack = activeMatrixStackForWrite(mode);
        if (stack == null) {
            return;
        }
        final float[] frustum = matrixOperandScratch;
        Arrays.fill(frustum, 0.0f);
        frustum[0] = (float) ((2.0 * zNear) / (right - left));
        frustum[5] = (float) ((2.0 * zNear) / (top - bottom));
        frustum[8] = (float) ((right + left) / (right - left));
        frustum[9] = (float) ((top + bottom) / (top - bottom));
        frustum[10] = (float) (-(zFar + zNear) / (zFar - zNear));
        frustum[11] = -1.0f;
        frustum[14] = (float) ((-2.0 * zFar * zNear) / (zFar - zNear));
        multiplyInPlace(stack, activeMatrixTopOffset(mode), frustum);
    }

    public void onNewList(final int list, final int mode) {
        compilingListSwitchedToTextureMode = false;
        displayLists.beginList(list, mode);
    }

    public void onEndList() {
        compilingListSwitchedToTextureMode = false;
        displayLists.finishList(0, LIST_SIDE_ATTRIB_UNPAIRED);
    }

    public void onDeleteLists(final int list, final int range) {
        displayLists.deleteLists(list, range);
    }

    public void onListBase(final int base) {
        displayLists.setListBase(base);
    }

    public void onCallList() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_ALL, 0)) {
            return;
        }
        invalidateByListSideEffects(LIST_SIDE_ALL);
    }

    public void onCallList(final int list) {
        if (list == 0) {
            return;
        }
        final Integer recorded = displayLists.recordedEffects(list);
        int effects = recorded != null ? recorded : LIST_SIDE_ALL;
        if (displayLists.isCompiling()
                && compilingListSwitchedToTextureMode
                && (effects & LIST_SIDE_MATRICES) != 0) {
            effects |= LIST_SIDE_TEX_MATRIX;
        }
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
        if (!displayLists.isCompiling()) {
            return false;
        }
        final int effect = compilingListSwitchedToTextureMode
                ? (LIST_SIDE_MATRICES | LIST_SIDE_TEX_MATRIX)
                : LIST_SIDE_MATRICES;
        return displayLists.recordAndCheckCompileOnly(effect, 0);
    }

    private void invalidateByListSideEffects(final int effects) {
        if (effects == 0) {
            return;
        }
        final int mask = (effects & LIST_SIDE_ATTRIB_UNPAIRED) != 0 ? LIST_SIDE_ALL : effects;
        if ((effects & LIST_SIDE_ATTRIB_UNPAIRED) != 0) {
            attribStackDepthValid = false;
        }
        final boolean listChangedActiveTex = (mask & LIST_SIDE_ACTIVE_TEXTURE) != 0;
        final int activeUnitBeforeInvalidate = (!listChangedActiveTex && activeTextureValid)
                ? (activeTexture - GL13.GL_TEXTURE0)
                : -1;
        if (listChangedActiveTex) {
            activeTextureValid = false;
        }
        if ((mask & LIST_SIDE_TEX2D_BINDING) != 0) {
            if (activeUnitBeforeInvalidate >= 0 && activeUnitBeforeInvalidate < MAX_TEXTURE_UNITS) {
                texture2dBindingValidMask &= ~(1 << activeUnitBeforeInvalidate);
            } else {
                texture2dBindingValidMask = 0;
            }
        }
        if ((mask & LIST_SIDE_AUX_TEX_BINDING) != 0) {
            if (activeUnitBeforeInvalidate >= 0 && activeUnitBeforeInvalidate < MAX_TEXTURE_UNITS) {
                final int clearBit = ~(1 << activeUnitBeforeInvalidate);
                for (int t = 0; t < AUX_TEX_COUNT; t++) {
                    auxTextureValidMask[t] &= clearBit;
                }
            } else {
                Arrays.fill(auxTextureValidMask, 0);
            }
        }
        if ((mask & LIST_SIDE_DRAW_BUFFER) != 0) {
            drawBufferValid = false;
        }
        if ((mask & LIST_SIDE_VIEWPORT) != 0) {
            viewportValid = false;
            depthRangeValid = false;
            indexedState.invalidateViewportsAll();
            indexedState.invalidateDepthRangesAll();
        }
        final boolean enteredTextureOrUnknownMode = !matrixModeValid || matrixMode == GL11.GL_TEXTURE;
        if ((mask & LIST_SIDE_MATRIX_MODE) != 0) {
            matrixModeValid = false;
        }
        if ((mask & LIST_SIDE_MATRICES) != 0) {
            matrixStackDepthValid = false;
            matrixValidMask[MODE_MODELVIEW] = 0L;
            matrixValidMask[MODE_PROJECTION] = 0L;
            if (enteredTextureOrUnknownMode || (mask & LIST_SIDE_TEX_MATRIX) != 0) {
                invalidateAllTextureMatrices();
                texMatrixDepthValidMask = 0;
            }
        } else if ((mask & LIST_SIDE_TEX_MATRIX) != 0) {
            invalidateAllTextureMatrices();
            texMatrixDepthValidMask = 0;
        }
        if ((mask & LIST_SIDE_TEX_ENV) != 0) {
            texEnvValidMask = 0;
        }
        if ((mask & LIST_SIDE_CAPS) != 0) {
            tex2dEnabledValidMask = 0;
            Arrays.fill(texGenValidMask, 0);
            capValidBits = 0L;
            indexedState.invalidateBlendEnabledAll();
            indexedState.invalidateScissorEnabledAll();
        }
        if ((mask & LIST_SIDE_BLEND_EQ) != 0) {
            blendEquationValidMask = 0;
            indexedState.invalidateBlendEquationAll();
        }
        if ((mask & LIST_SIDE_BLEND_FUNC) != 0) {
            blendFuncValidMask = 0;
            indexedState.invalidateBlendFuncAll();
        }
        if ((mask & LIST_SIDE_ALPHA_FUNC) != 0) {
            alphaFuncValid = false;
            alphaRefValid = false;
        }
        if ((mask & LIST_SIDE_COLOR_MASK) != 0) {
            colorMaskValid = false;
            indexedState.invalidateColorMaskAll();
        }
        if ((mask & LIST_SIDE_SCISSOR_BOX) != 0) {
            scissorBoxValid = false;
            indexedState.invalidateScissorBoxesAll();
        }
        if ((mask & LIST_SIDE_DEPTH) != 0) {
            depthMaskValid = false;
            depthFuncValid = false;
            clearDepthValid = false;
        }
        if ((mask & LIST_SIDE_STENCIL) != 0) {
            stencilFuncValidMask = 0;
            stencilBackFuncValidMask = 0;
            stencilWriteMaskValid = false;
            stencilBackWriteMaskValid = false;
            stencilOpValidMask = 0;
            stencilBackOpValidMask = 0;
            clearStencilValid = false;
        }
        if ((mask & LIST_SIDE_POLYGON) != 0) {
            cullFaceModeValid = false;
            frontFaceValid = false;
            polygonModeValid = false;
            polygonOffsetValid = false;
        }
        if ((mask & LIST_SIDE_LINE_POINT) != 0) {
            lineWidthValid = false;
            pointSizeValid = false;
        }
        if ((mask & LIST_SIDE_SHADE_LOGIC) != 0) {
            shadeModelValid = false;
            logicOpModeValid = false;
        }
        if ((mask & LIST_SIDE_CLEAR_BLEND_COL) != 0) {
            blendColorValid = false;
            clearColorValid = false;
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
        if (mode == MODE_TEXTURE) {
            if (!activeTextureValid) {
                invalidateAllTextureMatrices();
                texMatrixDepthValidMask = 0;
                return;
            }
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
                return;
            }
            final int depth = texMatrixDepths[unit];
            if (depth >= MAX_MATRIX_STACK) {
                return;
            }
            final float[] stack = ensureTextureMatrixStack(unit);
            System.arraycopy(stack, (depth - 1) * 16, stack, depth * 16, 16);
            final boolean topValid = (texMatrixValidMask[unit] & (1L << (depth - 1))) != 0L;
            texMatrixDepths[unit] = depth + 1;
            setTopMatrixValid(MODE_TEXTURE, topValid);
            return;
        }
        final int depth = matrixDepths[mode];
        if (depth >= MAX_MATRIX_STACK) {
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
        if (mode == MODE_TEXTURE) {
            if (!activeTextureValid) {
                invalidateAllTextureMatrices();
                texMatrixDepthValidMask = 0;
                return;
            }
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < MAX_TEXTURE_UNITS && texMatrixDepths[unit] > 1) {
                texMatrixDepths[unit]--;
            }
            return;
        }
        if (matrixDepths[mode] > 1) {
            matrixDepths[mode]--;
        }
    }

    private void invalidateAllMatricesIfModeUnknown() {
        if (!matrixModeValid) {
            matrixStackDepthValid = false;
            matrixValidMask[MODE_MODELVIEW] = 0L;
            matrixValidMask[MODE_PROJECTION] = 0L;
            invalidateAllTextureMatrices();
            texMatrixDepthValidMask = 0;
        }
    }

    private void invalidateAllTextureMatrices() {
        Arrays.fill(texMatrixValidMask, 0L);
    }

    private int activeTextureUnitIndex() {
        if (!activeTextureValid) {
            return -1;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        return (unit >= 0 && unit < MAX_TEXTURE_UNITS) ? unit : -1;
    }

    private float[] ensureTextureMatrixStack(final int unit) {
        float[] stack = texMatrixStacks[unit];
        if (stack == null) {
            stack = new float[MAX_MATRIX_STACK * 16];
            identity(stack, 0);
            texMatrixStacks[unit] = stack;
        }
        return stack;
    }

    private float @Nullable [] activeMatrixStackForWrite(final int mode) {
        if (mode != MODE_TEXTURE) {
            return matrixStacks[mode];
        }
        if (!activeTextureValid) {
            invalidateAllTextureMatrices();
            return null;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            return null;
        }
        return ensureTextureMatrixStack(unit);
    }

    private int activeMatrixTopOffset(final int mode) {
        if (mode == MODE_TEXTURE) {
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            return (texMatrixDepths[unit] - 1) * 16;
        }
        return (matrixDepths[mode] - 1) * 16;
    }

    private boolean isTopMatrixValid(final int mode) {
        if (mode == MODE_TEXTURE) {
            final int unit = activeTextureUnitIndex();
            return unit >= 0 && (texMatrixValidMask[unit] & (1L << (texMatrixDepths[unit] - 1))) != 0L;
        }
        return (matrixValidMask[mode] & (1L << (matrixDepths[mode] - 1))) != 0L;
    }

    public boolean readModelViewPureTranslation2d(final float[] outTxTy) {
        if (!isTopMatrixValid(MODE_MODELVIEW)) {
            return false;
        }
        final float[] stack = matrixStacks[MODE_MODELVIEW];
        final int o = topOffset(MODE_MODELVIEW);
        if (stack[o] != 1.0f || stack[o + 1] != 0.0f || stack[o + 2] != 0.0f || stack[o + 3] != 0.0f
                || stack[o + 4] != 0.0f || stack[o + 5] != 1.0f || stack[o + 6] != 0.0f || stack[o + 7] != 0.0f
                || stack[o + 8] != 0.0f || stack[o + 9] != 0.0f || stack[o + 10] != 1.0f || stack[o + 11] != 0.0f
                || stack[o + 15] != 1.0f) {
            return false;
        }
        final float tx = stack[o + 12];
        final float ty = stack[o + 13];
        if (!Float.isFinite(tx) || !Float.isFinite(ty)) {
            return false;
        }
        outTxTy[0] = tx;
        outTxTy[1] = ty;
        return true;
    }

    public boolean isStandardUiOrthoProjection(final float uiWidth, final float uiHeight) {
        if (uiWidth <= 0.0f || uiHeight <= 0.0f || !isTopMatrixValid(MODE_PROJECTION)) {
            return false;
        }
        final float[] stack = matrixStacks[MODE_PROJECTION];
        final int o = topOffset(MODE_PROJECTION);
        if (stack[o + 1] != 0.0f || stack[o + 2] != 0.0f || stack[o + 3] != 0.0f
                || stack[o + 4] != 0.0f || stack[o + 6] != 0.0f || stack[o + 7] != 0.0f
                || stack[o + 8] != 0.0f || stack[o + 9] != 0.0f || stack[o + 11] != 0.0f
                || stack[o + 15] != 1.0f) {
            return false;
        }
        final float expectedScaleX = 2.0f / uiWidth;
        final float expectedScaleY = 2.0f / uiHeight;
        return Math.abs(stack[o] - expectedScaleX) <= expectedScaleX * 1.0e-3f
                && Math.abs(stack[o + 5] - expectedScaleY) <= expectedScaleY * 1.0e-3f
                && Math.abs(stack[o + 12] + 1.0f) <= 1.0e-3f
                && Math.abs(stack[o + 13] + 1.0f) <= 1.0e-3f;
    }

    private void setTopMatrixValid(final int mode, final boolean valid) {
        if (mode == MODE_TEXTURE) {
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            final long bit = 1L << (texMatrixDepths[unit] - 1);
            if (valid) {
                texMatrixValidMask[unit] |= bit;
            } else {
                texMatrixValidMask[unit] &= ~bit;
            }
            return;
        }
        final long bit = 1L << (matrixDepths[mode] - 1);
        if (valid) {
            matrixValidMask[mode] |= bit;
        } else {
            matrixValidMask[mode] &= ~bit;
        }
    }

    public void onPushAttrib(final int mask) {
        if (displayLists.isCompiling()) {
            displayLists.pushAttrib(mask, LIST_SIDE_ATTRIB_UNPAIRED);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth >= MAX_ATTRIB_STACK) {
            return;
        }
        final AttribSnap snap = attribStack[attribDepth++];
        snap.mask = mask;

        if ((mask & GL11.GL_VIEWPORT_BIT) != 0) {
            snap.viewportValid = viewportValid;
            if (viewportValid) {
                System.arraycopy(viewport, 0, snap.viewport, 0, 4);
            }
            snap.depthRangeValid = depthRangeValid;
            snap.depthRangeNear = depthRangeNear;
            snap.depthRangeFar = depthRangeFar;
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            snap.scissorBoxValid = scissorBoxValid;
            if (scissorBoxValid) {
                System.arraycopy(scissorBox, 0, snap.scissorBox, 0, 4);
            }
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            snap.matrixMode = matrixMode;
            snap.matrixModeValid = matrixModeValid;
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            snap.activeTexture = activeTexture;
            snap.activeTextureValid = activeTextureValid;
            System.arraycopy(texture2dBinding, 0, snap.texture2dBinding, 0, MAX_TEXTURE_UNITS);
            snap.texture2dBindingValidMask = texture2dBindingValidMask;
            snap.texEnvNonDefaultMask = texEnvNonDefaultMask;
            snap.texEnvValidMask = texEnvValidMask;
        } else {
            snap.texture2dBindingValidMask = 0;
        }
        if ((mask & (GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            snap.tex2dEnabledMask = tex2dEnabledMask;
            snap.tex2dEnabledValidMask = tex2dEnabledValidMask;
            System.arraycopy(texGenEnabledMask, 0, snap.texGenEnabledMask, 0, GlCapRegistry.TEX_GEN_COUNT);
            System.arraycopy(texGenValidMask, 0, snap.texGenValidMask, 0, GlCapRegistry.TEX_GEN_COUNT);
        }
        final long coveredCaps = GlCapRegistry.capMaskForPushAttrib(mask);
        snap.capEnabledBits = capEnabledBits & coveredCaps;
        snap.capValidBits = capValidBits & coveredCaps;

        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            snap.drawBuffer = drawBuffer;
            snap.drawBufferValid = drawBufferValid;
            snap.blendSrcRgb = blendSrcRgb;
            snap.blendDstRgb = blendDstRgb;
            snap.blendSrcAlpha = blendSrcAlpha;
            snap.blendDstAlpha = blendDstAlpha;
            snap.blendFuncValidMask = blendFuncValidMask;
            snap.blendEquationRgb = blendEquationRgb;
            snap.blendEquationAlpha = blendEquationAlpha;
            snap.blendEquationValidMask = blendEquationValidMask;
            snap.alphaValid = alphaFuncValid && alphaRefValid;
            snap.alphaFunc = alphaFunc;
            snap.alphaRef = alphaRef;
            snap.colorMaskBits = colorMaskBits;
            snap.colorMaskValid = colorMaskValid;
            snap.logicOpMode = logicOpMode;
            snap.logicOpModeValid = logicOpModeValid;
            snap.blendColorValid = blendColorValid;
            if (blendColorValid) {
                System.arraycopy(blendColor, 0, snap.blendColor, 0, 4);
            }
            snap.clearColorValid = clearColorValid;
            if (clearColorValid) {
                System.arraycopy(clearColor, 0, snap.clearColor, 0, 4);
            }
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0) {
            snap.depthMask = depthMask;
            snap.depthMaskValid = depthMaskValid;
            snap.depthFunc = depthFunc;
            snap.depthFuncValid = depthFuncValid;
            snap.clearDepth = clearDepth;
            snap.clearDepthValid = clearDepthValid;
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            snap.stencilFunc = stencilFunc;
            snap.stencilRef = stencilRef;
            snap.stencilValueMask = stencilValueMask;
            snap.stencilFuncValidMask = stencilFuncValidMask;
            snap.stencilBackFunc = stencilBackFunc;
            snap.stencilBackRef = stencilBackRef;
            snap.stencilBackValueMask = stencilBackValueMask;
            snap.stencilBackFuncValidMask = stencilBackFuncValidMask;
            snap.stencilWriteMask = stencilWriteMask;
            snap.stencilWriteMaskValid = stencilWriteMaskValid;
            snap.stencilBackWriteMask = stencilBackWriteMask;
            snap.stencilBackWriteMaskValid = stencilBackWriteMaskValid;
            snap.stencilFail = stencilFail;
            snap.stencilPassDepthFail = stencilPassDepthFail;
            snap.stencilPassDepthPass = stencilPassDepthPass;
            snap.stencilOpValidMask = stencilOpValidMask;
            snap.stencilBackFail = stencilBackFail;
            snap.stencilBackPassDepthFail = stencilBackPassDepthFail;
            snap.stencilBackPassDepthPass = stencilBackPassDepthPass;
            snap.stencilBackOpValidMask = stencilBackOpValidMask;
            snap.clearStencil = clearStencil;
            snap.clearStencilValid = clearStencilValid;
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            snap.cullFaceMode = cullFaceMode;
            snap.cullFaceModeValid = cullFaceModeValid;
            snap.frontFace = frontFace;
            snap.frontFaceValid = frontFaceValid;
            snap.polygonModeFront = polygonModeFront;
            snap.polygonModeBack = polygonModeBack;
            snap.polygonModeValid = polygonModeValid;
            snap.polygonOffsetFactor = polygonOffsetFactor;
            snap.polygonOffsetUnits = polygonOffsetUnits;
            snap.polygonOffsetValid = polygonOffsetValid;
        }
        if ((mask & GL11.GL_LINE_BIT) != 0) {
            snap.lineWidth = lineWidth;
            snap.lineWidthValid = lineWidthValid;
        }
        if ((mask & GL11.GL_POINT_BIT) != 0) {
            snap.pointSize = pointSize;
            snap.pointSizeValid = pointSizeValid;
        }
        if ((mask & GL11.GL_LIGHTING_BIT) != 0) {
            snap.shadeModel = shadeModel;
            snap.shadeModelValid = shadeModelValid;
        }
        if ((mask & (GL11.GL_VIEWPORT_BIT | GL11.GL_SCISSOR_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            indexedState.pushAttrib(snap.ensureIndexed(), mask);
        }
    }

    public void onPopAttrib() {
        if (displayLists.isCompiling()) {
            displayLists.popAttrib(LIST_SIDE_ATTRIB_UNPAIRED);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth == 0) {
            warnUnpairedPopOnce();
            return;
        }
        final AttribSnap snap = attribStack[--attribDepth];
        final int mask = snap.mask;

        if ((mask & GL11.GL_VIEWPORT_BIT) != 0) {
            viewportValid = snap.viewportValid;
            if (viewportValid) {
                System.arraycopy(snap.viewport, 0, viewport, 0, 4);
            }
            depthRangeValid = snap.depthRangeValid;
            depthRangeNear = snap.depthRangeNear;
            depthRangeFar = snap.depthRangeFar;
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            scissorBoxValid = snap.scissorBoxValid;
            if (scissorBoxValid) {
                System.arraycopy(snap.scissorBox, 0, scissorBox, 0, 4);
            }
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            matrixModeValid = snap.matrixModeValid;
            if (matrixModeValid) {
                matrixMode = snap.matrixMode;
            }
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            activeTextureValid = snap.activeTextureValid;
            if (activeTextureValid) {
                activeTexture = snap.activeTexture;
            }
            System.arraycopy(snap.texture2dBinding, 0, texture2dBinding, 0, MAX_TEXTURE_UNITS);
            texture2dBindingValidMask = snap.texture2dBindingValidMask;
            texEnvNonDefaultMask = snap.texEnvNonDefaultMask;
            texEnvValidMask = snap.texEnvValidMask;
            Arrays.fill(auxTextureValidMask, 0);
        }
        if ((mask & (GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            tex2dEnabledMask = snap.tex2dEnabledMask;
            tex2dEnabledValidMask = snap.tex2dEnabledValidMask;
            System.arraycopy(snap.texGenEnabledMask, 0, texGenEnabledMask, 0, GlCapRegistry.TEX_GEN_COUNT);
            System.arraycopy(snap.texGenValidMask, 0, texGenValidMask, 0, GlCapRegistry.TEX_GEN_COUNT);
        }
        final long coveredCaps = GlCapRegistry.capMaskForPushAttrib(mask);
        if (coveredCaps != 0L) {
            capEnabledBits = (capEnabledBits & ~coveredCaps) | (snap.capEnabledBits & coveredCaps);
            capValidBits = (capValidBits & ~coveredCaps) | (snap.capValidBits & coveredCaps);
        }

        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            drawBufferValid = snap.drawBufferValid;
            if (drawBufferValid) {
                drawBuffer = snap.drawBuffer;
            }
            blendSrcRgb = snap.blendSrcRgb;
            blendDstRgb = snap.blendDstRgb;
            blendSrcAlpha = snap.blendSrcAlpha;
            blendDstAlpha = snap.blendDstAlpha;
            blendFuncValidMask = snap.blendFuncValidMask;
            blendEquationRgb = snap.blendEquationRgb;
            blendEquationAlpha = snap.blendEquationAlpha;
            blendEquationValidMask = snap.blendEquationValidMask;
            if (snap.alphaValid) {
                alphaFunc = snap.alphaFunc;
                alphaRef = snap.alphaRef;
                alphaFuncValid = true;
                alphaRefValid = true;
            } else {
                alphaFuncValid = false;
                alphaRefValid = false;
            }
            colorMaskValid = snap.colorMaskValid;
            if (colorMaskValid) {
                colorMaskBits = snap.colorMaskBits;
            }
            logicOpModeValid = snap.logicOpModeValid;
            if (logicOpModeValid) {
                logicOpMode = snap.logicOpMode;
            }
            blendColorValid = snap.blendColorValid;
            if (blendColorValid) {
                System.arraycopy(snap.blendColor, 0, blendColor, 0, 4);
            }
            clearColorValid = snap.clearColorValid;
            if (clearColorValid) {
                System.arraycopy(snap.clearColor, 0, clearColor, 0, 4);
            }
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0) {
            depthMaskValid = snap.depthMaskValid;
            if (depthMaskValid) {
                depthMask = snap.depthMask;
            }
            depthFuncValid = snap.depthFuncValid;
            if (depthFuncValid) {
                depthFunc = snap.depthFunc;
            }
            clearDepthValid = snap.clearDepthValid;
            if (clearDepthValid) {
                clearDepth = snap.clearDepth;
            }
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            stencilFunc = snap.stencilFunc;
            stencilRef = snap.stencilRef;
            stencilValueMask = snap.stencilValueMask;
            stencilFuncValidMask = snap.stencilFuncValidMask;
            stencilBackFunc = snap.stencilBackFunc;
            stencilBackRef = snap.stencilBackRef;
            stencilBackValueMask = snap.stencilBackValueMask;
            stencilBackFuncValidMask = snap.stencilBackFuncValidMask;
            stencilWriteMaskValid = snap.stencilWriteMaskValid;
            if (stencilWriteMaskValid) {
                stencilWriteMask = snap.stencilWriteMask;
            }
            stencilBackWriteMaskValid = snap.stencilBackWriteMaskValid;
            if (stencilBackWriteMaskValid) {
                stencilBackWriteMask = snap.stencilBackWriteMask;
            }
            stencilFail = snap.stencilFail;
            stencilPassDepthFail = snap.stencilPassDepthFail;
            stencilPassDepthPass = snap.stencilPassDepthPass;
            stencilOpValidMask = snap.stencilOpValidMask;
            stencilBackFail = snap.stencilBackFail;
            stencilBackPassDepthFail = snap.stencilBackPassDepthFail;
            stencilBackPassDepthPass = snap.stencilBackPassDepthPass;
            stencilBackOpValidMask = snap.stencilBackOpValidMask;
            clearStencilValid = snap.clearStencilValid;
            if (clearStencilValid) {
                clearStencil = snap.clearStencil;
            }
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            cullFaceModeValid = snap.cullFaceModeValid;
            if (cullFaceModeValid) {
                cullFaceMode = snap.cullFaceMode;
            }
            frontFaceValid = snap.frontFaceValid;
            if (frontFaceValid) {
                frontFace = snap.frontFace;
            }
            polygonModeValid = snap.polygonModeValid;
            if (polygonModeValid) {
                polygonModeFront = snap.polygonModeFront;
                polygonModeBack = snap.polygonModeBack;
            }
            polygonOffsetValid = snap.polygonOffsetValid;
            if (polygonOffsetValid) {
                polygonOffsetFactor = snap.polygonOffsetFactor;
                polygonOffsetUnits = snap.polygonOffsetUnits;
            }
        }
        if ((mask & GL11.GL_LINE_BIT) != 0) {
            lineWidthValid = snap.lineWidthValid;
            if (lineWidthValid) {
                lineWidth = snap.lineWidth;
            }
        }
        if ((mask & GL11.GL_POINT_BIT) != 0) {
            pointSizeValid = snap.pointSizeValid;
            if (pointSizeValid) {
                pointSize = snap.pointSize;
            }
        }
        if ((mask & GL11.GL_LIGHTING_BIT) != 0) {
            shadeModelValid = snap.shadeModelValid;
            if (shadeModelValid) {
                shadeModel = snap.shadeModel;
            }
        }
        if (snap.indexed != null
                && (mask & (GL11.GL_VIEWPORT_BIT | GL11.GL_SCISSOR_BIT
                        | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            indexedState.popAttrib(snap.indexed, mask);
        }
    }

    /**
     * glPushClientAttrib 簿记：追踪 CLIENT_VERTEX_ARRAY_BIT 与 CLIENT_PIXEL_STORE_BIT。
     */
    public void onPushClientAttrib(final int mask) {
        if (clientDepth >= MAX_ATTRIB_STACK) {
            return;
        }
        final ClientAttribSnap snap = clientStack[clientDepth++];
        snap.mask = mask;
        if ((mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0 && arrayBufferBindingValid) {
            snap.arrayBufferBinding = arrayBufferBinding;
            snap.arrayBufferBindingValid = true;
        } else {
            snap.arrayBufferBindingValid = false;
        }
        if ((mask & GL11.GL_CLIENT_PIXEL_STORE_BIT) != 0) {
            System.arraycopy(pixelStoreValues, 0, snap.pixelStoreValues, 0, PIXEL_STORE_COUNT);
            snap.pixelStoreValidMask = pixelStoreValidMask;
        } else {
            snap.pixelStoreValidMask = 0;
        }
    }

    public void onPopClientAttrib() {
        if (clientDepth == 0) {
            if (!unpairedClientPopWarned) {
                unpairedClientPopWarned = true;
                LOGGER.warn("[SSOptimizer] GL client attrib 栈下溢（无配对 push 的 pop），"
                        + "按 GL 规范为空操作，簿记保持不变");
            }
            return;
        }
        final ClientAttribSnap snap = clientStack[--clientDepth];
        if ((snap.mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            arrayBufferBindingValid = snap.arrayBufferBindingValid;
            if (arrayBufferBindingValid) {
                arrayBufferBinding = snap.arrayBufferBinding;
            }
        }
        if ((snap.mask & GL11.GL_CLIENT_PIXEL_STORE_BIT) != 0) {
            System.arraycopy(snap.pixelStoreValues, 0, pixelStoreValues, 0, PIXEL_STORE_COUNT);
            pixelStoreValidMask = snap.pixelStoreValidMask;
        }
    }

    /**
     * 显示模式/全屏切换重建上下文后：全部状态回到全新上下文默认值。
     */
    public void onContextRecreated() {
        currentProgram = 0;
        programPipelineBinding = 0;
        programPipelineBindingValid = true;
        activeTexture = GL13.GL_TEXTURE0;
        activeTextureValid = true;
        drawBuffer = GL11.GL_BACK;
        drawBufferValid = true;
        viewportValid = false;
        depthRangeNear = 0.0;
        depthRangeFar = 1.0;
        depthRangeValid = true;
        scissorBoxValid = false;
        Arrays.fill(texture2dBinding, 0);
        texture2dBindingValidMask = -1;
        for (int t = 0; t < AUX_TEX_COUNT; t++) {
            Arrays.fill(auxTextureBindings[t], 0);
            auxTextureValidMask[t] = -1;
        }
        Arrays.fill(samplerBindings, 0);
        samplerBindingValidMask = -1;
        matrixMode = GL11.GL_MODELVIEW;
        matrixModeValid = true;
        matrixStackDepthValid = true;
        for (int mode = 0; mode < NON_TEX_MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            matrixValidMask[mode] = 1L;
            identity(matrixStacks[mode], 0);
        }
        Arrays.fill(texMatrixDepths, 1);
        Arrays.fill(texMatrixValidMask, 1L);
        texMatrixDepthValidMask = -1;
        for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
            final float[] stack = texMatrixStacks[unit];
            if (stack != null) {
                if (unit == 0) {
                    identity(stack, 0);
                } else {
                    texMatrixStacks[unit] = null;
                }
            }
        }
        attribDepth = 0;
        attribStackDepthValid = true;
        clientDepth = 0;
        clientStackDepthValid = true;
        tex2dEnabledMask = 0;
        tex2dEnabledValidMask = -1;
        Arrays.fill(texGenEnabledMask, 0);
        Arrays.fill(texGenValidMask, -1);
        texEnvNonDefaultMask = 0;
        texEnvValidMask = -1;
        capEnabledBits = GlCapRegistry.DEFAULT_ENABLED_MASK;
        capValidBits = GlCapRegistry.ALL_VALID_MASK;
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
        logicOpMode = GL11.GL_COPY;
        logicOpModeValid = true;
        Arrays.fill(blendColor, 0.0f);
        blendColorValid = true;
        Arrays.fill(clearColor, 0.0f);
        clearColorValid = true;
        depthMask = true;
        depthMaskValid = true;
        depthFunc = GL11.GL_LESS;
        depthFuncValid = true;
        clearDepth = 1.0;
        clearDepthValid = true;
        stencilFunc = GL11.GL_ALWAYS;
        stencilRef = 0;
        stencilValueMask = ~0;
        stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilBackFunc = GL11.GL_ALWAYS;
        stencilBackRef = 0;
        stencilBackValueMask = ~0;
        stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilWriteMask = ~0;
        stencilWriteMaskValid = true;
        stencilBackWriteMask = ~0;
        stencilBackWriteMaskValid = true;
        stencilFail = GL11.GL_KEEP;
        stencilPassDepthFail = GL11.GL_KEEP;
        stencilPassDepthPass = GL11.GL_KEEP;
        stencilOpValidMask = STENCIL_OP_ALL_VALID;
        stencilBackFail = GL11.GL_KEEP;
        stencilBackPassDepthFail = GL11.GL_KEEP;
        stencilBackPassDepthPass = GL11.GL_KEEP;
        stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
        clearStencil = 0;
        clearStencilValid = true;
        cullFaceMode = GL11.GL_BACK;
        cullFaceModeValid = true;
        frontFace = GL11.GL_CCW;
        frontFaceValid = true;
        polygonModeFront = GL11.GL_FILL;
        polygonModeBack = GL11.GL_FILL;
        polygonModeValid = true;
        polygonOffsetFactor = 0.0f;
        polygonOffsetUnits = 0.0f;
        polygonOffsetValid = true;
        lineWidth = 1.0f;
        lineWidthValid = true;
        pointSize = 1.0f;
        pointSizeValid = true;
        shadeModel = GL11.GL_SMOOTH;
        shadeModelValid = true;
        Arrays.fill(pixelStoreValues, 0);
        pixelStoreValues[PIXEL_UNPACK_ALIGNMENT] = 4;
        pixelStoreValues[PIXEL_PACK_ALIGNMENT] = 4;
        pixelStoreValidMask = PIXEL_STORE_ALL_VALID;
        arrayBufferBinding = 0;
        arrayBufferBindingValid = true;
        elementArrayBufferBinding = 0;
        elementArrayBufferBindingValid = true;
        uniformBufferBinding = 0;
        uniformBufferBindingValid = true;
        shaderStorageBufferBinding = 0;
        shaderStorageBufferBindingValid = true;
        pixelPackBufferBinding = 0;
        pixelPackBufferBindingValid = true;
        pixelUnpackBufferBinding = 0;
        pixelUnpackBufferBindingValid = true;
        textureBufferBinding = 0;
        textureBufferBindingValid = true;
        copyReadBufferBinding = 0;
        copyReadBufferBindingValid = true;
        copyWriteBufferBinding = 0;
        copyWriteBufferBindingValid = true;
        transformFeedbackBufferBinding = 0;
        transformFeedbackBufferBindingValid = true;
        atomicCounterBufferBinding = 0;
        atomicCounterBufferBindingValid = true;
        drawIndirectBufferBinding = 0;
        drawIndirectBufferBindingValid = true;
        dispatchIndirectBufferBinding = 0;
        dispatchIndirectBufferBindingValid = true;
        queryBufferBinding = 0;
        queryBufferBindingValid = true;
        indexedState.reset();
        vertexArrayBinding = 0;
        vertexArrayBindingValid = true;
        vao0ElementArrayBuffer = 0;
        vao0ElementArrayBufferValid = true;
        vaoElementArrayBindings.clear();
        drawFramebufferBinding = 0;
        drawFramebufferBindingValid = true;
        readFramebufferBinding = 0;
        readFramebufferBindingValid = true;
        renderbufferBinding = 0;
        renderbufferBindingValid = true;
        programNames.clear();
        pendingDeletePrograms.clear();
        clearTextureNames();
        texLevel0Params.clear();
        intConstantCache.clear();
        int2ConstantCache.clear();
        longConstantCache.clear();
        indexedIntConstantCache.clear();
        floatConstantCache.clear();
        float2ConstantCache.clear();
        fbConstantCache.clear();
        stringIndexedCache.clear();
        compilingListSwitchedToTextureMode = false;
        displayLists.reset(MAX_ATTRIB_STACK);
    }

    /**
     * 零装箱快速检查当前活跃纹理单元的纹理矩阵栈顶是否有效且为单位矩阵。
     */
    public boolean isTextureMatrixIdentity() {
        return isTextureMatrixIdentity(activeTextureUnitIndex());
    }

    /**
     * 零装箱快速检查指定纹理单元的纹理矩阵栈顶是否有效且为单位矩阵。
     */
    public boolean isTextureMatrixIdentity(final int unit) {
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            return false;
        }
        final int depth = texMatrixDepths[unit];
        if ((texMatrixValidMask[unit] & (1L << (depth - 1))) == 0L) {
            return false;
        }
        final float[] stack = texMatrixStacks[unit];
        if (stack == null) {
            return true;
        }
        final int o = (depth - 1) * 16;
        return stack[o] == 1.0f && stack[o + 1] == 0.0f && stack[o + 2] == 0.0f && stack[o + 3] == 0.0f
                && stack[o + 4] == 0.0f && stack[o + 5] == 1.0f && stack[o + 6] == 0.0f && stack[o + 7] == 0.0f
                && stack[o + 8] == 0.0f && stack[o + 9] == 0.0f && stack[o + 10] == 1.0f && stack[o + 11] == 0.0f
                && stack[o + 12] == 0.0f && stack[o + 13] == 0.0f && stack[o + 14] == 0.0f && stack[o + 15] == 1.0f;
    }

    /**
     * 零装箱快速检查当前录制状态是否允许提交现代字体命令段。
     */
    public boolean canRecordFontModernSegment(final boolean atlas) {
        if (currentProgram != 0
                || !programPipelineBindingValid || programPipelineBinding != 0
                || !activeTextureValid || activeTexture != GL13.GL_TEXTURE0) {
            return false;
        }
        final long requiredClear = GlCapRegistry.CAP_MASK_ALPHA_TEST | GlCapRegistry.CAP_MASK_FOG;
        if ((capValidBits & requiredClear) != requiredClear || (capEnabledBits & requiredClear) != 0L) {
            return false;
        }
        return atlas || ((tex2dEnabledValidMask & 1) != 0 && (tex2dEnabledMask & 1) != 0);
    }

    /**
     * 零装箱快速读取当前录制线程上的 2D 纹理绑定 ID（当前激活纹理单元），未知时返回 0。
     */
    public int currentTexture2dBindingFast() {
        final int binding = currentTexture2dBindingOrUnknownFast();
        return Math.max(binding, 0);
    }

    /**
     * 零装箱快速读取当前录制线程上的 2D 纹理绑定 ID（当前激活纹理单元），状态未知时返回 -1。
     */
    public int currentTexture2dBindingOrUnknownFast() {
        if (!activeTextureValid) {
            return -1;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texture2dBindingValidMask & (1 << unit)) == 0) {
            return -1;
        }
        return texture2dBinding[unit];
    }

    /**
     * 零装箱检查当前录制线程上的 GL_BLEND 是否已知且开启。
     */
    public boolean isBlendEnabledFast() {
        return (capValidBits & GlCapRegistry.CAP_MASK_BLEND) != 0L
                && (capEnabledBits & GlCapRegistry.CAP_MASK_BLEND) != 0L;
    }

    /**
     * 零装箱检查当前录制线程上的 GL_TEXTURE_2D（当前激活纹理单元）是否已知且开启。
     */
    public boolean isTexture2dEnabledFast() {
        if (!activeTextureValid) {
            return false;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS) {
            return false;
        }
        final int bit = 1 << unit;
        return (tex2dEnabledValidMask & bit) != 0 && (tex2dEnabledMask & bit) != 0;
    }

    int fastCurrentProgram() {
        return currentProgram;
    }

    boolean isProgramPipelineZeroFast() {
        return programPipelineBindingValid && programPipelineBinding == 0;
    }

    boolean isActiveTextureZeroFast() {
        return activeTextureValid && activeTexture == GL13.GL_TEXTURE0;
    }

    boolean isFogDisabledFast() {
        return (capValidBits & GlCapRegistry.CAP_MASK_FOG) != 0L
                && (capEnabledBits & GlCapRegistry.CAP_MASK_FOG) == 0L;
    }

    boolean isLightingDisabledFast() {
        return (capValidBits & GlCapRegistry.CAP_MASK_LIGHTING) != 0L
                && (capEnabledBits & GlCapRegistry.CAP_MASK_LIGHTING) == 0L;
    }

    /**
     * 检查 GL_CLIP_PLANE0..5 是否全部已知且处于关闭状态。
     */
    public boolean areClipPlanesDisabledFast() {
        return (capValidBits & GlCapRegistry.CAP_MASK_CLIP_PLANES) == GlCapRegistry.CAP_MASK_CLIP_PLANES
                && (capEnabledBits & GlCapRegistry.CAP_MASK_CLIP_PLANES) == 0L;
    }

    /**
     * 检查任意纹理单元的 GL_TEXTURE_GEN_S/T/R/Q 是否全部已知且处于关闭状态。
     */
    public boolean areTexGenDisabledFast() {
        return (texGenValidMask[0] & texGenValidMask[1] & texGenValidMask[2] & texGenValidMask[3]) == -1
                && (texGenEnabledMask[0] | texGenEnabledMask[1] | texGenEnabledMask[2] | texGenEnabledMask[3]) == 0;
    }

    /**
     * 检查全部非零纹理单元（unit > 0）的 GL_TEXTURE_2D 是否已知且均处于关闭状态。
     */
    public boolean areNonZeroTexture2dDisabledFast() {
        return (tex2dEnabledValidMask & ~1) == ~1 && (tex2dEnabledMask & ~1) == 0;
    }

    /**
     * 检查全部已跟踪纹理单元的 GL_TEXTURE_ENV 是否已知且均为默认 GL_MODULATE。
     */
    public boolean isTexEnvDefaultFast() {
        return texEnvValidMask == -1 && texEnvNonDefaultMask == 0;
    }

    /**
     * 检查前后 GL_POLYGON_MODE 是否已知且均为 GL_FILL。
     */
    public boolean isPolygonModeFillFast() {
        return polygonModeValid
                && polygonModeFront == GL11.GL_FILL
                && polygonModeBack == GL11.GL_FILL;
    }

    /**
     * 检查当前 Draw Framebuffer 绑定非默认（!= 0）且 Alpha 通道写入掩码关闭或未知。
     */
    boolean isNonDefaultFramebufferWithAlphaMaskDisabledFast() {
        if (!drawFramebufferBindingValid || drawFramebufferBinding == 0) {
            return false;
        }
        return !colorMaskValid || (colorMaskBits & 8) == 0;
    }

    /**
     * 返回 0 表示 Alpha Test 关闭；1 表示开启且为 NOTEQUAL 0；-1 表示未知或不兼容。
     */
    int alphaTestCompatibilityFast() {
        if ((capValidBits & GlCapRegistry.CAP_MASK_ALPHA_TEST) == 0L) {
            return -1;
        }
        if ((capEnabledBits & GlCapRegistry.CAP_MASK_ALPHA_TEST) == 0L) {
            return 0;
        }
        return (alphaFuncValid && alphaFunc == GL11.GL_NOTEQUAL && alphaRefValid && alphaRef == 0.0f) ? 1 : -1;
    }

    boolean isBlendEnableKnownFast() {
        return (capValidBits & GlCapRegistry.CAP_MASK_BLEND) != 0L;
    }

    boolean isBlendFuncAllValidFast() {
        return blendFuncValidMask == BLEND_FUNC_ALL_VALID;
    }

    boolean isBlendEquationAllValidFast() {
        return blendEquationValidMask == BLEND_EQ_ALL_VALID;
    }

    int blendSrcRgbFast() {
        return blendSrcRgb;
    }

    int blendDstRgbFast() {
        return blendDstRgb;
    }

    int blendSrcAlphaFast() {
        return blendSrcAlpha;
    }

    int blendDstAlphaFast() {
        return blendDstAlpha;
    }

    int blendEquationRgbFast() {
        return blendEquationRgb;
    }

    int blendEquationAlphaFast() {
        return blendEquationAlpha;
    }

    /**
     * 仅查询原生布尔能力/写掩码状态；供 glIsEnabled 与类型转换使用。
     */
    public @Nullable Boolean getBoolean(final int pname) {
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
        final int texGenIdx = GlCapRegistry.texGenIndex(pname);
        if (texGenIdx >= 0) {
            if (!activeTextureValid) {
                return null;
            }
            final int unit = activeTexture - GL13.GL_TEXTURE0;
            if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texGenValidMask[texGenIdx] & (1 << unit)) == 0) {
                return null;
            }
            return (texGenEnabledMask[texGenIdx] & (1 << unit)) != 0;
        }
        final int bit = GlCapRegistry.bitIndexOf(pname);
        if (bit < 0) {
            return null;
        }
        final long mask = 1L << bit;
        if ((capValidBits & mask) == 0L) {
            return null;
        }
        return (capEnabledBits & mask) != 0L;
    }

    /**
     * 单值 glGetBoolean 仿真（按 OpenGL 规范允许用布尔形式读取整型/浮点单值状态）。
     */
    public @Nullable Boolean getBooleanConverted(final int pname) {
        final Boolean direct = getBoolean(pname);
        if (direct != null) {
            return direct;
        }
        final Integer intVal = getIntegerDirect(pname);
        if (intVal != null) {
            return intVal != 0;
        }
        final Double dblVal = getDoubleDirect(pname);
        if (dblVal != null) {
            return dblVal != 0.0;
        }
        return null;
    }

    /**
     * 单值 glGetInteger 仿真（包含原生整型、布尔状态转 0/1 与非归一化浮点单值取整）。
     */
    public @Nullable Integer getInteger(final int pname) {
        final Integer direct = getIntegerDirect(pname);
        if (direct != null) {
            return direct;
        }
        final Boolean boolVal = getBoolean(pname);
        if (boolVal != null) {
            return boolVal ? 1 : 0;
        }
        // GL_ALPHA_TEST_REF / GL_DEPTH_CLEAR_VALUE / GL_DEPTH_RANGE 按规范做 [0,1] 归一化定点数映射，
        // 不直接四舍五入，交由阻塞查询返回驱动精确值。
        if (isNormalizedFloatPname(pname)) {
            return null;
        }
        final Double dblVal = getDoubleDirect(pname);
        if (dblVal != null) {
            return (int) Math.round(dblVal);
        }
        return null;
    }

    private static boolean isNormalizedFloatPname(final int pname) {
        return pname == GL11.GL_ALPHA_TEST_REF
                || pname == GL11.GL_DEPTH_CLEAR_VALUE
                || pname == GL11.GL_DEPTH_RANGE;
    }

    /**
     * 单值 glGetFloat 仿真。
     */
    public @Nullable Float getFloat(final int pname) {
        final Double direct = getDoubleDirect(pname);
        if (direct != null) {
            return direct.floatValue();
        }
        final Integer intVal = getIntegerDirect(pname);
        if (intVal != null) {
            return intVal.floatValue();
        }
        final Boolean boolVal = getBoolean(pname);
        if (boolVal != null) {
            return boolVal ? 1.0f : 0.0f;
        }
        return null;
    }

    /**
     * 单值 glGetDouble 仿真。
     */
    public @Nullable Double getDouble(final int pname) {
        final Double direct = getDoubleDirect(pname);
        if (direct != null) {
            return direct;
        }
        final Integer intVal = getIntegerDirect(pname);
        if (intVal != null) {
            return intVal.doubleValue();
        }
        final Boolean boolVal = getBoolean(pname);
        if (boolVal != null) {
            return boolVal ? 1.0 : 0.0;
        }
        return null;
    }

    private @Nullable Integer getIntegerDirect(final int pname) {
        switch (pname) {
            case GL20.GL_CURRENT_PROGRAM :
                return currentProgram;
            case GL41.GL_PROGRAM_PIPELINE_BINDING :
                return programPipelineBindingValid ? programPipelineBinding : null;
            case GL13.GL_ACTIVE_TEXTURE :
                return activeTextureValid ? activeTexture : null;
            case GL11.GL_DRAW_BUFFER :
                return drawBufferValid ? drawBuffer : null;
            case GL11.GL_TEXTURE_BINDING_2D : {
                if (!activeTextureValid) {
                    return null;
                }
                final int unit = activeTexture - GL13.GL_TEXTURE0;
                if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texture2dBindingValidMask & (1 << unit)) == 0) {
                    return null;
                }
                return texture2dBinding[unit];
            }
            case GL11.GL_TEXTURE_BINDING_1D :
                return activeAuxTextureBinding(AUX_TEX_1D);
            case GL12.GL_TEXTURE_BINDING_3D :
                return activeAuxTextureBinding(AUX_TEX_3D);
            case GL13.GL_TEXTURE_BINDING_CUBE_MAP :
                return activeAuxTextureBinding(AUX_TEX_CUBE_MAP);
            case GL30.GL_TEXTURE_BINDING_2D_ARRAY :
                return activeAuxTextureBinding(AUX_TEX_2D_ARRAY);
            case GL31.GL_TEXTURE_BINDING_RECTANGLE :
                return activeAuxTextureBinding(AUX_TEX_RECTANGLE);
            case GL31.GL_TEXTURE_BINDING_BUFFER :
                return activeAuxTextureBinding(AUX_TEX_BUFFER);
            case GL33.GL_SAMPLER_BINDING : {
                if (!activeTextureValid) {
                    return null;
                }
                final int unit = activeTexture - GL13.GL_TEXTURE0;
                if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (samplerBindingValidMask & (1 << unit)) == 0) {
                    return null;
                }
                return samplerBindings[unit];
            }
            case GL11.GL_MATRIX_MODE :
                return matrixModeValid ? matrixMode : null;
            case GL11.GL_MODELVIEW_STACK_DEPTH :
                return matrixStackDepthValid ? matrixDepths[MODE_MODELVIEW] : null;
            case GL11.GL_PROJECTION_STACK_DEPTH :
                return matrixStackDepthValid ? matrixDepths[MODE_PROJECTION] : null;
            case GL11.GL_TEXTURE_STACK_DEPTH : {
                final int unit = activeTextureUnitIndex();
                if (unit < 0 || !matrixStackDepthValid || (texMatrixDepthValidMask & (1 << unit)) == 0) {
                    return null;
                }
                return texMatrixDepths[unit];
            }
            case GL11.GL_ATTRIB_STACK_DEPTH :
                return attribStackDepthValid ? attribDepth : null;
            case GL11.GL_CLIENT_ATTRIB_STACK_DEPTH :
                return clientStackDepthValid ? clientDepth : null;
            case GL11.GL_LIST_BASE :
                return displayLists.listBase();
            case GL11.GL_VIEWPORT :
                return viewportValid ? viewport[0] : null;
            case GL11.GL_SCISSOR_BOX :
                return scissorBoxValid ? scissorBox[0] : null;
            case GL11.GL_BLEND_SRC :
            case GL14.GL_BLEND_SRC_RGB :
                return (blendFuncValidMask & BLEND_SRC_RGB_VALID) != 0 ? blendSrcRgb : null;
            case GL11.GL_BLEND_DST :
            case GL14.GL_BLEND_DST_RGB :
                return (blendFuncValidMask & BLEND_DST_RGB_VALID) != 0 ? blendDstRgb : null;
            case GL14.GL_BLEND_SRC_ALPHA :
                return (blendFuncValidMask & BLEND_SRC_ALPHA_VALID) != 0 ? blendSrcAlpha : null;
            case GL14.GL_BLEND_DST_ALPHA :
                return (blendFuncValidMask & BLEND_DST_ALPHA_VALID) != 0 ? blendDstAlpha : null;
            case GL14.GL_BLEND_EQUATION :
                return (blendEquationValidMask & BLEND_EQ_RGB_VALID) != 0 ? blendEquationRgb : null;
            case GL20.GL_BLEND_EQUATION_ALPHA :
                return (blendEquationValidMask & BLEND_EQ_ALPHA_VALID) != 0 ? blendEquationAlpha : null;
            case GL11.GL_ALPHA_TEST_FUNC :
                return alphaFuncValid ? alphaFunc : null;
            case GL11.GL_LOGIC_OP_MODE :
                return logicOpModeValid ? logicOpMode : null;
            case GL11.GL_DEPTH_FUNC :
                return depthFuncValid ? depthFunc : null;
            case GL11.GL_STENCIL_FUNC :
                return (stencilFuncValidMask & STENCIL_FUNC_VALID) != 0 ? stencilFunc : null;
            case GL11.GL_STENCIL_REF :
                return (stencilFuncValidMask & STENCIL_REF_VALID) != 0 ? stencilRef : null;
            case GL11.GL_STENCIL_VALUE_MASK :
                return (stencilFuncValidMask & STENCIL_VALUE_MASK_VALID) != 0 ? stencilValueMask : null;
            case GL20.GL_STENCIL_BACK_FUNC :
                return (stencilBackFuncValidMask & STENCIL_FUNC_VALID) != 0 ? stencilBackFunc : null;
            case GL20.GL_STENCIL_BACK_REF :
                return (stencilBackFuncValidMask & STENCIL_REF_VALID) != 0 ? stencilBackRef : null;
            case GL20.GL_STENCIL_BACK_VALUE_MASK :
                return (stencilBackFuncValidMask & STENCIL_VALUE_MASK_VALID) != 0 ? stencilBackValueMask : null;
            case GL11.GL_STENCIL_WRITEMASK :
                return stencilWriteMaskValid ? stencilWriteMask : null;
            case GL20.GL_STENCIL_BACK_WRITEMASK :
                return stencilBackWriteMaskValid ? stencilBackWriteMask : null;
            case GL11.GL_STENCIL_FAIL :
                return (stencilOpValidMask & STENCIL_FAIL_VALID) != 0 ? stencilFail : null;
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL :
                return (stencilOpValidMask & STENCIL_PASS_DEPTH_FAIL_VALID) != 0 ? stencilPassDepthFail : null;
            case GL11.GL_STENCIL_PASS_DEPTH_PASS :
                return (stencilOpValidMask & STENCIL_PASS_DEPTH_PASS_VALID) != 0 ? stencilPassDepthPass : null;
            case GL20.GL_STENCIL_BACK_FAIL :
                return (stencilBackOpValidMask & STENCIL_FAIL_VALID) != 0 ? stencilBackFail : null;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL :
                return (stencilBackOpValidMask & STENCIL_PASS_DEPTH_FAIL_VALID) != 0 ? stencilBackPassDepthFail : null;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS :
                return (stencilBackOpValidMask & STENCIL_PASS_DEPTH_PASS_VALID) != 0 ? stencilBackPassDepthPass : null;
            case GL11.GL_STENCIL_CLEAR_VALUE :
                return clearStencilValid ? clearStencil : null;
            case GL11.GL_CULL_FACE_MODE :
                return cullFaceModeValid ? cullFaceMode : null;
            case GL11.GL_FRONT_FACE :
                return frontFaceValid ? frontFace : null;
            case GL11.GL_POLYGON_MODE :
                return polygonModeValid ? polygonModeFront : null;
            case GL11.GL_SHADE_MODEL :
                return shadeModelValid ? shadeModel : null;
            case GL15.GL_ARRAY_BUFFER_BINDING :
                return arrayBufferBindingValid ? arrayBufferBinding : null;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING :
                return elementArrayBufferBindingValid ? elementArrayBufferBinding : null;
            case GL31.GL_UNIFORM_BUFFER_BINDING :
                return uniformBufferBindingValid ? uniformBufferBinding : null;
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING :
                return shaderStorageBufferBindingValid ? shaderStorageBufferBinding : null;
            case GL21.GL_PIXEL_PACK_BUFFER_BINDING :
                return pixelPackBufferBindingValid ? pixelPackBufferBinding : null;
            case GL21.GL_PIXEL_UNPACK_BUFFER_BINDING :
                return pixelUnpackBufferBindingValid ? pixelUnpackBufferBinding : null;
            case GL31.GL_TEXTURE_BUFFER :
                return textureBufferBindingValid ? textureBufferBinding : null;
            case GL31.GL_COPY_READ_BUFFER :
                return copyReadBufferBindingValid ? copyReadBufferBinding : null;
            case GL31.GL_COPY_WRITE_BUFFER :
                return copyWriteBufferBindingValid ? copyWriteBufferBinding : null;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING :
                return transformFeedbackBufferBindingValid ? transformFeedbackBufferBinding : null;
            case GL42.GL_ATOMIC_COUNTER_BUFFER_BINDING :
                return atomicCounterBufferBindingValid ? atomicCounterBufferBinding : null;
            case GL40.GL_DRAW_INDIRECT_BUFFER_BINDING :
                return drawIndirectBufferBindingValid ? drawIndirectBufferBinding : null;
            case GL43.GL_DISPATCH_INDIRECT_BUFFER_BINDING :
                return dispatchIndirectBufferBindingValid ? dispatchIndirectBufferBinding : null;
            case GL44.GL_QUERY_BUFFER_BINDING :
                return queryBufferBindingValid ? queryBufferBinding : null;
            case GL30.GL_VERTEX_ARRAY_BINDING :
                return vertexArrayBindingValid ? vertexArrayBinding : null;
            case GL30.GL_DRAW_FRAMEBUFFER_BINDING :
                return drawFramebufferBindingValid ? drawFramebufferBinding : null;
            case GL30.GL_READ_FRAMEBUFFER_BINDING :
                return readFramebufferBindingValid ? readFramebufferBinding : null;
            case GL30.GL_RENDERBUFFER_BINDING :
                return renderbufferBindingValid ? renderbufferBinding : null;
            default : {
                final int pixelSlot = pixelStoreSlot(pname);
                if (pixelSlot >= 0) {
                    return (pixelStoreValidMask & (1 << pixelSlot)) != 0 ? pixelStoreValues[pixelSlot] : null;
                }
                if (intConstantCache.containsKey(pname)) {
                    return intConstantCache.get(pname);
                }
                if (longConstantCache.containsKey(pname)) {
                    return IndexedGlState.clampToInt(longConstantCache.get(pname));
                }
                if (GlConstantRegistry.isFramebufferConstant(pname)) {
                    return cachedFramebufferConstant(pname);
                }
                return null;
            }
        }
    }

    public @Nullable Long getInteger64(final int pname) {
        if (longConstantCache.containsKey(pname)) {
            return longConstantCache.get(pname);
        }
        final Integer intVal = getInteger(pname);
        return intVal != null ? intVal.longValue() : null;
    }

    public boolean getInteger64(final int pname, final LongBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_VIEWPORT :
                if (!viewportValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, viewport[i]);
                }
                return true;
            case GL11.GL_SCISSOR_BOX :
                if (!scissorBoxValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, scissorBox[i]);
                }
                return true;
            case GL11.GL_COLOR_WRITEMASK :
                if (!colorMaskValid || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, (colorMaskBits & 1) != 0 ? 1L : 0L);
                params.put(pos + 1, (colorMaskBits & 2) != 0 ? 1L : 0L);
                params.put(pos + 2, (colorMaskBits & 4) != 0 ? 1L : 0L);
                params.put(pos + 3, (colorMaskBits & 8) != 0 ? 1L : 0L);
                return true;
            case GL11.GL_POLYGON_MODE :
                if (!polygonModeValid || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, polygonModeFront);
                params.put(pos + 1, polygonModeBack);
                return true;
            case GL11.GL_MAX_VIEWPORT_DIMS : {
                final int[] dims = int2ConstantCache.get(pname);
                if (dims == null || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, dims[0]);
                params.put(pos + 1, dims[1]);
                return true;
            }
            default :
                break;
        }
        if (isMultiValuePname(pname) || params.remaining() < 1) {
            return false;
        }
        final Long single = getInteger64(pname);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    public @Nullable Boolean isEnabledIndexed(final int cap, final int index) {
        return indexedState.isEnabledIndexed(cap, index);
    }

    public @Nullable Boolean getBooleanIndexed(final int pname, final int index) {
        return indexedState.getBooleanIndexed(pname, index);
    }

    public boolean getBooleanIndexed(final int pname, final int index, final ByteBuffer params) {
        return indexedState.getBooleanIndexed(pname, index, params);
    }

    public @Nullable Integer getIntegerIndexed(final int pname, final int index) {
        final Integer stateVal = indexedState.getIntegerIndexed(pname, index);
        if (stateVal != null) {
            return stateVal;
        }
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_INT_INDEXED) {
            final long key = indexedConstKey(pname, index);
            if (indexedIntConstantCache.containsKey(key)) {
                return indexedIntConstantCache.get(key);
            }
        }
        return null;
    }

    public boolean getIntegerIndexed(final int pname, final int index, final IntBuffer params) {
        if (indexedState.getIntegerIndexed(pname, index, params)) {
            return true;
        }
        if (!IndexedGlState.isMultiValueIndexedPname(pname) && params.remaining() >= 1) {
            final Integer single = getIntegerIndexed(pname, index);
            if (single != null) {
                params.put(params.position(), single);
                return true;
            }
        }
        return false;
    }

    public @Nullable Long getInteger64Indexed(final int pname, final int index) {
        final Long stateVal = indexedState.getInteger64Indexed(pname, index);
        if (stateVal != null) {
            return stateVal;
        }
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_INT_INDEXED) {
            final long key = indexedConstKey(pname, index);
            if (indexedIntConstantCache.containsKey(key)) {
                return (long) indexedIntConstantCache.get(key);
            }
        }
        return null;
    }

    public boolean getInteger64Indexed(final int pname, final int index, final LongBuffer params) {
        if (indexedState.getInteger64Indexed(pname, index, params)) {
            return true;
        }
        if (!IndexedGlState.isMultiValueIndexedPname(pname) && params.remaining() >= 1) {
            final Long single = getInteger64Indexed(pname, index);
            if (single != null) {
                params.put(params.position(), single);
                return true;
            }
        }
        return false;
    }

    public @Nullable Float getFloatIndexed(final int pname, final int index) {
        final Float stateVal = indexedState.getFloatIndexed(pname, index);
        if (stateVal != null) {
            return stateVal;
        }
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_INT_INDEXED) {
            final long key = indexedConstKey(pname, index);
            if (indexedIntConstantCache.containsKey(key)) {
                return (float) indexedIntConstantCache.get(key);
            }
        }
        return null;
    }

    public boolean getFloatIndexed(final int pname, final int index, final FloatBuffer params) {
        if (indexedState.getFloatIndexed(pname, index, params)) {
            return true;
        }
        if (!IndexedGlState.isMultiValueIndexedPname(pname) && params.remaining() >= 1) {
            final Float single = getFloatIndexed(pname, index);
            if (single != null) {
                params.put(params.position(), single);
                return true;
            }
        }
        return false;
    }

    public @Nullable Double getDoubleIndexed(final int pname, final int index) {
        final Double stateVal = indexedState.getDoubleIndexed(pname, index);
        if (stateVal != null) {
            return stateVal;
        }
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_INT_INDEXED) {
            final long key = indexedConstKey(pname, index);
            if (indexedIntConstantCache.containsKey(key)) {
                return (double) indexedIntConstantCache.get(key);
            }
        }
        return null;
    }

    public boolean getDoubleIndexed(final int pname, final int index, final DoubleBuffer params) {
        if (indexedState.getDoubleIndexed(pname, index, params)) {
            return true;
        }
        if (!IndexedGlState.isMultiValueIndexedPname(pname) && params.remaining() >= 1) {
            final Double single = getDoubleIndexed(pname, index);
            if (single != null) {
                params.put(params.position(), single);
                return true;
            }
        }
        return false;
    }

    public @Nullable String cachedStringIndexed(final int name, final int index) {
        return stringIndexedCache.get(indexedConstKey(name, index));
    }

    public void adoptStringIndexed(final int name, final int index, final @Nullable String value) {
        if (value != null && index >= 0) {
            stringIndexedCache.put(indexedConstKey(name, index), value);
        }
    }

    private static long indexedConstKey(final int pname, final int index) {
        return ((long) pname << 32) | (index & 0xFFFFFFFFL);
    }

    private @Nullable Double getDoubleDirect(final int pname) {
        switch (pname) {
            case GL11.GL_ALPHA_TEST_REF :
                return alphaRefValid ? (double) alphaRef : null;
            case GL11.GL_LINE_WIDTH :
                return lineWidthValid ? (double) lineWidth : null;
            case GL11.GL_POINT_SIZE :
                return pointSizeValid ? (double) pointSize : null;
            case GL11.GL_POLYGON_OFFSET_FACTOR :
                return polygonOffsetValid ? (double) polygonOffsetFactor : null;
            case GL11.GL_POLYGON_OFFSET_UNITS :
                return polygonOffsetValid ? (double) polygonOffsetUnits : null;
            case GL11.GL_DEPTH_CLEAR_VALUE :
                return clearDepthValid ? clearDepth : null;
            case GL11.GL_DEPTH_RANGE :
                return depthRangeValid ? depthRangeNear : null;
            default : {
                return floatConstantCache.containsKey(pname) ? (double) floatConstantCache.get(pname) : null;
            }
        }
    }

    private @Nullable Integer activeAuxTextureBinding(final int auxSlot) {
        if (!activeTextureValid) {
            return null;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (auxTextureValidMask[auxSlot] & (1 << unit)) == 0) {
            return null;
        }
        return auxTextureBindings[auxSlot][unit];
    }

    /**
     * glGetBoolean(pname, ByteBuffer) 仿真：支持 4 值 GL_COLOR_WRITEMASK 以及全部已跟踪单值状态。
     */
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
        if (isMultiValuePname(pname) || params.remaining() < 1) {
            return false;
        }
        final Boolean single = getBooleanConverted(pname);
        if (single == null) {
            return false;
        }
        params.put(params.position(), (byte) (single ? 1 : 0));
        return true;
    }

    /**
     * glGetInteger(pname, IntBuffer) 仿真：支持多值状态与全部已跟踪单值枚举，不推进 position。
     */
    public boolean getInteger(final int pname, final IntBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_VIEWPORT :
                if (!viewportValid || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, viewport, 0, 4);
                return true;
            case GL11.GL_SCISSOR_BOX :
                if (!scissorBoxValid || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, scissorBox, 0, 4);
                return true;
            case GL11.GL_COLOR_WRITEMASK :
                if (!colorMaskValid || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, (colorMaskBits & 1) != 0 ? 1 : 0);
                params.put(pos + 1, (colorMaskBits & 2) != 0 ? 1 : 0);
                params.put(pos + 2, (colorMaskBits & 4) != 0 ? 1 : 0);
                params.put(pos + 3, (colorMaskBits & 8) != 0 ? 1 : 0);
                return true;
            case GL11.GL_POLYGON_MODE :
                if (!polygonModeValid || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, polygonModeFront);
                params.put(pos + 1, polygonModeBack);
                return true;
            case GL11.GL_MAX_VIEWPORT_DIMS : {
                final int[] dims = int2ConstantCache.get(pname);
                if (dims == null || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, dims[0]);
                params.put(pos + 1, dims[1]);
                return true;
            }
            default :
                break;
        }
        if (isMultiValuePname(pname) || params.remaining() < 1) {
            return false;
        }
        final Integer single = getInteger(pname);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    /**
     * glGetFloat(pname, FloatBuffer) 仿真：矩阵栈顶、向量状态、只读范围常量以及全部单值状态。
     */
    public boolean getFloat(final int pname, final FloatBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_MODELVIEW_MATRIX :
                return copyMatrixFloat(MODE_MODELVIEW, params, pos);
            case GL11.GL_PROJECTION_MATRIX :
                return copyMatrixFloat(MODE_PROJECTION, params, pos);
            case GL11.GL_TEXTURE_MATRIX :
                return copyMatrixFloat(MODE_TEXTURE, params, pos);
            case GL11.GL_VIEWPORT :
                if (!viewportValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, viewport[i]);
                }
                return true;
            case GL11.GL_SCISSOR_BOX :
                if (!scissorBoxValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, scissorBox[i]);
                }
                return true;
            case GL14.GL_BLEND_COLOR :
                if (!blendColorValid || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, blendColor, 0, 4);
                return true;
            case GL11.GL_COLOR_CLEAR_VALUE :
                if (!clearColorValid || params.remaining() < 4) {
                    return false;
                }
                params.put(pos, clearColor, 0, 4);
                return true;
            case GL11.GL_DEPTH_RANGE :
                if (!depthRangeValid || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, (float) depthRangeNear);
                params.put(pos + 1, (float) depthRangeFar);
                return true;
            case GL12.GL_ALIASED_POINT_SIZE_RANGE :
            case GL12.GL_SMOOTH_POINT_SIZE_RANGE :
            case GL12.GL_ALIASED_LINE_WIDTH_RANGE :
            case GL12.GL_SMOOTH_LINE_WIDTH_RANGE :
            case GL41.GL_VIEWPORT_BOUNDS_RANGE : {
                final float[] range = float2ConstantCache.get(pname);
                if (range == null || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, range[0]);
                params.put(pos + 1, range[1]);
                return true;
            }
            default :
                break;
        }
        if (isMultiValuePname(pname) || params.remaining() < 1) {
            return false;
        }
        final Float single = getFloat(pname);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    /**
     * glGetDouble(pname, DoubleBuffer) 仿真：矩阵栈顶、向量状态、只读范围常量以及全部单值状态。
     */
    public boolean getDouble(final int pname, final DoubleBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_MODELVIEW_MATRIX :
                return copyMatrixDouble(MODE_MODELVIEW, params, pos);
            case GL11.GL_PROJECTION_MATRIX :
                return copyMatrixDouble(MODE_PROJECTION, params, pos);
            case GL11.GL_TEXTURE_MATRIX :
                return copyMatrixDouble(MODE_TEXTURE, params, pos);
            case GL11.GL_VIEWPORT :
                if (!viewportValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, viewport[i]);
                }
                return true;
            case GL11.GL_SCISSOR_BOX :
                if (!scissorBoxValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, scissorBox[i]);
                }
                return true;
            case GL14.GL_BLEND_COLOR :
                if (!blendColorValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, blendColor[i]);
                }
                return true;
            case GL11.GL_COLOR_CLEAR_VALUE :
                if (!clearColorValid || params.remaining() < 4) {
                    return false;
                }
                for (int i = 0; i < 4; i++) {
                    params.put(pos + i, clearColor[i]);
                }
                return true;
            case GL11.GL_DEPTH_RANGE :
                if (!depthRangeValid || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, depthRangeNear);
                params.put(pos + 1, depthRangeFar);
                return true;
            case GL12.GL_ALIASED_POINT_SIZE_RANGE :
            case GL12.GL_SMOOTH_POINT_SIZE_RANGE :
            case GL12.GL_ALIASED_LINE_WIDTH_RANGE :
            case GL12.GL_SMOOTH_LINE_WIDTH_RANGE :
            case GL41.GL_VIEWPORT_BOUNDS_RANGE : {
                final float[] range = float2ConstantCache.get(pname);
                if (range == null || params.remaining() < 2) {
                    return false;
                }
                params.put(pos, range[0]);
                params.put(pos + 1, range[1]);
                return true;
            }
            default :
                break;
        }
        if (isMultiValuePname(pname) || params.remaining() < 1) {
            return false;
        }
        final Double single = getDouble(pname);
        if (single == null) {
            return false;
        }
        params.put(pos, single);
        return true;
    }

    private boolean copyMatrixFloat(final int mode, final FloatBuffer params, final int pos) {
        if (!isTopMatrixValid(mode) || params.remaining() < 16) {
            return false;
        }
        if (mode == MODE_TEXTURE) {
            final int unit = activeTextureUnitIndex();
            final float[] stack = texMatrixStacks[unit];
            if (stack == null) {
                writeIdentityFloat(params, pos);
                return true;
            }
            params.put(pos, stack, (texMatrixDepths[unit] - 1) * 16, 16);
            return true;
        }
        params.put(pos, matrixStacks[mode], topOffset(mode), 16);
        return true;
    }

    private boolean copyMatrixDouble(final int mode, final DoubleBuffer params, final int pos) {
        if (!isTopMatrixValid(mode) || params.remaining() < 16) {
            return false;
        }
        if (mode == MODE_TEXTURE) {
            final int unit = activeTextureUnitIndex();
            final float[] stack = texMatrixStacks[unit];
            if (stack == null) {
                writeIdentityDouble(params, pos);
                return true;
            }
            final int top = (texMatrixDepths[unit] - 1) * 16;
            for (int i = 0; i < 16; i++) {
                params.put(pos + i, stack[top + i]);
            }
            return true;
        }
        final float[] stack = matrixStacks[mode];
        final int top = topOffset(mode);
        for (int i = 0; i < 16; i++) {
            params.put(pos + i, stack[top + i]);
        }
        return true;
    }

    private static void writeIdentityFloat(final FloatBuffer params, final int pos) {
        for (int i = 0; i < 16; i++) {
            params.put(pos + i, (i % 5) == 0 ? 1.0f : 0.0f);
        }
    }

    private static void writeIdentityDouble(final DoubleBuffer params, final int pos) {
        for (int i = 0; i < 16; i++) {
            params.put(pos + i, (i % 5) == 0 ? 1.0 : 0.0);
        }
    }

    private static boolean isMultiValuePname(final int pname) {
        switch (pname) {
            case GL11.GL_VIEWPORT :
            case GL11.GL_SCISSOR_BOX :
            case GL11.GL_COLOR_WRITEMASK :
            case GL11.GL_POLYGON_MODE :
            case GL11.GL_DEPTH_RANGE :
            case GL14.GL_BLEND_COLOR :
            case GL11.GL_COLOR_CLEAR_VALUE :
            case GL11.GL_MODELVIEW_MATRIX :
            case GL11.GL_PROJECTION_MATRIX :
            case GL11.GL_TEXTURE_MATRIX :
            case GL11.GL_MAX_VIEWPORT_DIMS :
            case GL12.GL_ALIASED_POINT_SIZE_RANGE :
            case GL12.GL_SMOOTH_POINT_SIZE_RANGE :
            case GL12.GL_ALIASED_LINE_WIDTH_RANGE :
            case GL12.GL_SMOOTH_LINE_WIDTH_RANGE :
            case GL41.GL_VIEWPORT_BOUNDS_RANGE :
                return true;
            default :
                return false;
        }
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
        final int texGenIdx = GlCapRegistry.texGenIndex(pname);
        if (texGenIdx >= 0) {
            setActiveTexGenEnabled(texGenIdx, value);
            return;
        }
        final int bit = GlCapRegistry.bitIndexOf(pname);
        if (bit >= 0) {
            final long mask = 1L << bit;
            if (value) {
                capEnabledBits |= mask;
            } else {
                capEnabledBits &= ~mask;
            }
            capValidBits |= mask;
            if (pname == GL11.GL_BLEND) {
                indexedState.onEnableDisableBlendIndexed(0, value);
            } else if (pname == GL11.GL_SCISSOR_TEST) {
                indexedState.onEnableDisableScissorIndexed(0, value);
            }
        }
    }

    public void adoptColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        colorMaskBits = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        colorMaskValid = true;
        indexedState.onColorMaskIndexed(0, colorMaskBits);
    }

    public void adoptViewport(final int x, final int y, final int width, final int height) {
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
        viewportValid = true;
        indexedState.onViewportIndexed(0, x, y, width, height);
    }

    public void adoptScissorBox(final int x, final int y, final int width, final int height) {
        scissorBox[0] = x;
        scissorBox[1] = y;
        scissorBox[2] = width;
        scissorBox[3] = height;
        scissorBoxValid = true;
        indexedState.onScissorBoxIndexed(0, x, y, width, height);
    }

    public void adoptPolygonMode(final int front, final int back) {
        polygonModeFront = front;
        polygonModeBack = back;
        polygonModeValid = true;
    }

    public void adoptBlendColor(final float r, final float g, final float b, final float a) {
        blendColor[0] = r;
        blendColor[1] = g;
        blendColor[2] = b;
        blendColor[3] = a;
        blendColorValid = true;
    }

    public void adoptClearColor(final float r, final float g, final float b, final float a) {
        clearColor[0] = r;
        clearColor[1] = g;
        clearColor[2] = b;
        clearColor[3] = a;
        clearColorValid = true;
    }

    public void adoptDepthRange(final double zNear, final double zFar) {
        depthRangeNear = zNear;
        depthRangeFar = zFar;
        depthRangeValid = true;
        indexedState.onDepthRangeIndexed(0, zNear, zFar);
    }

    public void adoptAlphaRef(final float value) {
        alphaRef = value;
        alphaRefValid = true;
    }

    public void adoptFloat(final int pname, final float value) {
        switch (pname) {
            case GL11.GL_ALPHA_TEST_REF :
                alphaRef = value;
                alphaRefValid = true;
                break;
            case GL11.GL_LINE_WIDTH :
                lineWidth = value;
                lineWidthValid = true;
                break;
            case GL11.GL_POINT_SIZE :
                pointSize = value;
                pointSizeValid = true;
                break;
            case GL11.GL_POLYGON_OFFSET_FACTOR :
                polygonOffsetFactor = value;
                break;
            case GL11.GL_POLYGON_OFFSET_UNITS :
                polygonOffsetUnits = value;
                break;
            case GL11.GL_DEPTH_CLEAR_VALUE :
                clearDepth = value;
                clearDepthValid = true;
                break;
            default :
                if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_FLOAT_1) {
                    floatConstantCache.put(pname, value);
                }
                break;
        }
    }

    public void adoptDouble(final int pname, final double value) {
        if (pname == GL11.GL_DEPTH_CLEAR_VALUE) {
            clearDepth = value;
            clearDepthValid = true;
            return;
        }
        adoptFloat(pname, (float) value);
    }

    public void adoptInteger(final int pname, final int value) {
        switch (pname) {
            case GL20.GL_CURRENT_PROGRAM :
                currentProgram = value;
                break;
            case GL41.GL_PROGRAM_PIPELINE_BINDING :
                programPipelineBinding = value;
                programPipelineBindingValid = true;
                break;
            case GL13.GL_ACTIVE_TEXTURE :
                activeTexture = value;
                activeTextureValid = true;
                break;
            case GL11.GL_DRAW_BUFFER :
                drawBuffer = value;
                drawBufferValid = true;
                break;
            case GL11.GL_TEXTURE_BINDING_2D :
                if (value > 0) {
                    addTextureName(value);
                    markTexture2d(value);
                }
                if (activeTextureValid) {
                    final int unit = activeTexture - GL13.GL_TEXTURE0;
                    if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                        texture2dBinding[unit] = value;
                        texture2dBindingValidMask |= (1 << unit);
                    }
                }
                break;
            case GL11.GL_TEXTURE_BINDING_1D :
                adoptAuxTextureBinding(AUX_TEX_1D, value);
                break;
            case GL12.GL_TEXTURE_BINDING_3D :
                adoptAuxTextureBinding(AUX_TEX_3D, value);
                break;
            case GL13.GL_TEXTURE_BINDING_CUBE_MAP :
                adoptAuxTextureBinding(AUX_TEX_CUBE_MAP, value);
                break;
            case GL30.GL_TEXTURE_BINDING_2D_ARRAY :
                adoptAuxTextureBinding(AUX_TEX_2D_ARRAY, value);
                break;
            case GL31.GL_TEXTURE_BINDING_RECTANGLE :
                adoptAuxTextureBinding(AUX_TEX_RECTANGLE, value);
                break;
            case GL31.GL_TEXTURE_BINDING_BUFFER :
                adoptAuxTextureBinding(AUX_TEX_BUFFER, value);
                break;
            case GL33.GL_SAMPLER_BINDING :
                if (activeTextureValid) {
                    final int unit = activeTexture - GL13.GL_TEXTURE0;
                    if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                        samplerBindings[unit] = value;
                        samplerBindingValidMask |= (1 << unit);
                    }
                }
                break;
            case GL11.GL_MATRIX_MODE :
                matrixMode = value;
                matrixModeValid = true;
                break;
            case GL11.GL_BLEND_SRC :
            case GL14.GL_BLEND_SRC_RGB :
                blendSrcRgb = value;
                blendFuncValidMask |= BLEND_SRC_RGB_VALID;
                indexedState.adoptInteger64Indexed(GL14.GL_BLEND_SRC_RGB, 0, value);
                break;
            case GL11.GL_BLEND_DST :
            case GL14.GL_BLEND_DST_RGB :
                blendDstRgb = value;
                blendFuncValidMask |= BLEND_DST_RGB_VALID;
                indexedState.adoptInteger64Indexed(GL14.GL_BLEND_DST_RGB, 0, value);
                break;
            case GL14.GL_BLEND_SRC_ALPHA :
                blendSrcAlpha = value;
                blendFuncValidMask |= BLEND_SRC_ALPHA_VALID;
                indexedState.adoptInteger64Indexed(GL14.GL_BLEND_SRC_ALPHA, 0, value);
                break;
            case GL14.GL_BLEND_DST_ALPHA :
                blendDstAlpha = value;
                blendFuncValidMask |= BLEND_DST_ALPHA_VALID;
                indexedState.adoptInteger64Indexed(GL14.GL_BLEND_DST_ALPHA, 0, value);
                break;
            case GL14.GL_BLEND_EQUATION :
                blendEquationRgb = value;
                blendEquationValidMask |= BLEND_EQ_RGB_VALID;
                indexedState.adoptInteger64Indexed(GL14.GL_BLEND_EQUATION, 0, value);
                break;
            case GL20.GL_BLEND_EQUATION_ALPHA :
                blendEquationAlpha = value;
                blendEquationValidMask |= BLEND_EQ_ALPHA_VALID;
                indexedState.adoptInteger64Indexed(GL20.GL_BLEND_EQUATION_ALPHA, 0, value);
                break;
            case GL11.GL_ALPHA_TEST_FUNC :
                alphaFunc = value;
                alphaFuncValid = true;
                break;
            case GL11.GL_LOGIC_OP_MODE :
                logicOpMode = value;
                logicOpModeValid = true;
                break;
            case GL11.GL_DEPTH_WRITEMASK :
                depthMask = value != 0;
                depthMaskValid = true;
                break;
            case GL11.GL_DEPTH_FUNC :
                depthFunc = value;
                depthFuncValid = true;
                break;
            case GL11.GL_STENCIL_FUNC :
                stencilFunc = value;
                stencilFuncValidMask |= STENCIL_FUNC_VALID;
                break;
            case GL11.GL_STENCIL_REF :
                stencilRef = value;
                stencilFuncValidMask |= STENCIL_REF_VALID;
                break;
            case GL11.GL_STENCIL_VALUE_MASK :
                stencilValueMask = value;
                stencilFuncValidMask |= STENCIL_VALUE_MASK_VALID;
                break;
            case GL20.GL_STENCIL_BACK_FUNC :
                stencilBackFunc = value;
                stencilBackFuncValidMask |= STENCIL_FUNC_VALID;
                break;
            case GL20.GL_STENCIL_BACK_REF :
                stencilBackRef = value;
                stencilBackFuncValidMask |= STENCIL_REF_VALID;
                break;
            case GL20.GL_STENCIL_BACK_VALUE_MASK :
                stencilBackValueMask = value;
                stencilBackFuncValidMask |= STENCIL_VALUE_MASK_VALID;
                break;
            case GL11.GL_STENCIL_WRITEMASK :
                stencilWriteMask = value;
                stencilWriteMaskValid = true;
                break;
            case GL20.GL_STENCIL_BACK_WRITEMASK :
                stencilBackWriteMask = value;
                stencilBackWriteMaskValid = true;
                break;
            case GL11.GL_STENCIL_FAIL :
                stencilFail = value;
                stencilOpValidMask |= STENCIL_FAIL_VALID;
                break;
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL :
                stencilPassDepthFail = value;
                stencilOpValidMask |= STENCIL_PASS_DEPTH_FAIL_VALID;
                break;
            case GL11.GL_STENCIL_PASS_DEPTH_PASS :
                stencilPassDepthPass = value;
                stencilOpValidMask |= STENCIL_PASS_DEPTH_PASS_VALID;
                break;
            case GL20.GL_STENCIL_BACK_FAIL :
                stencilBackFail = value;
                stencilBackOpValidMask |= STENCIL_FAIL_VALID;
                break;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL :
                stencilBackPassDepthFail = value;
                stencilBackOpValidMask |= STENCIL_PASS_DEPTH_FAIL_VALID;
                break;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS :
                stencilBackPassDepthPass = value;
                stencilBackOpValidMask |= STENCIL_PASS_DEPTH_PASS_VALID;
                break;
            case GL11.GL_STENCIL_CLEAR_VALUE :
                clearStencil = value;
                clearStencilValid = true;
                break;
            case GL11.GL_CULL_FACE_MODE :
                cullFaceMode = value;
                cullFaceModeValid = true;
                break;
            case GL11.GL_FRONT_FACE :
                frontFace = value;
                frontFaceValid = true;
                break;
            case GL11.GL_SHADE_MODEL :
                shadeModel = value;
                shadeModelValid = true;
                break;
            case GL15.GL_ARRAY_BUFFER_BINDING :
                arrayBufferBinding = value;
                arrayBufferBindingValid = true;
                break;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING :
                elementArrayBufferBinding = value;
                elementArrayBufferBindingValid = true;
                if (vertexArrayBindingValid) {
                    if (vertexArrayBinding == 0) {
                        vao0ElementArrayBuffer = value;
                        vao0ElementArrayBufferValid = true;
                    } else {
                        vaoElementArrayBindings.put(vertexArrayBinding, value);
                    }
                }
                break;
            case GL31.GL_UNIFORM_BUFFER_BINDING :
                uniformBufferBinding = value;
                uniformBufferBindingValid = true;
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING :
                shaderStorageBufferBinding = value;
                shaderStorageBufferBindingValid = true;
                break;
            case GL21.GL_PIXEL_PACK_BUFFER_BINDING :
                pixelPackBufferBinding = value;
                pixelPackBufferBindingValid = true;
                break;
            case GL21.GL_PIXEL_UNPACK_BUFFER_BINDING :
                pixelUnpackBufferBinding = value;
                pixelUnpackBufferBindingValid = true;
                break;
            case GL31.GL_TEXTURE_BUFFER :
                textureBufferBinding = value;
                textureBufferBindingValid = true;
                break;
            case GL31.GL_COPY_READ_BUFFER :
                copyReadBufferBinding = value;
                copyReadBufferBindingValid = true;
                break;
            case GL31.GL_COPY_WRITE_BUFFER :
                copyWriteBufferBinding = value;
                copyWriteBufferBindingValid = true;
                break;
            case GL30.GL_TRANSFORM_FEEDBACK_BUFFER_BINDING :
                transformFeedbackBufferBinding = value;
                transformFeedbackBufferBindingValid = true;
                break;
            case GL42.GL_ATOMIC_COUNTER_BUFFER_BINDING :
                atomicCounterBufferBinding = value;
                atomicCounterBufferBindingValid = true;
                break;
            case GL40.GL_DRAW_INDIRECT_BUFFER_BINDING :
                drawIndirectBufferBinding = value;
                drawIndirectBufferBindingValid = true;
                break;
            case GL43.GL_DISPATCH_INDIRECT_BUFFER_BINDING :
                dispatchIndirectBufferBinding = value;
                dispatchIndirectBufferBindingValid = true;
                break;
            case GL44.GL_QUERY_BUFFER_BINDING :
                queryBufferBinding = value;
                queryBufferBindingValid = true;
                break;
            case GL30.GL_VERTEX_ARRAY_BINDING :
                vertexArrayBinding = value;
                vertexArrayBindingValid = true;
                break;
            case GL30.GL_DRAW_FRAMEBUFFER_BINDING :
                drawFramebufferBinding = value;
                drawFramebufferBindingValid = true;
                break;
            case GL30.GL_READ_FRAMEBUFFER_BINDING :
                readFramebufferBinding = value;
                readFramebufferBindingValid = true;
                break;
            case GL30.GL_RENDERBUFFER_BINDING :
                renderbufferBinding = value;
                renderbufferBindingValid = true;
                break;
            default : {
                final int pixelSlot = pixelStoreSlot(pname);
                if (pixelSlot >= 0) {
                    pixelStoreValues[pixelSlot] = value;
                    pixelStoreValidMask |= (1 << pixelSlot);
                    return;
                }
                final GlConstantRegistry.Kind kind = GlConstantRegistry.kindOf(pname);
                if (kind == GlConstantRegistry.Kind.CONTEXT_INT_1) {
                    intConstantCache.put(pname, value);
                } else if (kind == GlConstantRegistry.Kind.CONTEXT_LONG_1) {
                    // 仅在不截断的情况下才由 32 位入口写入，避免把大于 Integer.MAX_VALUE 的 64 位常量截断缓存。
                    if (value >= 0 && value < Integer.MAX_VALUE) {
                        longConstantCache.put(pname, value);
                    }
                } else if (kind == GlConstantRegistry.Kind.FRAMEBUFFER_INT_1) {
                    adoptFramebufferConstant(pname, value);
                } else if (pname == GL11.GL_TEXTURE_2D
                        || GlCapRegistry.texGenIndex(pname) >= 0
                        || GlCapRegistry.bitIndexOf(pname) >= 0) {
                    adoptBoolean(pname, value != 0);
                }
                break;
            }
        }
    }

    public void adoptInteger64(final int pname, final long value) {
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_LONG_1) {
            longConstantCache.put(pname, value);
            return;
        }
        adoptInteger(pname, IndexedGlState.clampToInt(value));
    }

    public void adoptIntegerIndexed(final int pname, final int index, final int value) {
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_INT_INDEXED) {
            if (index >= 0) {
                indexedIntConstantCache.put(indexedConstKey(pname, index), value);
            }
            return;
        }
        adoptInteger64Indexed(pname, index, value);
    }

    public void adoptInteger64Indexed(final int pname, final int index, final long value) {
        if (GlConstantRegistry.kindOf(pname) == GlConstantRegistry.Kind.CONTEXT_INT_INDEXED) {
            if (index >= 0) {
                indexedIntConstantCache.put(indexedConstKey(pname, index), IndexedGlState.clampToInt(value));
            }
            return;
        }
        indexedState.adoptInteger64Indexed(pname, index, value);
        if (index == 0) {
            switch (pname) {
                case GL11.GL_BLEND_SRC :
                case GL14.GL_BLEND_SRC_RGB :
                    blendSrcRgb = (int) value;
                    blendFuncValidMask |= BLEND_SRC_RGB_VALID;
                    break;
                case GL11.GL_BLEND_DST :
                case GL14.GL_BLEND_DST_RGB :
                    blendDstRgb = (int) value;
                    blendFuncValidMask |= BLEND_DST_RGB_VALID;
                    break;
                case GL14.GL_BLEND_SRC_ALPHA :
                    blendSrcAlpha = (int) value;
                    blendFuncValidMask |= BLEND_SRC_ALPHA_VALID;
                    break;
                case GL14.GL_BLEND_DST_ALPHA :
                    blendDstAlpha = (int) value;
                    blendFuncValidMask |= BLEND_DST_ALPHA_VALID;
                    break;
                case GL14.GL_BLEND_EQUATION :
                    blendEquationRgb = (int) value;
                    blendEquationValidMask |= BLEND_EQ_RGB_VALID;
                    break;
                case GL20.GL_BLEND_EQUATION_ALPHA :
                    blendEquationAlpha = (int) value;
                    blendEquationValidMask |= BLEND_EQ_ALPHA_VALID;
                    break;
                case GL11.GL_BLEND :
                case GL11.GL_SCISSOR_TEST :
                    adoptBoolean(pname, value != 0L);
                    break;
                default :
                    break;
            }
        }
    }

    public void adoptEnabledIndexed(final int cap, final int index, final boolean enabled) {
        adoptInteger64Indexed(cap, index, enabled ? 1L : 0L);
    }

    public void adoptBooleanIndexed(final int pname, final int index, final boolean value) {
        adoptInteger64Indexed(pname, index, value ? 1L : 0L);
    }

    public void adoptColorMaskIndexed(final int index, final boolean r, final boolean g,
                                      final boolean b, final boolean a) {
        final int bits = (r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (a ? 8 : 0);
        indexedState.onColorMaskIndexed(index, bits);
        if (index == 0) {
            colorMaskBits = bits;
            colorMaskValid = true;
        }
    }

    public void adoptViewportIndexed(final int index, final float x, final float y,
                                     final float width, final float height) {
        indexedState.onViewportIndexed(index, x, y, width, height);
        if (index == 0) {
            viewport[0] = Math.round(x);
            viewport[1] = Math.round(y);
            viewport[2] = Math.round(width);
            viewport[3] = Math.round(height);
            viewportValid = true;
        }
    }

    public void adoptScissorBoxIndexed(final int index, final int x, final int y,
                                       final int width, final int height) {
        indexedState.onScissorBoxIndexed(index, x, y, width, height);
        if (index == 0) {
            scissorBox[0] = x;
            scissorBox[1] = y;
            scissorBox[2] = width;
            scissorBox[3] = height;
            scissorBoxValid = true;
        }
    }

    public void adoptDepthRangeIndexed(final int index, final double zNear, final double zFar) {
        indexedState.onDepthRangeIndexed(index, zNear, zFar);
        if (index == 0) {
            depthRangeNear = zNear;
            depthRangeFar = zFar;
            depthRangeValid = true;
        }
    }

    private void adoptAuxTextureBinding(final int auxSlot, final int value) {
        if (value > 0) {
            addTextureName(value);
            markNon2dTexture(value, auxSlot);
        }
        if (!activeTextureValid) {
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
            auxTextureBindings[auxSlot][unit] = value;
            auxTextureValidMask[auxSlot] |= (1 << unit);
        }
    }

    private void invalidateVolatileNonTextureState() {
        tex2dEnabledValidMask = 0;
        Arrays.fill(texGenValidMask, 0);
        texEnvValidMask = 0;
        capValidBits = 0L;
        blendFuncValidMask = 0;
        blendEquationValidMask = 0;
        alphaFuncValid = false;
        alphaRefValid = false;
        colorMaskValid = false;
        logicOpModeValid = false;
        blendColorValid = false;
        clearColorValid = false;
        scissorBoxValid = false;
        depthMaskValid = false;
        depthFuncValid = false;
        clearDepthValid = false;
        stencilFuncValidMask = 0;
        stencilBackFuncValidMask = 0;
        stencilWriteMaskValid = false;
        stencilBackWriteMaskValid = false;
        stencilOpValidMask = 0;
        stencilBackOpValidMask = 0;
        clearStencilValid = false;
        cullFaceModeValid = false;
        frontFaceValid = false;
        polygonModeValid = false;
        polygonOffsetValid = false;
        lineWidthValid = false;
        pointSizeValid = false;
        shadeModelValid = false;
        indexedState.invalidateBlendEnabledAll();
        indexedState.invalidateScissorEnabledAll();
        indexedState.invalidateColorMaskAll();
        indexedState.invalidateBlendFuncAll();
        indexedState.invalidateBlendEquationAll();
        indexedState.invalidateScissorBoxesAll();
    }

    public void invalidateAfterRetainedListReplay(final VertexStream.@Nullable RetainedSideEffects fx) {
        if (fx == null || !fx.hasAnyInvalidation()) {
            return;
        }
        // VertexStream 不记录 glActiveTexture，列表内的纹理绑定与 GL_TEXTURE_2D 开关仅影响当前活跃纹理单元。
        if (fx.mutatesTex2dBinding || fx.mutatesTex2dEnable) {
            final int unit = activeTextureValid ? (activeTexture - GL13.GL_TEXTURE0) : -1;
            if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                final int clearBit = ~(1 << unit);
                if (fx.mutatesTex2dBinding) {
                    texture2dBindingValidMask &= clearBit;
                }
                if (fx.mutatesTex2dEnable) {
                    tex2dEnabledValidMask &= clearBit;
                }
            } else {
                if (fx.mutatesTex2dBinding) {
                    texture2dBindingValidMask = 0;
                }
                if (fx.mutatesTex2dEnable) {
                    tex2dEnabledValidMask = 0;
                }
            }
        }
        if (fx.mutatesUnknownCap) {
            capValidBits = 0L;
            Arrays.fill(texGenValidMask, 0);
            indexedState.invalidateBlendEnabledAll();
            indexedState.invalidateScissorEnabledAll();
        } else if (fx.mutatedCapMask != 0L) {
            capValidBits &= ~fx.mutatedCapMask;
            if ((fx.mutatedCapMask & GlCapRegistry.CAP_MASK_BLEND) != 0L) {
                indexedState.invalidateBlendEnabledAll();
            }
            final int scissorBit = GlCapRegistry.bitIndexOf(GL11.GL_SCISSOR_TEST);
            if (scissorBit >= 0 && (fx.mutatedCapMask & (1L << scissorBit)) != 0L) {
                indexedState.invalidateScissorEnabledAll();
            }
        }
        if (fx.mutatesBlendFunc) {
            blendFuncValidMask = 0;
            indexedState.invalidateBlendFuncAll();
        }
        if (fx.mutatesAlphaFunc) {
            alphaFuncValid = false;
            alphaRefValid = false;
        }
        if (fx.mutatesColorMask) {
            colorMaskValid = false;
            indexedState.invalidateColorMaskAll();
        }
        if (fx.mutatesStencil) {
            stencilFuncValidMask = 0;
            stencilBackFuncValidMask = 0;
            stencilOpValidMask = 0;
            stencilBackOpValidMask = 0;
        }
        if (fx.mutatesLineWidth) {
            lineWidthValid = false;
        }
        final boolean enteredTextureOrUnknownMode = !matrixModeValid || matrixMode == GL11.GL_TEXTURE;
        if (fx.mutatesMatrixMode) {
            matrixModeValid = false;
        }
        if (fx.mutatesMatrices) {
            matrixStackDepthValid = false;
            matrixValidMask[MODE_MODELVIEW] = 0L;
            matrixValidMask[MODE_PROJECTION] = 0L;
            if (enteredTextureOrUnknownMode || fx.touchedTextureMatrixMode) {
                invalidateAllTextureMatrices();
                texMatrixDepthValidMask = 0;
            }
        }
    }

    public void invalidateAfterRetainedListReplay(final boolean mutatesState,
                                                  final boolean mutatesMatrices,
                                                  final boolean embedsTextures) {
        if (embedsTextures) {
            activeTextureValid = false;
            texture2dBindingValidMask = 0;
            Arrays.fill(auxTextureValidMask, 0);
        }
        if (mutatesState) {
            invalidateVolatileNonTextureState();
        }
        if (mutatesMatrices) {
            matrixModeValid = false;
            matrixStackDepthValid = false;
            for (int mode = 0; mode < NON_TEX_MODE_COUNT; mode++) {
                matrixValidMask[mode] = 0L;
            }
            invalidateAllTextureMatrices();
            texMatrixDepthValidMask = 0;
        }
    }

    /**
     * 屏障后的权威快照覆盖全部跟踪状态。
     */
    public void adoptSnapshot(final GlStateSnapshot snapshot) {
        currentProgram = snapshot.currentProgram;
        programPipelineBinding = snapshot.programPipelineBinding;
        programPipelineBindingValid = snapshot.programPipelineBindingValid;
        activeTexture = snapshot.activeTexture;
        activeTextureValid = true;
        drawBuffer = snapshot.drawBuffer;
        drawBufferValid = true;
        System.arraycopy(snapshot.viewport, 0, viewport, 0, 4);
        viewportValid = true;
        depthRangeNear = snapshot.depthRangeNear;
        depthRangeFar = snapshot.depthRangeFar;
        depthRangeValid = true;
        System.arraycopy(snapshot.scissorBox, 0, scissorBox, 0, 4);
        scissorBoxValid = true;
        System.arraycopy(snapshot.texture2dBinding, 0, texture2dBinding, 0, MAX_TEXTURE_UNITS);
        texture2dBindingValidMask = -1;
        for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
            final int tex = texture2dBinding[unit];
            if (tex > 0) {
                addTextureName(tex);
                markTexture2d(tex);
            }
        }
        Arrays.fill(auxTextureValidMask, 0);
        samplerBindingValidMask = 0;
        matrixMode = snapshot.matrixMode;
        matrixModeValid = true;
        matrixStackDepthValid = false;
        attribStackDepthValid = false;
        clientStackDepthValid = false;
        adoptMatrixTop(MODE_MODELVIEW, snapshot.modelviewTop);
        adoptMatrixTop(MODE_PROJECTION, snapshot.projectionTop);
        Arrays.fill(texMatrixDepths, 1);
        texMatrixDepthValidMask = 0;
        if (snapshot.allTextureMatricesCaptured && snapshot.textureMatrixTops != null) {
            for (int unit = 0; unit < MAX_TEXTURE_UNITS; unit++) {
                final float[] captured = snapshot.textureMatrixTops[unit];
                if (captured != null) {
                    System.arraycopy(captured, 0, ensureTextureMatrixStack(unit), 0, 16);
                    texMatrixValidMask[unit] = 1L;
                } else {
                    texMatrixValidMask[unit] = 0L;
                }
            }
        } else {
            invalidateAllTextureMatrices();
            final int activeIdx = snapshot.activeTexture - GL13.GL_TEXTURE0;
            if (activeIdx >= 0 && activeIdx < MAX_TEXTURE_UNITS) {
                System.arraycopy(snapshot.textureMatrixTop, 0, ensureTextureMatrixStack(activeIdx), 0, 16);
                texMatrixValidMask[activeIdx] = 1L;
            }
        }
        tex2dEnabledMask = snapshot.tex2dEnabledMask;
        tex2dEnabledValidMask = -1;
        System.arraycopy(snapshot.texGenEnabledMask, 0, texGenEnabledMask, 0, GlCapRegistry.TEX_GEN_COUNT);
        Arrays.fill(texGenValidMask, -1);
        texEnvNonDefaultMask = snapshot.texEnvNonDefaultMask;
        texEnvValidMask = -1;
        capEnabledBits = snapshot.capEnabledBits;
        capValidBits = snapshot.capValidBits;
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
        logicOpMode = snapshot.logicOpMode;
        logicOpModeValid = true;
        System.arraycopy(snapshot.blendColor, 0, blendColor, 0, 4);
        blendColorValid = true;
        System.arraycopy(snapshot.clearColor, 0, clearColor, 0, 4);
        clearColorValid = true;
        depthMask = snapshot.depthMask;
        depthMaskValid = true;
        depthFunc = snapshot.depthFunc;
        depthFuncValid = true;
        clearDepth = snapshot.clearDepth;
        clearDepthValid = true;
        stencilFunc = snapshot.stencilFunc;
        stencilRef = snapshot.stencilRef;
        stencilValueMask = snapshot.stencilValueMask;
        stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilBackFunc = snapshot.stencilBackFunc;
        stencilBackRef = snapshot.stencilBackRef;
        stencilBackValueMask = snapshot.stencilBackValueMask;
        stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;
        stencilWriteMask = snapshot.stencilWriteMask;
        stencilWriteMaskValid = true;
        stencilBackWriteMask = snapshot.stencilBackWriteMask;
        stencilBackWriteMaskValid = true;
        stencilFail = snapshot.stencilFail;
        stencilPassDepthFail = snapshot.stencilPassDepthFail;
        stencilPassDepthPass = snapshot.stencilPassDepthPass;
        stencilOpValidMask = STENCIL_OP_ALL_VALID;
        stencilBackFail = snapshot.stencilBackFail;
        stencilBackPassDepthFail = snapshot.stencilBackPassDepthFail;
        stencilBackPassDepthPass = snapshot.stencilBackPassDepthPass;
        stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
        clearStencil = snapshot.clearStencil;
        clearStencilValid = true;
        cullFaceMode = snapshot.cullFaceMode;
        cullFaceModeValid = true;
        frontFace = snapshot.frontFace;
        frontFaceValid = true;
        polygonModeFront = snapshot.polygonModeFront;
        polygonModeBack = snapshot.polygonModeBack;
        polygonModeValid = true;
        polygonOffsetFactor = snapshot.polygonOffsetFactor;
        polygonOffsetUnits = snapshot.polygonOffsetUnits;
        polygonOffsetValid = true;
        lineWidth = snapshot.lineWidth;
        lineWidthValid = true;
        pointSize = snapshot.pointSize;
        pointSizeValid = true;
        shadeModel = snapshot.shadeModel;
        shadeModelValid = true;
        pixelStoreValidMask = 0;
        arrayBufferBinding = snapshot.arrayBufferBinding;
        arrayBufferBindingValid = true;
        elementArrayBufferBinding = snapshot.elementArrayBufferBinding;
        elementArrayBufferBindingValid = true;
        uniformBufferBindingValid = false;
        shaderStorageBufferBindingValid = false;
        pixelPackBufferBindingValid = false;
        pixelUnpackBufferBindingValid = false;
        textureBufferBindingValid = false;
        copyReadBufferBindingValid = false;
        copyWriteBufferBindingValid = false;
        transformFeedbackBufferBindingValid = false;
        atomicCounterBufferBindingValid = false;
        drawIndirectBufferBindingValid = false;
        dispatchIndirectBufferBindingValid = false;
        queryBufferBindingValid = false;
        indexedState.invalidateAfterSnapshot(snapshot);
        vertexArrayBinding = snapshot.vertexArrayBinding;
        vertexArrayBindingValid = snapshot.vertexArrayBindingValid;
        vaoElementArrayBindings.clear();
        if (snapshot.vertexArrayBindingValid) {
            if (snapshot.vertexArrayBinding == 0) {
                vao0ElementArrayBuffer = snapshot.elementArrayBufferBinding;
                vao0ElementArrayBufferValid = true;
            } else {
                vao0ElementArrayBufferValid = false;
                vaoElementArrayBindings.put(snapshot.vertexArrayBinding, snapshot.elementArrayBufferBinding);
            }
        } else {
            vao0ElementArrayBufferValid = false;
        }
        drawFramebufferBinding = snapshot.drawFramebufferBinding;
        drawFramebufferBindingValid = snapshot.drawFramebufferBindingValid;
        readFramebufferBinding = snapshot.readFramebufferBinding;
        readFramebufferBindingValid = snapshot.readFramebufferBindingValid;
        renderbufferBinding = snapshot.renderbufferBinding;
        renderbufferBindingValid = snapshot.renderbufferBindingValid;
    }

    private void adoptMatrixTop(final int mode, final float[] top) {
        matrixDepths[mode] = 1;
        matrixValidMask[mode] = 1L;
        System.arraycopy(top, 0, matrixStacks[mode], 0, 16);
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
            case GL11.GL_MODELVIEW :
                return MODE_MODELVIEW;
            case GL11.GL_PROJECTION :
                return MODE_PROJECTION;
            case GL11.GL_TEXTURE :
                return MODE_TEXTURE;
            default :
                return -1;
        }
    }

    private static int auxTexTargetSlot(final int target) {
        switch (target) {
            case GL11.GL_TEXTURE_1D :
                return AUX_TEX_1D;
            case GL12.GL_TEXTURE_3D :
                return AUX_TEX_3D;
            case GL13.GL_TEXTURE_CUBE_MAP :
                return AUX_TEX_CUBE_MAP;
            case GL30.GL_TEXTURE_2D_ARRAY :
                return AUX_TEX_2D_ARRAY;
            case GL31.GL_TEXTURE_RECTANGLE :
                return AUX_TEX_RECTANGLE;
            case GL31.GL_TEXTURE_BUFFER :
                return AUX_TEX_BUFFER;
            default :
                return -1;
        }
    }

    private static int pixelStoreSlot(final int pname) {
        switch (pname) {
            case GL11.GL_UNPACK_ALIGNMENT :
                return PIXEL_UNPACK_ALIGNMENT;
            case GL11.GL_PACK_ALIGNMENT :
                return PIXEL_PACK_ALIGNMENT;
            case GL11.GL_UNPACK_ROW_LENGTH :
                return PIXEL_UNPACK_ROW_LENGTH;
            case GL11.GL_PACK_ROW_LENGTH :
                return PIXEL_PACK_ROW_LENGTH;
            case GL11.GL_UNPACK_SKIP_ROWS :
                return PIXEL_UNPACK_SKIP_ROWS;
            case GL11.GL_PACK_SKIP_ROWS :
                return PIXEL_PACK_SKIP_ROWS;
            case GL11.GL_UNPACK_SKIP_PIXELS :
                return PIXEL_UNPACK_SKIP_PIXELS;
            case GL11.GL_PACK_SKIP_PIXELS :
                return PIXEL_PACK_SKIP_PIXELS;
            case GL11.GL_UNPACK_LSB_FIRST :
                return PIXEL_UNPACK_LSB_FIRST;
            case GL11.GL_PACK_LSB_FIRST :
                return PIXEL_PACK_LSB_FIRST;
            case GL11.GL_UNPACK_SWAP_BYTES :
                return PIXEL_UNPACK_SWAP_BYTES;
            case GL11.GL_PACK_SWAP_BYTES :
                return PIXEL_PACK_SWAP_BYTES;
            default :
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

    /**
     * 列主序 4x4 原地右乘：{@code stack[top] = stack[top] * operand}。
     */
    private void multiplyInPlace(final float[] stack, final int top, final float[] operand) {
        final float[] result = matrixResultScratch;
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
