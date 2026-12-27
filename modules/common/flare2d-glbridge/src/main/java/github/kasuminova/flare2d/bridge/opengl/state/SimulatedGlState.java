package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL41;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 主录制线程本地簿记 OpenGL 1.1～4.6 标准渲染状态；aux 提交后必须通过屏障再同步，实例非线程安全。
 */
public final class SimulatedGlState {
    private static final Logger LOGGER = Logger.getLogger(SimulatedGlState.class);
    public static final int MAX_TEXTURE_UNITS = 32;
    public static final int MAX_MATRIX_STACK  = 64;
    public static final int MAX_ATTRIB_STACK  = 64;

    private static final int MODE_MODELVIEW  = 0;
    private static final int MODE_PROJECTION = 1;
    private static final int MODE_TEXTURE    = 2;
    private static final int MODE_COUNT      = 3;

    // 除 GL_TEXTURE_2D 外的 6 个常用纹理目标（按活跃纹理单元独立追踪绑定句柄）
    private static final int AUX_TEX_1D         = 0;
    private static final int AUX_TEX_3D         = 1;
    private static final int AUX_TEX_CUBE_MAP   = 2;
    private static final int AUX_TEX_2D_ARRAY   = 3;
    private static final int AUX_TEX_RECTANGLE  = 4;
    private static final int AUX_TEX_BUFFER     = 5;
    private static final int AUX_TEX_COUNT      = 6;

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

    private static final int STENCIL_FAIL_VALID            = 1 << 0;
    private static final int STENCIL_PASS_DEPTH_FAIL_VALID = 1 << 1;
    private static final int STENCIL_PASS_DEPTH_PASS_VALID = 1 << 2;
    private static final int STENCIL_OP_ALL_VALID          = 0x7;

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
    /** 未知显示列表按保守范围使可变状态失效，不清除既有纹理对象尺寸缓存（除非列表内显式编译了 glTexImage2D）。 */
    private static final int LIST_SIDE_ALL             = LIST_SIDE_ACTIVE_TEXTURE
            | LIST_SIDE_TEX2D_BINDING
            | LIST_SIDE_DRAW_BUFFER
            | LIST_SIDE_VIEWPORT
            | LIST_SIDE_MATRIX_MODE
            | LIST_SIDE_MATRICES
            | LIST_SIDE_TEX_MATRIX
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

    private static final long SLICE_TOUCH_PROGRAM            = 1L << 0;
    private static final long SLICE_TOUCH_ACTIVE_TEXTURE     = 1L << 1;
    private static final long SLICE_TOUCH_DRAW_BUFFER        = 1L << 2;
    private static final long SLICE_TOUCH_VIEWPORT           = 1L << 3;
    private static final long SLICE_TOUCH_SCISSOR_BOX        = 1L << 4;
    private static final long SLICE_TOUCH_BLEND_FUNC         = 1L << 5;
    private static final long SLICE_TOUCH_BLEND_EQ           = 1L << 6;
    private static final long SLICE_TOUCH_ALPHA_FUNC         = 1L << 7;
    private static final long SLICE_TOUCH_COLOR_MASK         = 1L << 8;
    private static final long SLICE_TOUCH_DEPTH_MASK         = 1L << 9;
    private static final long SLICE_TOUCH_DEPTH_FUNC         = 1L << 10;
    private static final long SLICE_TOUCH_CLEAR_DEPTH        = 1L << 11;
    private static final long SLICE_TOUCH_STENCIL_FUNC_FRONT = 1L << 12;
    private static final long SLICE_TOUCH_STENCIL_FUNC_BACK  = 1L << 13;
    private static final long SLICE_TOUCH_STENCIL_MASK_FRONT = 1L << 14;
    private static final long SLICE_TOUCH_STENCIL_MASK_BACK  = 1L << 15;
    private static final long SLICE_TOUCH_CLEAR_STENCIL      = 1L << 16;
    private static final long SLICE_TOUCH_STENCIL_OP_FRONT   = 1L << 17;
    private static final long SLICE_TOUCH_STENCIL_OP_BACK    = 1L << 18;
    private static final long SLICE_TOUCH_CULL_FACE          = 1L << 19;
    private static final long SLICE_TOUCH_FRONT_FACE         = 1L << 20;
    private static final long SLICE_TOUCH_POLYGON_MODE       = 1L << 21;
    private static final long SLICE_TOUCH_POLYGON_OFFSET     = 1L << 22;
    private static final long SLICE_TOUCH_LINE_WIDTH         = 1L << 23;
    private static final long SLICE_TOUCH_POINT_SIZE         = 1L << 24;
    private static final long SLICE_TOUCH_SHADE_MODEL        = 1L << 25;
    private static final long SLICE_TOUCH_LOGIC_OP           = 1L << 26;
    private static final long SLICE_TOUCH_BLEND_COLOR        = 1L << 27;
    private static final long SLICE_TOUCH_CLEAR_COLOR        = 1L << 28;
    private static final long SLICE_TOUCH_DEPTH_RANGE        = 1L << 29;
    private static final long SLICE_TOUCH_ARRAY_BUFFER       = 1L << 30;
    private static final long SLICE_TOUCH_ELEMENT_BUFFER     = 1L << 31;
    private static final long SLICE_TOUCH_VAO                = 1L << 32;
    private static final long SLICE_TOUCH_DRAW_FBO           = 1L << 33;
    private static final long SLICE_TOUCH_READ_FBO           = 1L << 34;
    private static final long SLICE_TOUCH_EXTRA_BINDINGS     = 1L << 35;
    private static final long SLICE_TOUCH_PIXEL_STORE        = 1L << 36;
    private static final long SLICE_TOUCH_PROGRAM_PIPELINE   = 1L << 37;

    private static final int FAST_TEXTURE_ID_LIMIT = 65536;

    // 预分配 glPushAttrib 栈槽位，避免压栈时堆分配
    private static final class AttribSnap {
        int mask;
        final int[] viewport = new int[4];
        boolean viewportValid;
        double depthRangeNear;
        double depthRangeFar;
        boolean depthRangeValid;
        final int[] scissorBox = new int[4];
        boolean scissorBoxValid;
        int matrixMode;
        boolean matrixModeValid;
        int activeTexture;
        boolean activeTextureValid;
        final int[] texture2dBinding = new int[MAX_TEXTURE_UNITS];
        int texture2dBindingValidMask;
        int tex2dEnabledMask;
        int tex2dEnabledValidMask;
        long capEnabledBits;
        long capValidBits;
        int drawBuffer;
        boolean drawBufferValid;
        int blendSrcRgb;
        int blendDstRgb;
        int blendSrcAlpha;
        int blendDstAlpha;
        int blendFuncValidMask;
        int blendEquationRgb;
        int blendEquationAlpha;
        int blendEquationValidMask;
        int alphaFunc;
        float alphaRef;
        boolean alphaValid;
        int colorMaskBits;
        boolean colorMaskValid;
        int logicOpMode;
        boolean logicOpModeValid;
        final float[] blendColor = new float[4];
        boolean blendColorValid;
        final float[] clearColor = new float[4];
        boolean clearColorValid;
        boolean depthMask;
        boolean depthMaskValid;
        int depthFunc;
        boolean depthFuncValid;
        double clearDepth;
        boolean clearDepthValid;
        int stencilFunc;
        int stencilRef;
        int stencilValueMask;
        int stencilFuncValidMask;
        int stencilBackFunc;
        int stencilBackRef;
        int stencilBackValueMask;
        int stencilBackFuncValidMask;
        int stencilWriteMask;
        boolean stencilWriteMaskValid;
        int stencilBackWriteMask;
        boolean stencilBackWriteMaskValid;
        int stencilFail;
        int stencilPassDepthFail;
        int stencilPassDepthPass;
        int stencilOpValidMask;
        int stencilBackFail;
        int stencilBackPassDepthFail;
        int stencilBackPassDepthPass;
        int stencilBackOpValidMask;
        int clearStencil;
        boolean clearStencilValid;
        int cullFaceMode;
        boolean cullFaceModeValid;
        int frontFace;
        boolean frontFaceValid;
        int polygonModeFront;
        int polygonModeBack;
        boolean polygonModeValid;
        float polygonOffsetFactor;
        float polygonOffsetUnits;
        boolean polygonOffsetValid;
        float lineWidth;
        boolean lineWidthValid;
        float pointSize;
        boolean pointSizeValid;
        int shadeModel;
        boolean shadeModelValid;
        long sliceTouchedMask;
        long sliceCapTouchedMask;
        boolean sliceTouchedEntryTex2dBinding;
        int sliceEntryTex2dBinding;
        boolean sliceTouchedEntryTex2dEnabled;
        boolean sliceEntryTex2dEnabled;
        int sliceExplicitTex2dBindingMask;
        int sliceExplicitTex2dEnabledMask;
        boolean sliceUnknownTex2dBinding;
        boolean sliceUnknownTex2dEnabled;
        boolean sliceTouchedAuxTexBinding;
    }

    private static final class ClientAttribSnap {
        int mask;
        int arrayBufferBinding;
        boolean arrayBufferBindingValid;
        final int[] pixelStoreValues = new int[PIXEL_STORE_COUNT];
        int pixelStoreValidMask;
        long sliceTouchedMask;
    }

    /** 并行次级切片录制期间产生的状态变更摘要，供主线程按提交顺序精确合入。 */
    public static final class SliceStateDelta {
        long touchedMask;
        long capTouchedMask;
        boolean complexAttrib;
        boolean touchedEntryTex2dBinding;
        int entryTex2dBinding;
        boolean touchedEntryTex2dEnabled;
        boolean entryTex2dEnabled;
        int explicitTex2dBindingMask;
        int explicitTex2dEnabledMask;
        boolean unknownTex2dBinding;
        boolean unknownTex2dEnabled;
        boolean touchedAuxTexBinding;
        final int[] texture2dBinding = new int[MAX_TEXTURE_UNITS];
        int texture2dBindingValidMask;
        int tex2dEnabledMask;
        int tex2dEnabledValidMask;
        long capEnabledBits;
        long capValidBits;

        int currentProgram;
        int programPipelineBinding;
        boolean programPipelineBindingValid;
        int activeTexture;
        boolean activeTextureValid;
        int drawBuffer;
        boolean drawBufferValid;
        final int[] viewport = new int[4];
        boolean viewportValid;
        double depthRangeNear;
        double depthRangeFar;
        boolean depthRangeValid;
        final int[] scissorBox = new int[4];
        boolean scissorBoxValid;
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
        int logicOpMode;
        boolean logicOpModeValid;
        final float[] blendColor = new float[4];
        boolean blendColorValid;
        final float[] clearColor = new float[4];
        boolean clearColorValid;
        boolean depthMask;
        boolean depthMaskValid;
        int depthFunc;
        boolean depthFuncValid;
        double clearDepth;
        boolean clearDepthValid;
        int stencilFunc;
        int stencilRef;
        int stencilValueMask;
        int stencilFuncValidMask;
        int stencilBackFunc;
        int stencilBackRef;
        int stencilBackValueMask;
        int stencilBackFuncValidMask;
        int stencilWriteMask;
        boolean stencilWriteMaskValid;
        int stencilBackWriteMask;
        boolean stencilBackWriteMaskValid;
        int stencilFail;
        int stencilPassDepthFail;
        int stencilPassDepthPass;
        int stencilOpValidMask;
        int stencilBackFail;
        int stencilBackPassDepthFail;
        int stencilBackPassDepthPass;
        int stencilBackOpValidMask;
        int clearStencil;
        boolean clearStencilValid;
        int cullFaceMode;
        boolean cullFaceModeValid;
        int frontFace;
        boolean frontFaceValid;
        int polygonModeFront;
        int polygonModeBack;
        boolean polygonModeValid;
        float polygonOffsetFactor;
        float polygonOffsetUnits;
        boolean polygonOffsetValid;
        float lineWidth;
        boolean lineWidthValid;
        float pointSize;
        boolean pointSizeValid;
        int shadeModel;
        boolean shadeModelValid;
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
            touchedMask = 0L;
            capTouchedMask = 0L;
            complexAttrib = false;
            touchedEntryTex2dBinding = false;
            entryTex2dBinding = 0;
            touchedEntryTex2dEnabled = false;
            entryTex2dEnabled = false;
            explicitTex2dBindingMask = 0;
            explicitTex2dEnabledMask = 0;
            unknownTex2dBinding = false;
            unknownTex2dEnabled = false;
            touchedAuxTexBinding = false;
            texture2dBindingValidMask = 0;
            tex2dEnabledMask = 0;
            tex2dEnabledValidMask = 0;
            capEnabledBits = 0L;
            capValidBits = 0L;
        }
    }

    private int currentProgram;
    private int programPipelineBinding;
    private boolean programPipelineBindingValid = true;
    private int activeTexture = GL13.GL_TEXTURE0;
    private boolean activeTextureValid = true;
    private int drawBuffer = GL11.GL_BACK;
    private boolean drawBufferValid = true;
    private final int[] viewport = new int[4];
    private boolean viewportValid;
    private double depthRangeNear = 0.0;
    private double depthRangeFar = 1.0;
    private boolean depthRangeValid = true;
    private final int[] scissorBox = new int[4];
    private boolean scissorBoxValid;
    private final int[] texture2dBinding = new int[MAX_TEXTURE_UNITS];
    private int texture2dBindingValidMask = -1;
    private final int[][] auxTextureBindings = new int[AUX_TEX_COUNT][MAX_TEXTURE_UNITS];
    private final int[] auxTextureValidMask = {-1, -1, -1, -1, -1, -1};
    private final int[] samplerBindings = new int[MAX_TEXTURE_UNITS];
    private int samplerBindingValidMask = -1;

    private int matrixMode = GL11.GL_MODELVIEW;
    private boolean matrixModeValid = true;
    private final float[][] matrixStacks = new float[MODE_COUNT][MAX_MATRIX_STACK * 16];
    private final int[] matrixDepths = new int[MODE_COUNT];
    private boolean matrixStackDepthValid = true;
    /** 按栈槽位记录矩阵有效性（位 idx 对应深度 idx+1），避免 push + loadIdentity + pop 误恢复底层失效矩阵。 */
    private final long[] matrixValidMask = {1L, 1L, 1L};

    private final AttribSnap[] attribStack = createAttribStack();
    private int attribDepth;
    private boolean attribStackDepthValid = true;
    private final ClientAttribSnap[] clientStack = createClientStack();
    private int clientDepth;
    private boolean clientStackDepthValid = true;
    private boolean unpairedServerPopWarned;
    private boolean unpairedClientPopWarned;

    /** GL_TEXTURE_2D 按纹理单元独立追踪；其余 53 项标准全局能力收入 64-bit 位图。 */
    private int tex2dEnabledMask;
    private int tex2dEnabledValidMask = -1;
    private long capEnabledBits = GlCapRegistry.DEFAULT_ENABLED_MASK;
    private long capValidBits = GlCapRegistry.ALL_VALID_MASK;

    private int blendSrcRgb = GL11.GL_ONE;
    private int blendDstRgb = GL11.GL_ZERO;
    private int blendSrcAlpha = GL11.GL_ONE;
    private int blendDstAlpha = GL11.GL_ZERO;
    private int blendFuncValidMask = BLEND_FUNC_ALL_VALID;

    private int blendEquationRgb = GL14.GL_FUNC_ADD;
    private int blendEquationAlpha = GL14.GL_FUNC_ADD;
    private int blendEquationValidMask = BLEND_EQ_ALL_VALID;

    private int alphaFunc = GL11.GL_ALWAYS;
    private boolean alphaFuncValid = true;
    private float alphaRef;
    private boolean alphaRefValid = true;

    private int colorMaskBits = 0xF;
    private boolean colorMaskValid = true;
    private int logicOpMode = GL11.GL_COPY;
    private boolean logicOpModeValid = true;
    private final float[] blendColor = new float[4];
    private boolean blendColorValid = true;
    private final float[] clearColor = new float[4];
    private boolean clearColorValid = true;

    private boolean depthMask = true;
    private boolean depthMaskValid = true;
    private int depthFunc = GL11.GL_LESS;
    private boolean depthFuncValid = true;
    private double clearDepth = 1.0;
    private boolean clearDepthValid = true;

    private int stencilFunc = GL11.GL_ALWAYS;
    private int stencilRef;
    private int stencilValueMask = ~0;
    private int stencilFuncValidMask = STENCIL_FUNC_ALL_VALID;
    private int stencilBackFunc = GL11.GL_ALWAYS;
    private int stencilBackRef;
    private int stencilBackValueMask = ~0;
    private int stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;

    private int stencilWriteMask = ~0;
    private boolean stencilWriteMaskValid = true;
    private int stencilBackWriteMask = ~0;
    private boolean stencilBackWriteMaskValid = true;

    private int stencilFail = GL11.GL_KEEP;
    private int stencilPassDepthFail = GL11.GL_KEEP;
    private int stencilPassDepthPass = GL11.GL_KEEP;
    private int stencilOpValidMask = STENCIL_OP_ALL_VALID;
    private int stencilBackFail = GL11.GL_KEEP;
    private int stencilBackPassDepthFail = GL11.GL_KEEP;
    private int stencilBackPassDepthPass = GL11.GL_KEEP;
    private int stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
    private int clearStencil;
    private boolean clearStencilValid = true;

    private int cullFaceMode = GL11.GL_BACK;
    private boolean cullFaceModeValid = true;
    private int frontFace = GL11.GL_CCW;
    private boolean frontFaceValid = true;
    private int polygonModeFront = GL11.GL_FILL;
    private int polygonModeBack = GL11.GL_FILL;
    private boolean polygonModeValid = true;
    private float polygonOffsetFactor;
    private float polygonOffsetUnits;
    private boolean polygonOffsetValid = true;
    private float lineWidth = 1.0f;
    private boolean lineWidthValid = true;
    private float pointSize = 1.0f;
    private boolean pointSizeValid = true;
    private int shadeModel = GL11.GL_SMOOTH;
    private boolean shadeModelValid = true;

    private final int[] pixelStoreValues = createDefaultPixelStore();
    private int pixelStoreValidMask = PIXEL_STORE_ALL_VALID;

    private int arrayBufferBinding;
    private boolean arrayBufferBindingValid = true;
    private int elementArrayBufferBinding;
    private boolean elementArrayBufferBindingValid = true;
    private int uniformBufferBinding;
    private boolean uniformBufferBindingValid = true;
    private int shaderStorageBufferBinding;
    private boolean shaderStorageBufferBindingValid = true;
    private int pixelPackBufferBinding;
    private boolean pixelPackBufferBindingValid = true;
    private int pixelUnpackBufferBinding;
    private boolean pixelUnpackBufferBindingValid = true;
    private int textureBufferBinding;
    private boolean textureBufferBindingValid = true;
    private int copyReadBufferBinding;
    private boolean copyReadBufferBindingValid = true;
    private int copyWriteBufferBinding;
    private boolean copyWriteBufferBindingValid = true;

    private int vertexArrayBinding;
    private boolean vertexArrayBindingValid = true;
    private int drawFramebufferBinding;
    private boolean drawFramebufferBindingValid = true;
    private int readFramebufferBinding;
    private boolean readFramebufferBindingValid = true;
    private int renderbufferBinding;
    private boolean renderbufferBindingValid = true;

    private boolean secondarySliceMode;
    private long sliceTouchedMask;
    private long sliceCapTouchedMask;
    private boolean sliceComplexAttrib;
    private boolean sliceTouchedEntryTex2dBinding;
    private int sliceEntryTex2dBinding;
    private boolean sliceTouchedEntryTex2dEnabled;
    private boolean sliceEntryTex2dEnabled;
    private int sliceExplicitTex2dBindingMask;
    private int sliceExplicitTex2dEnabledMask;
    private boolean sliceUnknownTex2dBinding;
    private boolean sliceUnknownTex2dEnabled;
    private boolean sliceTouchedAuxTexBinding;

    private final DisplayListEffectTracker displayLists =
            new DisplayListEffectTracker(MAX_ATTRIB_STACK, MAX_ATTRIB_STACK);
    private boolean compilingListSwitchedToTextureMode;

    private final Set<Integer> programNames = new HashSet<>();
    private final Set<Integer> pendingDeletePrograms = new HashSet<>();
    private final long[] textureNameWords = new long[FAST_TEXTURE_ID_LIMIT >>> 6];
    private Set<Integer> overflowTextureNames;
    private final BitSet knownTex2dIds = new BitSet();
    private final BitSet knownNon2dTexIds = new BitSet();
    private Map<Integer, Integer> knownAuxTexSlots;
    private final Map<Integer, int[]> texLevel0Params = new HashMap<>();

    // 只读实现常量缓存（上下文重建时清空）
    private final Map<Integer, Integer> intConstantCache = new HashMap<>();
    private final Map<Integer, int[]> int2ConstantCache = new HashMap<>();
    private final Map<Integer, Float> floatConstantCache = new HashMap<>();
    private final Map<Integer, float[]> float2ConstantCache = new HashMap<>();
    private final Map<Long, Integer> fbConstantCache = new HashMap<>();

    public SimulatedGlState() {
        for (int mode = 0; mode < MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            identity(matrixStacks[mode], 0);
        }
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

    public Integer cachedCap(final int pname) {
        return intConstantCache.get(pname);
    }

    public void adoptCap(final int pname, final int value) {
        intConstantCache.put(pname, value);
    }

    public int[] cachedInt2Constant(final int pname) {
        return int2ConstantCache.get(pname);
    }

    public void adoptInt2Constant(final int pname, final int v0, final int v1) {
        int2ConstantCache.put(pname, new int[]{v0, v1});
    }

    public Float cachedFloatConstant(final int pname) {
        return floatConstantCache.get(pname);
    }

    public void adoptFloatConstant(final int pname, final float value) {
        floatConstantCache.put(pname, value);
    }

    public float[] cachedFloat2Constant(final int pname) {
        return float2ConstantCache.get(pname);
    }

    public void adoptFloat2Constant(final int pname, final float v0, final float v1) {
        float2ConstantCache.put(pname, new float[]{v0, v1});
    }

    public Integer cachedFramebufferConstant(final int pname) {
        if (!drawFramebufferBindingValid) {
            return null;
        }
        return fbConstantCache.get(fbConstantKey(drawFramebufferBinding, pname));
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
        currentProgram = program;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_PROGRAM;
        }
        if (!pendingDeletePrograms.isEmpty()) {
            for (final Integer pending : pendingDeletePrograms) {
                if (pending != program) {
                    programNames.remove(pending);
                }
            }
            pendingDeletePrograms.removeIf(pending -> pending != program);
        }
    }

    public void onBindProgramPipeline(final int pipeline) {
        programPipelineBinding = pipeline;
        programPipelineBindingValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_PROGRAM_PIPELINE;
        }
    }

    public void onDeleteProgramPipeline(final int pipeline) {
        if (pipeline > 0 && programPipelineBindingValid && programPipelineBinding == pipeline) {
            programPipelineBinding = 0;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_PROGRAM_PIPELINE;
            }
        }
    }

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
            overflowTextureNames = new HashSet<>();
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
        if (!knownTex2dIds.isEmpty()) {
            knownTex2dIds.clear();
        }
        if (!knownNon2dTexIds.isEmpty()) {
            knownNon2dTexIds.clear();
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

    private void markTexture2d(final int texture) {
        if (texture <= 0) {
            return;
        }
        knownTex2dIds.set(texture);
        knownNon2dTexIds.clear(texture);
        if (knownAuxTexSlots != null) {
            knownAuxTexSlots.remove(texture);
        }
    }

    private void markNon2dTexture(final int texture, final int auxSlot) {
        if (texture <= 0) {
            return;
        }
        knownTex2dIds.clear(texture);
        knownNon2dTexIds.set(texture);
        if (auxSlot >= 0) {
            if (knownAuxTexSlots == null) {
                knownAuxTexSlots = new HashMap<>(16);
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
        knownTex2dIds.clear(texture);
        knownNon2dTexIds.clear(texture);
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

    public void onDepthRange(final double zNear, final double zFar) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_VIEWPORT, GL11.GL_VIEWPORT_BIT)) {
            return;
        }
        depthRangeNear = Math.max(0.0, Math.min(1.0, zNear));
        depthRangeFar = Math.max(0.0, Math.min(1.0, zFar));
        depthRangeValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_DEPTH_RANGE;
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
            return;
        }
        if (auxSlot >= 0) {
            if (secondarySliceMode) {
                sliceTouchedAuxTexBinding = true;
            }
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
            if (secondarySliceMode) {
                sliceUnknownTex2dBinding = true;
                sliceTouchedAuxTexBinding = true;
            }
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
            if (secondarySliceMode) {
                sliceExplicitTex2dBindingMask |= bit;
                sliceTouchedAuxTexBinding = true;
            }
            return;
        }
        if (knownTex2dIds.get(texture)) {
            texture2dBinding[unit] = texture;
            texture2dBindingValidMask |= bit;
            if (secondarySliceMode) {
                sliceExplicitTex2dBindingMask |= bit;
            }
            return;
        }
        if (knownNon2dTexIds.get(texture)) {
            // 已知非 2D 纹理（如 TEXTURE_BUFFER、TEXTURE_3D、CUBE_MAP）不改变该单元的 TEXTURE_2D 绑定。
            final Integer auxSlot = knownAuxTexSlots != null ? knownAuxTexSlots.get(texture) : null;
            if (auxSlot != null) {
                auxTextureBindings[auxSlot][unit] = texture;
                auxTextureValidMask[auxSlot] |= bit;
            } else {
                final int clearBit = ~bit;
                for (int t = 0; t < AUX_TEX_COUNT; t++) {
                    auxTextureValidMask[t] &= clearBit;
                }
            }
            if (secondarySliceMode) {
                sliceTouchedAuxTexBinding = true;
            }
            return;
        }
        final int clearBit = ~bit;
        texture2dBindingValidMask &= clearBit;
        for (int t = 0; t < AUX_TEX_COUNT; t++) {
            auxTextureValidMask[t] &= clearBit;
        }
        if (secondarySliceMode) {
            sliceUnknownTex2dBinding = true;
            sliceTouchedAuxTexBinding = true;
        }
    }

    public void onBindTextures(final int first, final int count, final IntBuffer textures) {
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

    public void onBindTextures(final int first, final int[] textures) {
        if (textures == null || textures.length == 0) {
            return;
        }
        for (int i = 0; i < textures.length; i++) {
            onBindTextureUnit(first + i, textures[i]);
        }
    }

    public void onBindSampler(final int unit, final int sampler) {
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
            samplerBindings[unit] = sampler;
            samplerBindingValidMask |= (1 << unit);
        }
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
        }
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
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
        }
    }

    public void onDeleteSamplers(final IntBuffer samplers) {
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
        if (secondarySliceMode && sliceTouchedEntryTex2dBinding && sliceEntryTex2dBinding == texture) {
            sliceEntryTex2dBinding = 0;
        }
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
            if (secondarySliceMode && snap.sliceTouchedEntryTex2dBinding && snap.sliceEntryTex2dBinding == texture) {
                snap.sliceEntryTex2dBinding = 0;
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
            texLevel0Params.put(bound, new int[]{width, height, internalformat});
            fbConstantCache.clear();
        }
    }

    public void onDirectTextureUploaded(final int texture, final int internalFormat,
                                        final int width, final int height) {
        if (texture <= 0) {
            return;
        }
        addTextureName(texture);
        texLevel0Params.put(texture, new int[]{width, height, internalFormat});
    }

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
            if (secondarySliceMode) {
                sliceCapTouchedMask |= mask;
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
            if (secondarySliceMode) {
                sliceCapTouchedMask |= mask;
            }
        }
    }

    /** 索引化 glEnablei/glDisablei 仅按保守策略令对应被跟踪能力失效。 */
    public void invalidateCap(final int cap) {
        if (cap == GL11.GL_TEXTURE_2D) {
            if (displayLists.isCompiling()) {
                displayLists.recordSideEffect(LIST_SIDE_CAPS, GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT);
                if (displayLists.isCompileOnly()) {
                    return;
                }
            }
            tex2dEnabledValidMask = 0;
            if (secondarySliceMode) {
                sliceUnknownTex2dEnabled = true;
            }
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
            if (secondarySliceMode) {
                sliceCapTouchedMask |= mask;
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

    public void onBlendColor(final float red, final float green, final float blue, final float alpha) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_CLEAR_BLEND_COL, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendColor[0] = red;
        blendColor[1] = green;
        blendColor[2] = blue;
        blendColor[3] = alpha;
        blendColorValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_BLEND_COLOR;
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

    public void onLogicOp(final int opcode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_SHADE_LOGIC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        logicOpMode = opcode;
        logicOpModeValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_LOGIC_OP;
        }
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
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_CLEAR_COLOR;
        }
    }

    public void onClearDepth(final double depth) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_DEPTH, GL11.GL_DEPTH_BUFFER_BIT)) {
            return;
        }
        clearDepth = Math.max(0.0, Math.min(1.0, depth));
        clearDepthValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_CLEAR_DEPTH;
        }
    }

    public void onClearStencil(final int s) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        clearStencil = s;
        clearStencilValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_CLEAR_STENCIL;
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
        stencilBackFunc = func;
        stencilBackRef = ref;
        stencilBackValueMask = mask;
        stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_FUNC_FRONT | SLICE_TOUCH_STENCIL_FUNC_BACK;
        }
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
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_STENCIL_FUNC_FRONT;
            }
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackFunc = func;
            stencilBackRef = ref;
            stencilBackValueMask = mask;
            stencilBackFuncValidMask = STENCIL_FUNC_ALL_VALID;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_STENCIL_FUNC_BACK;
            }
        }
    }

    public void invalidateStencilFunc() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilFuncValidMask = 0;
        stencilBackFuncValidMask = 0;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_FUNC_FRONT | SLICE_TOUCH_STENCIL_FUNC_BACK;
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
        stencilBackFail = fail;
        stencilBackPassDepthFail = zfail;
        stencilBackPassDepthPass = zpass;
        stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_OP_FRONT | SLICE_TOUCH_STENCIL_OP_BACK;
        }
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
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_STENCIL_OP_FRONT;
            }
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackFail = fail;
            stencilBackPassDepthFail = zfail;
            stencilBackPassDepthPass = zpass;
            stencilBackOpValidMask = STENCIL_OP_ALL_VALID;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_STENCIL_OP_BACK;
            }
        }
    }

    public void invalidateStencilOp() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilOpValidMask = 0;
        stencilBackOpValidMask = 0;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_OP_FRONT | SLICE_TOUCH_STENCIL_OP_BACK;
        }
    }

    public void onStencilMask(final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilWriteMask = mask;
        stencilWriteMaskValid = true;
        stencilBackWriteMask = mask;
        stencilBackWriteMaskValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_MASK_FRONT | SLICE_TOUCH_STENCIL_MASK_BACK;
        }
    }

    public void onStencilMaskSeparate(final int face, final int mask) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilWriteMask = mask;
            stencilWriteMaskValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_STENCIL_MASK_FRONT;
            }
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackWriteMask = mask;
            stencilBackWriteMaskValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_STENCIL_MASK_BACK;
            }
        }
    }

    public void invalidateStencilMask() {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        stencilWriteMaskValid = false;
        stencilBackWriteMaskValid = false;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_STENCIL_MASK_FRONT | SLICE_TOUCH_STENCIL_MASK_BACK;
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
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_POLYGON_MODE;
        }
    }

    public void onPolygonOffset(final float factor, final float units) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_POLYGON, GL11.GL_POLYGON_BIT)) {
            return;
        }
        polygonOffsetFactor = factor;
        polygonOffsetUnits = units;
        polygonOffsetValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_POLYGON_OFFSET;
        }
    }

    public void onLineWidth(final float width) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_LINE_POINT, GL11.GL_LINE_BIT)) {
            return;
        }
        if (width > 0.0f) {
            lineWidth = width;
            lineWidthValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_LINE_WIDTH;
            }
        }
    }

    public void onPointSize(final float size) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_LINE_POINT, GL11.GL_POINT_BIT)) {
            return;
        }
        if (size > 0.0f) {
            pointSize = size;
            pointSizeValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_POINT_SIZE;
            }
        }
    }

    public void onShadeModel(final int mode) {
        if (displayLists.recordAndCheckCompileOnly(LIST_SIDE_SHADE_LOGIC, GL11.GL_LIGHTING_BIT)) {
            return;
        }
        shadeModel = mode;
        shadeModelValid = true;
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_SHADE_MODEL;
        }
    }

    /** glPixelStorei 属于客户端像素存储状态，不编入显示列表。 */
    public void onPixelStorei(final int pname, final int param) {
        final int slot = pixelStoreSlot(pname);
        if (slot < 0) {
            return;
        }
        pixelStoreValues[slot] = param;
        pixelStoreValidMask |= (1 << slot);
        if (secondarySliceMode) {
            sliceTouchedMask |= SLICE_TOUCH_PIXEL_STORE;
        }
    }

    public void onBindBuffer(final int target, final int buffer) {
        switch (target) {
            case GL15.GL_ARRAY_BUFFER:
                arrayBufferBinding = buffer;
                arrayBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_ARRAY_BUFFER;
                }
                break;
            case GL15.GL_ELEMENT_ARRAY_BUFFER:
                elementArrayBufferBinding = buffer;
                elementArrayBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_ELEMENT_BUFFER;
                }
                break;
            case GL31.GL_UNIFORM_BUFFER:
                uniformBufferBinding = buffer;
                uniformBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER:
                shaderStorageBufferBinding = buffer;
                shaderStorageBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            case GL21.GL_PIXEL_PACK_BUFFER:
                pixelPackBufferBinding = buffer;
                pixelPackBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            case GL21.GL_PIXEL_UNPACK_BUFFER:
                pixelUnpackBufferBinding = buffer;
                pixelUnpackBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            case GL31.GL_TEXTURE_BUFFER:
                textureBufferBinding = buffer;
                textureBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            case GL31.GL_COPY_READ_BUFFER:
                copyReadBufferBinding = buffer;
                copyReadBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            case GL31.GL_COPY_WRITE_BUFFER:
                copyWriteBufferBinding = buffer;
                copyWriteBufferBindingValid = true;
                if (secondarySliceMode) {
                    sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
                }
                break;
            default:
                break;
        }
    }

    public void onDeleteBuffer(final int buffer) {
        if (buffer <= 0) {
            return;
        }
        if (arrayBufferBindingValid && arrayBufferBinding == buffer) {
            arrayBufferBinding = 0;
            if (secondarySliceMode) sliceTouchedMask |= SLICE_TOUCH_ARRAY_BUFFER;
        }
        if (elementArrayBufferBindingValid && elementArrayBufferBinding == buffer) {
            elementArrayBufferBinding = 0;
            if (secondarySliceMode) sliceTouchedMask |= SLICE_TOUCH_ELEMENT_BUFFER;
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
    }

    public void onBindVertexArray(final int vao) {
        final boolean changed = !vertexArrayBindingValid || vertexArrayBinding != vao;
        vertexArrayBinding = vao;
        vertexArrayBindingValid = true;
        if (changed) {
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
        invalidateFramebufferConstants(framebuffer);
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

    /** FBO 附件发生变更时清除该 FBO 缓存的位深与采样数常量。 */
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
        fbConstantCache.keySet().removeIf(key -> (int) (key >>> 32) == fbo);
    }

    /** FBO 附件存储或参数发生变更时清除全部帧缓冲位深与采样数缓存。 */
    public void invalidateFramebufferConstantsAll() {
        fbConstantCache.clear();
    }

    public void onBindRenderbuffer(final int target, final int renderbuffer) {
        if (target == GL30.GL_RENDERBUFFER) {
            renderbufferBinding = renderbuffer;
            renderbufferBindingValid = true;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
            }
        }
    }

    public void onDeleteRenderbuffer(final int renderbuffer) {
        if (renderbuffer <= 0) {
            return;
        }
        fbConstantCache.clear();
        if (renderbufferBindingValid && renderbufferBinding == renderbuffer) {
            renderbufferBinding = 0;
            if (secondarySliceMode) {
                sliceTouchedMask |= SLICE_TOUCH_EXTRA_BINDINGS;
            }
        }
    }

    public void onDeleteRenderbuffers(final IntBuffer renderbuffers) {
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
        multiplyInPlace(matrixStacks[mode], topOffset(mode), operand);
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
        multiplyInPlace(matrixStacks[mode], topOffset(mode), operand);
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
        multiplyInPlace(matrixStacks[mode], topOffset(mode), rotation);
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
        multiplyInPlace(matrixStacks[mode], topOffset(mode), ortho);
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
        multiplyInPlace(matrixStacks[mode], topOffset(mode), frustum);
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
        if ((mask & LIST_SIDE_ACTIVE_TEXTURE) != 0) activeTextureValid = false;
        if ((mask & LIST_SIDE_TEX2D_BINDING) != 0) texture2dBindingValidMask = 0;
        if ((mask & LIST_SIDE_AUX_TEX_BINDING) != 0) Arrays.fill(auxTextureValidMask, 0);
        if ((mask & LIST_SIDE_DRAW_BUFFER) != 0) drawBufferValid = false;
        if ((mask & LIST_SIDE_VIEWPORT) != 0) {
            viewportValid = false;
            depthRangeValid = false;
        }
        final boolean enteredTextureOrUnknownMode = !matrixModeValid || matrixMode == GL11.GL_TEXTURE;
        if ((mask & LIST_SIDE_MATRIX_MODE) != 0) matrixModeValid = false;
        if ((mask & LIST_SIDE_MATRICES) != 0) {
            matrixStackDepthValid = false;
            matrixValidMask[MODE_MODELVIEW] = 0L;
            matrixValidMask[MODE_PROJECTION] = 0L;
            if (enteredTextureOrUnknownMode || (mask & LIST_SIDE_TEX_MATRIX) != 0) {
                matrixValidMask[MODE_TEXTURE] = 0L;
            }
        } else if ((mask & LIST_SIDE_TEX_MATRIX) != 0) {
            matrixStackDepthValid = false;
            matrixValidMask[MODE_TEXTURE] = 0L;
        }
        if ((mask & LIST_SIDE_CAPS) != 0) {
            tex2dEnabledValidMask = 0;
            capValidBits = 0L;
        }
        if ((mask & LIST_SIDE_BLEND_EQ) != 0) blendEquationValidMask = 0;
        if ((mask & LIST_SIDE_BLEND_FUNC) != 0) blendFuncValidMask = 0;
        if ((mask & LIST_SIDE_ALPHA_FUNC) != 0) {
            alphaFuncValid = false;
            alphaRefValid = false;
        }
        if ((mask & LIST_SIDE_COLOR_MASK) != 0) colorMaskValid = false;
        if ((mask & LIST_SIDE_SCISSOR_BOX) != 0) scissorBoxValid = false;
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
        if ((mask & LIST_SIDE_TEX_PARAMS) != 0) texLevel0Params.clear();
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
    }

    private void invalidateAllMatricesIfModeUnknown() {
        if (!matrixModeValid) {
            matrixStackDepthValid = false;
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

    private static long sliceTouchMaskForPushAttrib(final int mask) {
        long bits = 0L;
        if ((mask & GL11.GL_VIEWPORT_BIT) != 0) {
            bits |= SLICE_TOUCH_VIEWPORT | SLICE_TOUCH_DEPTH_RANGE;
        }
        if ((mask & GL11.GL_SCISSOR_BIT) != 0) {
            bits |= SLICE_TOUCH_SCISSOR_BOX;
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            bits |= SLICE_TOUCH_ACTIVE_TEXTURE;
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            bits |= SLICE_TOUCH_DRAW_BUFFER
                    | SLICE_TOUCH_BLEND_FUNC
                    | SLICE_TOUCH_BLEND_EQ
                    | SLICE_TOUCH_ALPHA_FUNC
                    | SLICE_TOUCH_COLOR_MASK
                    | SLICE_TOUCH_LOGIC_OP
                    | SLICE_TOUCH_BLEND_COLOR
                    | SLICE_TOUCH_CLEAR_COLOR;
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0) {
            bits |= SLICE_TOUCH_DEPTH_MASK | SLICE_TOUCH_DEPTH_FUNC | SLICE_TOUCH_CLEAR_DEPTH;
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            bits |= SLICE_TOUCH_STENCIL_FUNC_FRONT
                    | SLICE_TOUCH_STENCIL_FUNC_BACK
                    | SLICE_TOUCH_STENCIL_MASK_FRONT
                    | SLICE_TOUCH_STENCIL_MASK_BACK
                    | SLICE_TOUCH_STENCIL_OP_FRONT
                    | SLICE_TOUCH_STENCIL_OP_BACK
                    | SLICE_TOUCH_CLEAR_STENCIL;
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            bits |= SLICE_TOUCH_CULL_FACE
                    | SLICE_TOUCH_FRONT_FACE
                    | SLICE_TOUCH_POLYGON_MODE
                    | SLICE_TOUCH_POLYGON_OFFSET;
        }
        if ((mask & GL11.GL_LINE_BIT) != 0) {
            bits |= SLICE_TOUCH_LINE_WIDTH;
        }
        if ((mask & GL11.GL_POINT_BIT) != 0) {
            bits |= SLICE_TOUCH_POINT_SIZE;
        }
        if ((mask & GL11.GL_LIGHTING_BIT) != 0) {
            bits |= SLICE_TOUCH_SHADE_MODEL;
        }
        return bits;
    }

    public void onPushAttrib(final int mask) {
        if (displayLists.isCompiling()) {
            displayLists.pushAttrib(mask, LIST_SIDE_ATTRIB_UNPAIRED);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth >= MAX_ATTRIB_STACK) {
            if (secondarySliceMode) {
                sliceComplexAttrib = true;
            }
            return;
        }
        final AttribSnap snap = attribStack[attribDepth++];
        snap.mask = mask;
        if (secondarySliceMode) {
            snap.sliceTouchedMask = sliceTouchedMask;
            snap.sliceCapTouchedMask = sliceCapTouchedMask;
            snap.sliceTouchedEntryTex2dBinding = sliceTouchedEntryTex2dBinding;
            snap.sliceEntryTex2dBinding = sliceEntryTex2dBinding;
            snap.sliceTouchedEntryTex2dEnabled = sliceTouchedEntryTex2dEnabled;
            snap.sliceEntryTex2dEnabled = sliceEntryTex2dEnabled;
            snap.sliceExplicitTex2dBindingMask = sliceExplicitTex2dBindingMask;
            snap.sliceExplicitTex2dEnabledMask = sliceExplicitTex2dEnabledMask;
            snap.sliceUnknownTex2dBinding = sliceUnknownTex2dBinding;
            snap.sliceUnknownTex2dEnabled = sliceUnknownTex2dEnabled;
            snap.sliceTouchedAuxTexBinding = sliceTouchedAuxTexBinding;
        }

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
        } else {
            snap.texture2dBindingValidMask = 0;
        }
        if ((mask & (GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            snap.tex2dEnabledMask = tex2dEnabledMask;
            snap.tex2dEnabledValidMask = tex2dEnabledValidMask;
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
    }

    public void onPopAttrib() {
        if (displayLists.isCompiling()) {
            displayLists.popAttrib(LIST_SIDE_ATTRIB_UNPAIRED);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth == 0) {
            if (secondarySliceMode) {
                // 弹出进入并行切片前由主线程压入的栈帧时无法在局部恢复，交由合并阶段做保守失效。
                sliceComplexAttrib = true;
            } else {
                warnUnpairedPopOnce();
            }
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
            Arrays.fill(auxTextureValidMask, 0);
        }
        if ((mask & (GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT)) != 0) {
            tex2dEnabledMask = snap.tex2dEnabledMask;
            tex2dEnabledValidMask = snap.tex2dEnabledValidMask;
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
            if (depthMaskValid) depthMask = snap.depthMask;
            depthFuncValid = snap.depthFuncValid;
            if (depthFuncValid) depthFunc = snap.depthFunc;
            clearDepthValid = snap.clearDepthValid;
            if (clearDepthValid) clearDepth = snap.clearDepth;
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
            if (stencilWriteMaskValid) stencilWriteMask = snap.stencilWriteMask;
            stencilBackWriteMaskValid = snap.stencilBackWriteMaskValid;
            if (stencilBackWriteMaskValid) stencilBackWriteMask = snap.stencilBackWriteMask;
            stencilFail = snap.stencilFail;
            stencilPassDepthFail = snap.stencilPassDepthFail;
            stencilPassDepthPass = snap.stencilPassDepthPass;
            stencilOpValidMask = snap.stencilOpValidMask;
            stencilBackFail = snap.stencilBackFail;
            stencilBackPassDepthFail = snap.stencilBackPassDepthFail;
            stencilBackPassDepthPass = snap.stencilBackPassDepthPass;
            stencilBackOpValidMask = snap.stencilBackOpValidMask;
            clearStencilValid = snap.clearStencilValid;
            if (clearStencilValid) clearStencil = snap.clearStencil;
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            cullFaceModeValid = snap.cullFaceModeValid;
            if (cullFaceModeValid) cullFaceMode = snap.cullFaceMode;
            frontFaceValid = snap.frontFaceValid;
            if (frontFaceValid) frontFace = snap.frontFace;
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
            if (lineWidthValid) lineWidth = snap.lineWidth;
        }
        if ((mask & GL11.GL_POINT_BIT) != 0) {
            pointSizeValid = snap.pointSizeValid;
            if (pointSizeValid) pointSize = snap.pointSize;
        }
        if ((mask & GL11.GL_LIGHTING_BIT) != 0) {
            shadeModelValid = snap.shadeModelValid;
            if (shadeModelValid) shadeModel = snap.shadeModel;
        }
        if (secondarySliceMode) {
            final long coveredTouch = sliceTouchMaskForPushAttrib(mask);
            if (coveredTouch != 0L) {
                sliceTouchedMask = (sliceTouchedMask & ~coveredTouch) | (snap.sliceTouchedMask & coveredTouch);
            }
            if (coveredCaps != 0L) {
                sliceCapTouchedMask = (sliceCapTouchedMask & ~coveredCaps) | (snap.sliceCapTouchedMask & coveredCaps);
            }
            if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
                sliceTouchedEntryTex2dBinding = snap.sliceTouchedEntryTex2dBinding;
                sliceEntryTex2dBinding = snap.sliceEntryTex2dBinding;
                sliceExplicitTex2dBindingMask = snap.sliceExplicitTex2dBindingMask;
                sliceUnknownTex2dBinding = snap.sliceUnknownTex2dBinding;
                sliceTouchedAuxTexBinding = snap.sliceTouchedAuxTexBinding;
            }
            if ((mask & (GL11.GL_TEXTURE_BIT | GL11.GL_ENABLE_BIT)) != 0) {
                sliceTouchedEntryTex2dEnabled = snap.sliceTouchedEntryTex2dEnabled;
                sliceEntryTex2dEnabled = snap.sliceEntryTex2dEnabled;
                sliceExplicitTex2dEnabledMask = snap.sliceExplicitTex2dEnabledMask;
                sliceUnknownTex2dEnabled = snap.sliceUnknownTex2dEnabled;
            }
        }
    }

    /** glPushClientAttrib 簿记：追踪 CLIENT_VERTEX_ARRAY_BIT 与 CLIENT_PIXEL_STORE_BIT。 */
    public void onPushClientAttrib(final int mask) {
        if (clientDepth >= MAX_ATTRIB_STACK) {
            if (secondarySliceMode) {
                sliceComplexAttrib = true;
            }
            return;
        }
        final ClientAttribSnap snap = clientStack[clientDepth++];
        snap.mask = mask;
        if (secondarySliceMode) {
            snap.sliceTouchedMask = sliceTouchedMask;
        }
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
            if (secondarySliceMode) {
                sliceComplexAttrib = true;
            } else if (!unpairedClientPopWarned) {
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
            if (secondarySliceMode) {
                sliceTouchedMask = (sliceTouchedMask & ~SLICE_TOUCH_ARRAY_BUFFER)
                        | (snap.sliceTouchedMask & SLICE_TOUCH_ARRAY_BUFFER);
            }
        }
        if ((snap.mask & GL11.GL_CLIENT_PIXEL_STORE_BIT) != 0) {
            System.arraycopy(snap.pixelStoreValues, 0, pixelStoreValues, 0, PIXEL_STORE_COUNT);
            pixelStoreValidMask = snap.pixelStoreValidMask;
            if (secondarySliceMode) {
                sliceTouchedMask = (sliceTouchedMask & ~SLICE_TOUCH_PIXEL_STORE)
                        | (snap.sliceTouchedMask & SLICE_TOUCH_PIXEL_STORE);
            }
        }
    }

    /** 显示模式/全屏切换重建上下文后：全部状态回到全新上下文默认值。 */
    public void onContextRecreated() {
        secondarySliceMode = false;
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
        for (int mode = 0; mode < MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            matrixValidMask[mode] = 1L;
            identity(matrixStacks[mode], 0);
        }
        attribDepth = 0;
        attribStackDepthValid = true;
        clientDepth = 0;
        clientStackDepthValid = true;
        tex2dEnabledMask = 0;
        tex2dEnabledValidMask = -1;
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
        vertexArrayBinding = 0;
        vertexArrayBindingValid = true;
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
        floatConstantCache.clear();
        float2ConstantCache.clear();
        fbConstantCache.clear();
        compilingListSwitchedToTextureMode = false;
        displayLists.reset(MAX_ATTRIB_STACK);
    }

    /** 零装箱快速检查纹理矩阵栈顶是否有效且为单位矩阵。 */
    public boolean isTextureMatrixIdentity() {
        if (!isTopMatrixValid(MODE_TEXTURE)) {
            return false;
        }
        final float[] stack = matrixStacks[MODE_TEXTURE];
        final int o = topOffset(MODE_TEXTURE);
        return stack[o] == 1.0f && stack[o + 1] == 0.0f && stack[o + 2] == 0.0f && stack[o + 3] == 0.0f
                && stack[o + 4] == 0.0f && stack[o + 5] == 1.0f && stack[o + 6] == 0.0f && stack[o + 7] == 0.0f
                && stack[o + 8] == 0.0f && stack[o + 9] == 0.0f && stack[o + 10] == 1.0f && stack[o + 11] == 0.0f
                && stack[o + 12] == 0.0f && stack[o + 13] == 0.0f && stack[o + 14] == 0.0f && stack[o + 15] == 1.0f;
    }

    /** 零装箱快速检查当前录制状态是否允许提交现代字体命令段。 */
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

    /** 零装箱快速读取当前录制线程上的 2D 纹理绑定 ID（当前激活纹理单元），未知时返回 0。 */
    public int currentTexture2dBindingFast() {
        if (!activeTextureValid) {
            return 0;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (texture2dBindingValidMask & (1 << unit)) == 0) {
            return 0;
        }
        return texture2dBinding[unit];
    }

    /** 零装箱检查当前录制线程上的 GL_BLEND 是否已知且开启。 */
    public boolean isBlendEnabledFast() {
        return (capValidBits & GlCapRegistry.CAP_MASK_BLEND) != 0L
                && (capEnabledBits & GlCapRegistry.CAP_MASK_BLEND) != 0L;
    }

    /** 零装箱检查当前录制线程上的 GL_TEXTURE_2D（当前激活纹理单元）是否已知且开启。 */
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

    /** 返回 0 表示 Alpha Test 关闭；1 表示开启且为 NOTEQUAL 0；-1 表示未知或不兼容。 */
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

    int blendSrcRgbFast() { return blendSrcRgb; }
    int blendDstRgbFast() { return blendDstRgb; }
    int blendSrcAlphaFast() { return blendSrcAlpha; }
    int blendDstAlphaFast() { return blendDstAlpha; }
    int blendEquationRgbFast() { return blendEquationRgb; }
    int blendEquationAlphaFast() { return blendEquationAlpha; }

    /** 仅查询原生布尔能力/写掩码状态；供 glIsEnabled 与类型转换使用。 */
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

    /** 单值 glGetBoolean 仿真（按 OpenGL 规范允许用布尔形式读取整型/浮点单值状态）。 */
    public Boolean getBooleanConverted(final int pname) {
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

    /** 单值 glGetInteger 仿真（包含原生整型、布尔状态转 0/1 与非归一化浮点单值取整）。 */
    public Integer getInteger(final int pname) {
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

    /** 单值 glGetFloat 仿真。 */
    public Float getFloat(final int pname) {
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

    /** 单值 glGetDouble 仿真。 */
    public Double getDouble(final int pname) {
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

    private Integer getIntegerDirect(final int pname) {
        switch (pname) {
            case GL20.GL_CURRENT_PROGRAM:
                return currentProgram;
            case GL41.GL_PROGRAM_PIPELINE_BINDING:
                return programPipelineBindingValid ? programPipelineBinding : null;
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
            case GL11.GL_TEXTURE_BINDING_1D:
                return activeAuxTextureBinding(AUX_TEX_1D);
            case GL12.GL_TEXTURE_BINDING_3D:
                return activeAuxTextureBinding(AUX_TEX_3D);
            case GL13.GL_TEXTURE_BINDING_CUBE_MAP:
                return activeAuxTextureBinding(AUX_TEX_CUBE_MAP);
            case GL30.GL_TEXTURE_BINDING_2D_ARRAY:
                return activeAuxTextureBinding(AUX_TEX_2D_ARRAY);
            case GL31.GL_TEXTURE_BINDING_RECTANGLE:
                return activeAuxTextureBinding(AUX_TEX_RECTANGLE);
            case GL31.GL_TEXTURE_BINDING_BUFFER:
                return activeAuxTextureBinding(AUX_TEX_BUFFER);
            case GL33.GL_SAMPLER_BINDING: {
                if (!activeTextureValid) {
                    return null;
                }
                final int unit = activeTexture - GL13.GL_TEXTURE0;
                if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (samplerBindingValidMask & (1 << unit)) == 0) {
                    return null;
                }
                return samplerBindings[unit];
            }
            case GL11.GL_MATRIX_MODE:
                return matrixModeValid ? matrixMode : null;
            case GL11.GL_MODELVIEW_STACK_DEPTH:
                return matrixStackDepthValid ? matrixDepths[MODE_MODELVIEW] : null;
            case GL11.GL_PROJECTION_STACK_DEPTH:
                return matrixStackDepthValid ? matrixDepths[MODE_PROJECTION] : null;
            case GL11.GL_TEXTURE_STACK_DEPTH:
                return matrixStackDepthValid ? matrixDepths[MODE_TEXTURE] : null;
            case GL11.GL_ATTRIB_STACK_DEPTH:
                return attribStackDepthValid ? attribDepth : null;
            case GL11.GL_CLIENT_ATTRIB_STACK_DEPTH:
                return clientStackDepthValid ? clientDepth : null;
            case GL11.GL_LIST_BASE:
                return displayLists.listBase();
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
            case GL11.GL_LOGIC_OP_MODE:
                return logicOpModeValid ? logicOpMode : null;
            case GL11.GL_DEPTH_FUNC:
                return depthFuncValid ? depthFunc : null;
            case GL11.GL_STENCIL_FUNC:
                return (stencilFuncValidMask & STENCIL_FUNC_VALID) != 0 ? stencilFunc : null;
            case GL11.GL_STENCIL_REF:
                return (stencilFuncValidMask & STENCIL_REF_VALID) != 0 ? stencilRef : null;
            case GL11.GL_STENCIL_VALUE_MASK:
                return (stencilFuncValidMask & STENCIL_VALUE_MASK_VALID) != 0 ? stencilValueMask : null;
            case GL20.GL_STENCIL_BACK_FUNC:
                return (stencilBackFuncValidMask & STENCIL_FUNC_VALID) != 0 ? stencilBackFunc : null;
            case GL20.GL_STENCIL_BACK_REF:
                return (stencilBackFuncValidMask & STENCIL_REF_VALID) != 0 ? stencilBackRef : null;
            case GL20.GL_STENCIL_BACK_VALUE_MASK:
                return (stencilBackFuncValidMask & STENCIL_VALUE_MASK_VALID) != 0 ? stencilBackValueMask : null;
            case GL11.GL_STENCIL_WRITEMASK:
                return stencilWriteMaskValid ? stencilWriteMask : null;
            case GL20.GL_STENCIL_BACK_WRITEMASK:
                return stencilBackWriteMaskValid ? stencilBackWriteMask : null;
            case GL11.GL_STENCIL_FAIL:
                return (stencilOpValidMask & STENCIL_FAIL_VALID) != 0 ? stencilFail : null;
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL:
                return (stencilOpValidMask & STENCIL_PASS_DEPTH_FAIL_VALID) != 0 ? stencilPassDepthFail : null;
            case GL11.GL_STENCIL_PASS_DEPTH_PASS:
                return (stencilOpValidMask & STENCIL_PASS_DEPTH_PASS_VALID) != 0 ? stencilPassDepthPass : null;
            case GL20.GL_STENCIL_BACK_FAIL:
                return (stencilBackOpValidMask & STENCIL_FAIL_VALID) != 0 ? stencilBackFail : null;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL:
                return (stencilBackOpValidMask & STENCIL_PASS_DEPTH_FAIL_VALID) != 0 ? stencilBackPassDepthFail : null;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS:
                return (stencilBackOpValidMask & STENCIL_PASS_DEPTH_PASS_VALID) != 0 ? stencilBackPassDepthPass : null;
            case GL11.GL_STENCIL_CLEAR_VALUE:
                return clearStencilValid ? clearStencil : null;
            case GL11.GL_CULL_FACE_MODE:
                return cullFaceModeValid ? cullFaceMode : null;
            case GL11.GL_FRONT_FACE:
                return frontFaceValid ? frontFace : null;
            case GL11.GL_POLYGON_MODE:
                return polygonModeValid ? polygonModeFront : null;
            case GL11.GL_SHADE_MODEL:
                return shadeModelValid ? shadeModel : null;
            case GL15.GL_ARRAY_BUFFER_BINDING:
                return arrayBufferBindingValid ? arrayBufferBinding : null;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING:
                return elementArrayBufferBindingValid ? elementArrayBufferBinding : null;
            case GL31.GL_UNIFORM_BUFFER_BINDING:
                return uniformBufferBindingValid ? uniformBufferBinding : null;
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING:
                return shaderStorageBufferBindingValid ? shaderStorageBufferBinding : null;
            case GL21.GL_PIXEL_PACK_BUFFER_BINDING:
                return pixelPackBufferBindingValid ? pixelPackBufferBinding : null;
            case GL21.GL_PIXEL_UNPACK_BUFFER_BINDING:
                return pixelUnpackBufferBindingValid ? pixelUnpackBufferBinding : null;
            case GL31.GL_TEXTURE_BUFFER:
                return textureBufferBindingValid ? textureBufferBinding : null;
            case GL31.GL_COPY_READ_BUFFER:
                return copyReadBufferBindingValid ? copyReadBufferBinding : null;
            case GL31.GL_COPY_WRITE_BUFFER:
                return copyWriteBufferBindingValid ? copyWriteBufferBinding : null;
            case GL30.GL_VERTEX_ARRAY_BINDING:
                return vertexArrayBindingValid ? vertexArrayBinding : null;
            case GL30.GL_DRAW_FRAMEBUFFER_BINDING:
                return drawFramebufferBindingValid ? drawFramebufferBinding : null;
            case GL30.GL_READ_FRAMEBUFFER_BINDING:
                return readFramebufferBindingValid ? readFramebufferBinding : null;
            case GL30.GL_RENDERBUFFER_BINDING:
                return renderbufferBindingValid ? renderbufferBinding : null;
            default: {
                final int pixelSlot = pixelStoreSlot(pname);
                if (pixelSlot >= 0) {
                    return (pixelStoreValidMask & (1 << pixelSlot)) != 0 ? pixelStoreValues[pixelSlot] : null;
                }
                final Integer cachedCtx = intConstantCache.get(pname);
                if (cachedCtx != null) {
                    return cachedCtx;
                }
                if (GlConstantRegistry.isFramebufferConstant(pname)) {
                    return cachedFramebufferConstant(pname);
                }
                return null;
            }
        }
    }

    private Double getDoubleDirect(final int pname) {
        switch (pname) {
            case GL11.GL_ALPHA_TEST_REF:
                return alphaRefValid ? (double) alphaRef : null;
            case GL11.GL_LINE_WIDTH:
                return lineWidthValid ? (double) lineWidth : null;
            case GL11.GL_POINT_SIZE:
                return pointSizeValid ? (double) pointSize : null;
            case GL11.GL_POLYGON_OFFSET_FACTOR:
                return polygonOffsetValid ? (double) polygonOffsetFactor : null;
            case GL11.GL_POLYGON_OFFSET_UNITS:
                return polygonOffsetValid ? (double) polygonOffsetUnits : null;
            case GL11.GL_DEPTH_CLEAR_VALUE:
                return clearDepthValid ? clearDepth : null;
            case GL11.GL_DEPTH_RANGE:
                return depthRangeValid ? depthRangeNear : null;
            default: {
                final Float cachedFloat = floatConstantCache.get(pname);
                return cachedFloat != null ? cachedFloat.doubleValue() : null;
            }
        }
    }

    private Integer activeAuxTextureBinding(final int auxSlot) {
        if (!activeTextureValid) {
            return null;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TEXTURE_UNITS || (auxTextureValidMask[auxSlot] & (1 << unit)) == 0) {
            return null;
        }
        return auxTextureBindings[auxSlot][unit];
    }

    /** glGetBoolean(pname, ByteBuffer) 仿真：支持 4 值 GL_COLOR_WRITEMASK 以及全部已跟踪单值状态。 */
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

    /** glGetInteger(pname, IntBuffer) 仿真：支持多值状态与全部已跟踪单值枚举，不推进 position。 */
    public boolean getInteger(final int pname, final IntBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_VIEWPORT:
                if (!viewportValid || params.remaining() < 4) return false;
                params.put(pos, viewport, 0, 4);
                return true;
            case GL11.GL_SCISSOR_BOX:
                if (!scissorBoxValid || params.remaining() < 4) return false;
                params.put(pos, scissorBox, 0, 4);
                return true;
            case GL11.GL_COLOR_WRITEMASK:
                if (!colorMaskValid || params.remaining() < 4) return false;
                params.put(pos, (colorMaskBits & 1) != 0 ? 1 : 0);
                params.put(pos + 1, (colorMaskBits & 2) != 0 ? 1 : 0);
                params.put(pos + 2, (colorMaskBits & 4) != 0 ? 1 : 0);
                params.put(pos + 3, (colorMaskBits & 8) != 0 ? 1 : 0);
                return true;
            case GL11.GL_POLYGON_MODE:
                if (!polygonModeValid || params.remaining() < 2) return false;
                params.put(pos, polygonModeFront);
                params.put(pos + 1, polygonModeBack);
                return true;
            case GL11.GL_MAX_VIEWPORT_DIMS: {
                final int[] dims = int2ConstantCache.get(pname);
                if (dims == null || params.remaining() < 2) return false;
                params.put(pos, dims[0]);
                params.put(pos + 1, dims[1]);
                return true;
            }
            default:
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

    /** glGetFloat(pname, FloatBuffer) 仿真：矩阵栈顶、向量状态、只读范围常量以及全部单值状态。 */
    public boolean getFloat(final int pname, final FloatBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_MODELVIEW_MATRIX:
                return copyMatrixFloat(MODE_MODELVIEW, params, pos);
            case GL11.GL_PROJECTION_MATRIX:
                return copyMatrixFloat(MODE_PROJECTION, params, pos);
            case GL11.GL_TEXTURE_MATRIX:
                return copyMatrixFloat(MODE_TEXTURE, params, pos);
            case GL11.GL_VIEWPORT:
                if (!viewportValid || params.remaining() < 4) return false;
                for (int i = 0; i < 4; i++) params.put(pos + i, viewport[i]);
                return true;
            case GL11.GL_SCISSOR_BOX:
                if (!scissorBoxValid || params.remaining() < 4) return false;
                for (int i = 0; i < 4; i++) params.put(pos + i, scissorBox[i]);
                return true;
            case GL14.GL_BLEND_COLOR:
                if (!blendColorValid || params.remaining() < 4) return false;
                params.put(pos, blendColor, 0, 4);
                return true;
            case GL11.GL_COLOR_CLEAR_VALUE:
                if (!clearColorValid || params.remaining() < 4) return false;
                params.put(pos, clearColor, 0, 4);
                return true;
            case GL11.GL_DEPTH_RANGE:
                if (!depthRangeValid || params.remaining() < 2) return false;
                params.put(pos, (float) depthRangeNear);
                params.put(pos + 1, (float) depthRangeFar);
                return true;
            case GL12.GL_ALIASED_POINT_SIZE_RANGE:
            case GL12.GL_SMOOTH_POINT_SIZE_RANGE:
            case GL12.GL_ALIASED_LINE_WIDTH_RANGE:
            case GL12.GL_SMOOTH_LINE_WIDTH_RANGE: {
                final float[] range = float2ConstantCache.get(pname);
                if (range == null || params.remaining() < 2) return false;
                params.put(pos, range[0]);
                params.put(pos + 1, range[1]);
                return true;
            }
            default:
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

    /** glGetDouble(pname, DoubleBuffer) 仿真：矩阵栈顶、向量状态、只读范围常量以及全部单值状态。 */
    public boolean getDouble(final int pname, final DoubleBuffer params) {
        final int pos = params.position();
        switch (pname) {
            case GL11.GL_MODELVIEW_MATRIX:
                return copyMatrixDouble(MODE_MODELVIEW, params, pos);
            case GL11.GL_PROJECTION_MATRIX:
                return copyMatrixDouble(MODE_PROJECTION, params, pos);
            case GL11.GL_TEXTURE_MATRIX:
                return copyMatrixDouble(MODE_TEXTURE, params, pos);
            case GL11.GL_VIEWPORT:
                if (!viewportValid || params.remaining() < 4) return false;
                for (int i = 0; i < 4; i++) params.put(pos + i, viewport[i]);
                return true;
            case GL11.GL_SCISSOR_BOX:
                if (!scissorBoxValid || params.remaining() < 4) return false;
                for (int i = 0; i < 4; i++) params.put(pos + i, scissorBox[i]);
                return true;
            case GL14.GL_BLEND_COLOR:
                if (!blendColorValid || params.remaining() < 4) return false;
                for (int i = 0; i < 4; i++) params.put(pos + i, blendColor[i]);
                return true;
            case GL11.GL_COLOR_CLEAR_VALUE:
                if (!clearColorValid || params.remaining() < 4) return false;
                for (int i = 0; i < 4; i++) params.put(pos + i, clearColor[i]);
                return true;
            case GL11.GL_DEPTH_RANGE:
                if (!depthRangeValid || params.remaining() < 2) return false;
                params.put(pos, depthRangeNear);
                params.put(pos + 1, depthRangeFar);
                return true;
            case GL12.GL_ALIASED_POINT_SIZE_RANGE:
            case GL12.GL_SMOOTH_POINT_SIZE_RANGE:
            case GL12.GL_ALIASED_LINE_WIDTH_RANGE:
            case GL12.GL_SMOOTH_LINE_WIDTH_RANGE: {
                final float[] range = float2ConstantCache.get(pname);
                if (range == null || params.remaining() < 2) return false;
                params.put(pos, range[0]);
                params.put(pos + 1, range[1]);
                return true;
            }
            default:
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
        params.put(pos, matrixStacks[mode], topOffset(mode), 16);
        return true;
    }

    private boolean copyMatrixDouble(final int mode, final DoubleBuffer params, final int pos) {
        if (!isTopMatrixValid(mode) || params.remaining() < 16) {
            return false;
        }
        final float[] stack = matrixStacks[mode];
        final int top = topOffset(mode);
        for (int i = 0; i < 16; i++) {
            params.put(pos + i, stack[top + i]);
        }
        return true;
    }

    private static boolean isMultiValuePname(final int pname) {
        switch (pname) {
            case GL11.GL_VIEWPORT:
            case GL11.GL_SCISSOR_BOX:
            case GL11.GL_COLOR_WRITEMASK:
            case GL11.GL_POLYGON_MODE:
            case GL11.GL_DEPTH_RANGE:
            case GL14.GL_BLEND_COLOR:
            case GL11.GL_COLOR_CLEAR_VALUE:
            case GL11.GL_MODELVIEW_MATRIX:
            case GL11.GL_PROJECTION_MATRIX:
            case GL11.GL_TEXTURE_MATRIX:
            case GL11.GL_MAX_VIEWPORT_DIMS:
            case GL12.GL_ALIASED_POINT_SIZE_RANGE:
            case GL12.GL_SMOOTH_POINT_SIZE_RANGE:
            case GL12.GL_ALIASED_LINE_WIDTH_RANGE:
            case GL12.GL_SMOOTH_LINE_WIDTH_RANGE:
                return true;
            default:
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
        final int bit = GlCapRegistry.bitIndexOf(pname);
        if (bit >= 0) {
            final long mask = 1L << bit;
            if (value) {
                capEnabledBits |= mask;
            } else {
                capEnabledBits &= ~mask;
            }
            capValidBits |= mask;
        }
    }

    public void adoptColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        colorMaskBits = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        colorMaskValid = true;
    }

    public void adoptViewport(final int x, final int y, final int width, final int height) {
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
        viewportValid = true;
    }

    public void adoptScissorBox(final int x, final int y, final int width, final int height) {
        scissorBox[0] = x;
        scissorBox[1] = y;
        scissorBox[2] = width;
        scissorBox[3] = height;
        scissorBoxValid = true;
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
    }

    public void adoptAlphaRef(final float value) {
        alphaRef = value;
        alphaRefValid = true;
    }

    public void adoptFloat(final int pname, final float value) {
        switch (pname) {
            case GL11.GL_ALPHA_TEST_REF:
                alphaRef = value;
                alphaRefValid = true;
                break;
            case GL11.GL_LINE_WIDTH:
                lineWidth = value;
                lineWidthValid = true;
                break;
            case GL11.GL_POINT_SIZE:
                pointSize = value;
                pointSizeValid = true;
                break;
            case GL11.GL_POLYGON_OFFSET_FACTOR:
                polygonOffsetFactor = value;
                break;
            case GL11.GL_POLYGON_OFFSET_UNITS:
                polygonOffsetUnits = value;
                break;
            case GL11.GL_DEPTH_CLEAR_VALUE:
                clearDepth = value;
                clearDepthValid = true;
                break;
            default:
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
            case GL20.GL_CURRENT_PROGRAM:
                currentProgram = value;
                break;
            case GL41.GL_PROGRAM_PIPELINE_BINDING:
                programPipelineBinding = value;
                programPipelineBindingValid = true;
                break;
            case GL13.GL_ACTIVE_TEXTURE:
                activeTexture = value;
                activeTextureValid = true;
                break;
            case GL11.GL_DRAW_BUFFER:
                drawBuffer = value;
                drawBufferValid = true;
                break;
            case GL11.GL_TEXTURE_BINDING_2D:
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
            case GL11.GL_TEXTURE_BINDING_1D:
                adoptAuxTextureBinding(AUX_TEX_1D, value);
                break;
            case GL12.GL_TEXTURE_BINDING_3D:
                adoptAuxTextureBinding(AUX_TEX_3D, value);
                break;
            case GL13.GL_TEXTURE_BINDING_CUBE_MAP:
                adoptAuxTextureBinding(AUX_TEX_CUBE_MAP, value);
                break;
            case GL30.GL_TEXTURE_BINDING_2D_ARRAY:
                adoptAuxTextureBinding(AUX_TEX_2D_ARRAY, value);
                break;
            case GL31.GL_TEXTURE_BINDING_RECTANGLE:
                adoptAuxTextureBinding(AUX_TEX_RECTANGLE, value);
                break;
            case GL31.GL_TEXTURE_BINDING_BUFFER:
                adoptAuxTextureBinding(AUX_TEX_BUFFER, value);
                break;
            case GL33.GL_SAMPLER_BINDING:
                if (activeTextureValid) {
                    final int unit = activeTexture - GL13.GL_TEXTURE0;
                    if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
                        samplerBindings[unit] = value;
                        samplerBindingValidMask |= (1 << unit);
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
            case GL11.GL_LOGIC_OP_MODE:
                logicOpMode = value;
                logicOpModeValid = true;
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
            case GL20.GL_STENCIL_BACK_FUNC:
                stencilBackFunc = value;
                stencilBackFuncValidMask |= STENCIL_FUNC_VALID;
                break;
            case GL20.GL_STENCIL_BACK_REF:
                stencilBackRef = value;
                stencilBackFuncValidMask |= STENCIL_REF_VALID;
                break;
            case GL20.GL_STENCIL_BACK_VALUE_MASK:
                stencilBackValueMask = value;
                stencilBackFuncValidMask |= STENCIL_VALUE_MASK_VALID;
                break;
            case GL11.GL_STENCIL_WRITEMASK:
                stencilWriteMask = value;
                stencilWriteMaskValid = true;
                break;
            case GL20.GL_STENCIL_BACK_WRITEMASK:
                stencilBackWriteMask = value;
                stencilBackWriteMaskValid = true;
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
            case GL20.GL_STENCIL_BACK_FAIL:
                stencilBackFail = value;
                stencilBackOpValidMask |= STENCIL_FAIL_VALID;
                break;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL:
                stencilBackPassDepthFail = value;
                stencilBackOpValidMask |= STENCIL_PASS_DEPTH_FAIL_VALID;
                break;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS:
                stencilBackPassDepthPass = value;
                stencilBackOpValidMask |= STENCIL_PASS_DEPTH_PASS_VALID;
                break;
            case GL11.GL_STENCIL_CLEAR_VALUE:
                clearStencil = value;
                clearStencilValid = true;
                break;
            case GL11.GL_CULL_FACE_MODE:
                cullFaceMode = value;
                cullFaceModeValid = true;
                break;
            case GL11.GL_FRONT_FACE:
                frontFace = value;
                frontFaceValid = true;
                break;
            case GL11.GL_SHADE_MODEL:
                shadeModel = value;
                shadeModelValid = true;
                break;
            case GL15.GL_ARRAY_BUFFER_BINDING:
                arrayBufferBinding = value;
                arrayBufferBindingValid = true;
                break;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING:
                elementArrayBufferBinding = value;
                elementArrayBufferBindingValid = true;
                break;
            case GL31.GL_UNIFORM_BUFFER_BINDING:
                uniformBufferBinding = value;
                uniformBufferBindingValid = true;
                break;
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING:
                shaderStorageBufferBinding = value;
                shaderStorageBufferBindingValid = true;
                break;
            case GL21.GL_PIXEL_PACK_BUFFER_BINDING:
                pixelPackBufferBinding = value;
                pixelPackBufferBindingValid = true;
                break;
            case GL21.GL_PIXEL_UNPACK_BUFFER_BINDING:
                pixelUnpackBufferBinding = value;
                pixelUnpackBufferBindingValid = true;
                break;
            case GL31.GL_TEXTURE_BUFFER:
                textureBufferBinding = value;
                textureBufferBindingValid = true;
                break;
            case GL31.GL_COPY_READ_BUFFER:
                copyReadBufferBinding = value;
                copyReadBufferBindingValid = true;
                break;
            case GL31.GL_COPY_WRITE_BUFFER:
                copyWriteBufferBinding = value;
                copyWriteBufferBindingValid = true;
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
            case GL30.GL_RENDERBUFFER_BINDING:
                renderbufferBinding = value;
                renderbufferBindingValid = true;
                break;
            default: {
                final int pixelSlot = pixelStoreSlot(pname);
                if (pixelSlot >= 0) {
                    pixelStoreValues[pixelSlot] = value;
                    pixelStoreValidMask |= (1 << pixelSlot);
                    return;
                }
                final GlConstantRegistry.Kind kind = GlConstantRegistry.kindOf(pname);
                if (kind == GlConstantRegistry.Kind.CONTEXT_INT_1) {
                    intConstantCache.put(pname, value);
                } else if (kind == GlConstantRegistry.Kind.FRAMEBUFFER_INT_1) {
                    adoptFramebufferConstant(pname, value);
                } else if (pname == GL11.GL_TEXTURE_2D || GlCapRegistry.bitIndexOf(pname) >= 0) {
                    adoptBoolean(pname, value != 0);
                }
                break;
            }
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

    /** 并行舰船录制段拼接完成后（未配平 attrib 栈时的保守失效），保留视口、矩阵栈与对象名簿记。 */
    public void invalidateAfterParallelRender() {
        activeTextureValid = false;
        texture2dBindingValidMask = 0;
        Arrays.fill(auxTextureValidMask, 0);
        invalidateVolatileNonTextureState();
    }

    private void invalidateVolatileNonTextureState() {
        tex2dEnabledValidMask = 0;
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
    }

    public void invalidateAfterRetainedListReplay(final VertexStream.RetainedSideEffects fx) {
        if (fx == null || !fx.hasAnyInvalidation()) {
            return;
        }
        if (fx.mutatesTex2dBinding) {
            texture2dBindingValidMask = 0;
        }
        if (fx.mutatesTex2dEnable) {
            tex2dEnabledValidMask = 0;
        }
        if (fx.mutatesUnknownCap) {
            capValidBits = 0L;
        } else if (fx.mutatedCapMask != 0L) {
            capValidBits &= ~fx.mutatedCapMask;
        }
        if (fx.mutatesBlendFunc) {
            blendFuncValidMask = 0;
        }
        if (fx.mutatesAlphaFunc) {
            alphaFuncValid = false;
            alphaRefValid = false;
        }
        if (fx.mutatesColorMask) {
            colorMaskValid = false;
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
                matrixValidMask[MODE_TEXTURE] = 0L;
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
            for (int mode = 0; mode < MODE_COUNT; mode++) {
                matrixValidMask[mode] = 0L;
            }
        }
    }

    /** 复位次级切片独占上下文的矩阵/属性栈深度与易变状态，开启增量追踪。 */
    public void resetForSecondarySlice() {
        secondarySliceMode = true;
        sliceTouchedMask = 0L;
        sliceCapTouchedMask = 0L;
        sliceComplexAttrib = false;
        sliceTouchedEntryTex2dBinding = false;
        sliceEntryTex2dBinding = 0;
        sliceTouchedEntryTex2dEnabled = false;
        sliceEntryTex2dEnabled = false;
        sliceExplicitTex2dBindingMask = 0;
        sliceExplicitTex2dEnabledMask = 0;
        sliceUnknownTex2dBinding = false;
        sliceUnknownTex2dEnabled = false;
        sliceTouchedAuxTexBinding = false;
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
        depthRangeValid = false;
        pixelStoreValidMask = 0;
        clearTextureTargets();
        if (!texLevel0Params.isEmpty()) {
            texLevel0Params.clear();
        }
        invalidateAfterParallelRender();
    }

    /** 将次级切片录制期间产生的状态变更导出至复用容器，在工作线程结束切片前调用。 */
    public void exportSecondarySliceDelta(final SliceStateDelta out) {
        out.touchedMask = sliceTouchedMask;
        out.capTouchedMask = sliceCapTouchedMask;
        out.complexAttrib = sliceComplexAttrib || attribDepth > 0 || clientDepth > 0;
        out.touchedEntryTex2dBinding = sliceTouchedEntryTex2dBinding;
        out.entryTex2dBinding = sliceEntryTex2dBinding;
        out.touchedEntryTex2dEnabled = sliceTouchedEntryTex2dEnabled;
        out.entryTex2dEnabled = sliceEntryTex2dEnabled;
        out.explicitTex2dBindingMask = sliceExplicitTex2dBindingMask;
        out.explicitTex2dEnabledMask = sliceExplicitTex2dEnabledMask;
        out.unknownTex2dBinding = sliceUnknownTex2dBinding;
        out.unknownTex2dEnabled = sliceUnknownTex2dEnabled;
        out.touchedAuxTexBinding = sliceTouchedAuxTexBinding;
        if (sliceExplicitTex2dBindingMask != 0) {
            System.arraycopy(texture2dBinding, 0, out.texture2dBinding, 0, MAX_TEXTURE_UNITS);
            out.texture2dBindingValidMask = texture2dBindingValidMask;
        }
        if (sliceExplicitTex2dEnabledMask != 0) {
            out.tex2dEnabledMask = tex2dEnabledMask;
            out.tex2dEnabledValidMask = tex2dEnabledValidMask;
        }
        out.capEnabledBits = capEnabledBits;
        out.capValidBits = capValidBits;
        out.currentProgram = currentProgram;
        out.programPipelineBinding = programPipelineBinding;
        out.programPipelineBindingValid = programPipelineBindingValid;
        out.activeTexture = activeTexture;
        out.activeTextureValid = activeTextureValid;
        out.drawBuffer = drawBuffer;
        out.drawBufferValid = drawBufferValid;
        if ((sliceTouchedMask & SLICE_TOUCH_VIEWPORT) != 0) {
            System.arraycopy(viewport, 0, out.viewport, 0, 4);
            out.viewportValid = viewportValid;
        }
        if ((sliceTouchedMask & SLICE_TOUCH_DEPTH_RANGE) != 0) {
            out.depthRangeNear = depthRangeNear;
            out.depthRangeFar = depthRangeFar;
            out.depthRangeValid = depthRangeValid;
        }
        if ((sliceTouchedMask & SLICE_TOUCH_SCISSOR_BOX) != 0) {
            System.arraycopy(scissorBox, 0, out.scissorBox, 0, 4);
            out.scissorBoxValid = scissorBoxValid;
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
        out.logicOpMode = logicOpMode;
        out.logicOpModeValid = logicOpModeValid;
        if ((sliceTouchedMask & SLICE_TOUCH_BLEND_COLOR) != 0) {
            System.arraycopy(blendColor, 0, out.blendColor, 0, 4);
            out.blendColorValid = blendColorValid;
        }
        if ((sliceTouchedMask & SLICE_TOUCH_CLEAR_COLOR) != 0) {
            System.arraycopy(clearColor, 0, out.clearColor, 0, 4);
            out.clearColorValid = clearColorValid;
        }
        out.depthMask = depthMask;
        out.depthMaskValid = depthMaskValid;
        out.depthFunc = depthFunc;
        out.depthFuncValid = depthFuncValid;
        out.clearDepth = clearDepth;
        out.clearDepthValid = clearDepthValid;
        out.stencilFunc = stencilFunc;
        out.stencilRef = stencilRef;
        out.stencilValueMask = stencilValueMask;
        out.stencilFuncValidMask = stencilFuncValidMask;
        out.stencilBackFunc = stencilBackFunc;
        out.stencilBackRef = stencilBackRef;
        out.stencilBackValueMask = stencilBackValueMask;
        out.stencilBackFuncValidMask = stencilBackFuncValidMask;
        out.stencilWriteMask = stencilWriteMask;
        out.stencilWriteMaskValid = stencilWriteMaskValid;
        out.stencilBackWriteMask = stencilBackWriteMask;
        out.stencilBackWriteMaskValid = stencilBackWriteMaskValid;
        out.stencilFail = stencilFail;
        out.stencilPassDepthFail = stencilPassDepthFail;
        out.stencilPassDepthPass = stencilPassDepthPass;
        out.stencilOpValidMask = stencilOpValidMask;
        out.stencilBackFail = stencilBackFail;
        out.stencilBackPassDepthFail = stencilBackPassDepthFail;
        out.stencilBackPassDepthPass = stencilBackPassDepthPass;
        out.stencilBackOpValidMask = stencilBackOpValidMask;
        out.clearStencil = clearStencil;
        out.clearStencilValid = clearStencilValid;
        out.cullFaceMode = cullFaceMode;
        out.cullFaceModeValid = cullFaceModeValid;
        out.frontFace = frontFace;
        out.frontFaceValid = frontFaceValid;
        out.polygonModeFront = polygonModeFront;
        out.polygonModeBack = polygonModeBack;
        out.polygonModeValid = polygonModeValid;
        out.polygonOffsetFactor = polygonOffsetFactor;
        out.polygonOffsetUnits = polygonOffsetUnits;
        out.polygonOffsetValid = polygonOffsetValid;
        out.lineWidth = lineWidth;
        out.lineWidthValid = lineWidthValid;
        out.pointSize = pointSize;
        out.pointSizeValid = pointSizeValid;
        out.shadeModel = shadeModel;
        out.shadeModelValid = shadeModelValid;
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
        final long touched = delta.touchedMask;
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
        if ((touched & SLICE_TOUCH_PROGRAM_PIPELINE) != 0) {
            programPipelineBinding = delta.programPipelineBinding;
            programPipelineBindingValid = delta.programPipelineBindingValid;
        }
        if ((touched & SLICE_TOUCH_EXTRA_BINDINGS) != 0) {
            renderbufferBindingValid = false;
            samplerBindingValidMask = 0;
            uniformBufferBindingValid = false;
            shaderStorageBufferBindingValid = false;
            pixelPackBufferBindingValid = false;
            pixelUnpackBufferBindingValid = false;
            textureBufferBindingValid = false;
            copyReadBufferBindingValid = false;
            copyWriteBufferBindingValid = false;
        }
        if ((touched & SLICE_TOUCH_PIXEL_STORE) != 0) {
            pixelStoreValidMask = 0;
        }
        if (delta.touchedAuxTexBinding) {
            Arrays.fill(auxTextureValidMask, 0);
        }
        if (delta.complexAttrib) {
            invalidateAfterParallelRender();
            drawBufferValid = false;
            if ((touched & SLICE_TOUCH_VIEWPORT) != 0) {
                viewportValid = false;
            }
            if ((touched & SLICE_TOUCH_DEPTH_RANGE) != 0) {
                depthRangeValid = false;
            }
            arrayBufferBindingValid = false;
            pixelStoreValidMask = 0;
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
                markTexture2d(delta.entryTex2dBinding);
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
                        markTexture2d(tex);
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
        if ((touched & SLICE_TOUCH_DEPTH_RANGE) != 0) {
            depthRangeNear = delta.depthRangeNear;
            depthRangeFar = delta.depthRangeFar;
            depthRangeValid = delta.depthRangeValid;
        }
        if ((touched & SLICE_TOUCH_SCISSOR_BOX) != 0) {
            System.arraycopy(delta.scissorBox, 0, scissorBox, 0, 4);
            scissorBoxValid = delta.scissorBoxValid;
        }
        final long capTouched = delta.capTouchedMask;
        if (capTouched != 0L) {
            capEnabledBits = (capEnabledBits & ~capTouched) | (delta.capEnabledBits & capTouched);
            capValidBits = (capValidBits & ~capTouched) | (delta.capValidBits & capTouched);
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
        if ((touched & SLICE_TOUCH_CLEAR_DEPTH) != 0) {
            clearDepth = delta.clearDepth;
            clearDepthValid = delta.clearDepthValid;
        }
        if ((touched & SLICE_TOUCH_STENCIL_FUNC_FRONT) != 0) {
            stencilFunc = delta.stencilFunc;
            stencilRef = delta.stencilRef;
            stencilValueMask = delta.stencilValueMask;
            stencilFuncValidMask = delta.stencilFuncValidMask;
        }
        if ((touched & SLICE_TOUCH_STENCIL_FUNC_BACK) != 0) {
            stencilBackFunc = delta.stencilBackFunc;
            stencilBackRef = delta.stencilBackRef;
            stencilBackValueMask = delta.stencilBackValueMask;
            stencilBackFuncValidMask = delta.stencilBackFuncValidMask;
        }
        if ((touched & SLICE_TOUCH_STENCIL_MASK_FRONT) != 0) {
            stencilWriteMask = delta.stencilWriteMask;
            stencilWriteMaskValid = delta.stencilWriteMaskValid;
        }
        if ((touched & SLICE_TOUCH_STENCIL_MASK_BACK) != 0) {
            stencilBackWriteMask = delta.stencilBackWriteMask;
            stencilBackWriteMaskValid = delta.stencilBackWriteMaskValid;
        }
        if ((touched & SLICE_TOUCH_CLEAR_STENCIL) != 0) {
            clearStencil = delta.clearStencil;
            clearStencilValid = delta.clearStencilValid;
        }
        if ((touched & SLICE_TOUCH_STENCIL_OP_FRONT) != 0) {
            stencilFail = delta.stencilFail;
            stencilPassDepthFail = delta.stencilPassDepthFail;
            stencilPassDepthPass = delta.stencilPassDepthPass;
            stencilOpValidMask = delta.stencilOpValidMask;
        }
        if ((touched & SLICE_TOUCH_STENCIL_OP_BACK) != 0) {
            stencilBackFail = delta.stencilBackFail;
            stencilBackPassDepthFail = delta.stencilBackPassDepthFail;
            stencilBackPassDepthPass = delta.stencilBackPassDepthPass;
            stencilBackOpValidMask = delta.stencilBackOpValidMask;
        }
        if ((touched & SLICE_TOUCH_CULL_FACE) != 0) {
            cullFaceMode = delta.cullFaceMode;
            cullFaceModeValid = delta.cullFaceModeValid;
        }
        if ((touched & SLICE_TOUCH_FRONT_FACE) != 0) {
            frontFace = delta.frontFace;
            frontFaceValid = delta.frontFaceValid;
        }
        if ((touched & SLICE_TOUCH_POLYGON_MODE) != 0) {
            polygonModeFront = delta.polygonModeFront;
            polygonModeBack = delta.polygonModeBack;
            polygonModeValid = delta.polygonModeValid;
        }
        if ((touched & SLICE_TOUCH_POLYGON_OFFSET) != 0) {
            polygonOffsetFactor = delta.polygonOffsetFactor;
            polygonOffsetUnits = delta.polygonOffsetUnits;
            polygonOffsetValid = delta.polygonOffsetValid;
        }
        if ((touched & SLICE_TOUCH_LINE_WIDTH) != 0) {
            lineWidth = delta.lineWidth;
            lineWidthValid = delta.lineWidthValid;
        }
        if ((touched & SLICE_TOUCH_POINT_SIZE) != 0) {
            pointSize = delta.pointSize;
            pointSizeValid = delta.pointSizeValid;
        }
        if ((touched & SLICE_TOUCH_SHADE_MODEL) != 0) {
            shadeModel = delta.shadeModel;
            shadeModelValid = delta.shadeModelValid;
        }
        if ((touched & SLICE_TOUCH_LOGIC_OP) != 0) {
            logicOpMode = delta.logicOpMode;
            logicOpModeValid = delta.logicOpModeValid;
        }
        if ((touched & SLICE_TOUCH_BLEND_COLOR) != 0) {
            System.arraycopy(delta.blendColor, 0, blendColor, 0, 4);
            blendColorValid = delta.blendColorValid;
        }
        if ((touched & SLICE_TOUCH_CLEAR_COLOR) != 0) {
            System.arraycopy(delta.clearColor, 0, clearColor, 0, 4);
            clearColorValid = delta.clearColorValid;
        }
    }

    /** 屏障后的权威快照覆盖全部跟踪状态。 */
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
        adoptMatrixTop(MODE_TEXTURE, snapshot.textureMatrixTop);
        tex2dEnabledMask = snapshot.tex2dEnabledMask;
        tex2dEnabledValidMask = -1;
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
        vertexArrayBinding = snapshot.vertexArrayBinding;
        vertexArrayBindingValid = snapshot.vertexArrayBindingValid;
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

    private static int auxTexTargetSlot(final int target) {
        switch (target) {
            case GL11.GL_TEXTURE_1D:
                return AUX_TEX_1D;
            case GL12.GL_TEXTURE_3D:
                return AUX_TEX_3D;
            case GL13.GL_TEXTURE_CUBE_MAP:
                return AUX_TEX_CUBE_MAP;
            case GL30.GL_TEXTURE_2D_ARRAY:
                return AUX_TEX_2D_ARRAY;
            case GL31.GL_TEXTURE_RECTANGLE:
                return AUX_TEX_RECTANGLE;
            case GL31.GL_TEXTURE_BUFFER:
                return AUX_TEX_BUFFER;
            default:
                return -1;
        }
    }

    private static int pixelStoreSlot(final int pname) {
        switch (pname) {
            case GL11.GL_UNPACK_ALIGNMENT:
                return PIXEL_UNPACK_ALIGNMENT;
            case GL11.GL_PACK_ALIGNMENT:
                return PIXEL_PACK_ALIGNMENT;
            case GL11.GL_UNPACK_ROW_LENGTH:
                return PIXEL_UNPACK_ROW_LENGTH;
            case GL11.GL_PACK_ROW_LENGTH:
                return PIXEL_PACK_ROW_LENGTH;
            case GL11.GL_UNPACK_SKIP_ROWS:
                return PIXEL_UNPACK_SKIP_ROWS;
            case GL11.GL_PACK_SKIP_ROWS:
                return PIXEL_PACK_SKIP_ROWS;
            case GL11.GL_UNPACK_SKIP_PIXELS:
                return PIXEL_UNPACK_SKIP_PIXELS;
            case GL11.GL_PACK_SKIP_PIXELS:
                return PIXEL_PACK_SKIP_PIXELS;
            case GL11.GL_UNPACK_LSB_FIRST:
                return PIXEL_UNPACK_LSB_FIRST;
            case GL11.GL_PACK_LSB_FIRST:
                return PIXEL_PACK_LSB_FIRST;
            case GL11.GL_UNPACK_SWAP_BYTES:
                return PIXEL_UNPACK_SWAP_BYTES;
            case GL11.GL_PACK_SWAP_BYTES:
                return PIXEL_PACK_SWAP_BYTES;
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
