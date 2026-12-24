package github.kasuminova.ssoptimizer.bridge.state;

import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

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

    private static final int CAP_COUNT = 5;
    public static final int[] TRACKED_CAPS = {
            GL11.GL_TEXTURE_2D,
            GL11.GL_BLEND,
            GL11.GL_ALPHA_TEST,
            GL11.GL_STENCIL_TEST,
            GL11.GL_SCISSOR_TEST,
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
    };
    private final boolean[] capEnabled = new boolean[CAP_COUNT];
    /** pop 恢复未快照能力时失效，绝对设置或采入权威值后重新生效。 */
    private final boolean[] capValid   = {true, true, true, true, true};
    /** GL_TEXTURE_2D 属于 per-texture-unit 状态，按位记录 0..31 单元的启用态与有效位。 */
    private int tex2dEnabledMask;
    private int tex2dEnabledValidMask = -1;

    private int     blendEquation      = GL14.GL_FUNC_ADD;
    private boolean blendEquationValid = true;
    private int     alphaFunc      = GL11.GL_ALWAYS;
    private boolean alphaFuncValid = true;
    private float   alphaRef;
    private boolean alphaRefValid = true;

    private int     arrayBufferBinding;
    private boolean arrayBufferBindingValid = true;
    private int elementArrayBufferBinding;

    private final boolean[][] attribCapSnaps        = new boolean[MAX_ATTRIB_STACK][CAP_COUNT];
    private final int[]       attribCapSnapSet      = new int[MAX_ATTRIB_STACK];
    private final int[]     attribBlendEqSnaps       = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendEqSnapValid   = new boolean[MAX_ATTRIB_STACK];
    private final int[]     attribAlphaFuncSnaps     = new int[MAX_ATTRIB_STACK];
    private final float[]   attribAlphaRefSnaps      = new float[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaSnapValid     = new boolean[MAX_ATTRIB_STACK];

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
    /** 未知显示列表按保守范围使可变状态失效，不清除既有纹理对象尺寸缓存（除非列表内显式编译了 glTexImage2D）。 */
    private static final int LIST_SIDE_ALL             = LIST_SIDE_ACTIVE_TEXTURE
            | LIST_SIDE_TEX2D_BINDING
            | LIST_SIDE_DRAW_BUFFER
            | LIST_SIDE_VIEWPORT
            | LIST_SIDE_MATRIX_MODE
            | LIST_SIDE_MATRICES
            | LIST_SIDE_CAPS
            | LIST_SIDE_BLEND_EQ
            | LIST_SIDE_ALPHA_FUNC;

    private final java.util.Map<Integer, Integer> displayListSideEffects = new java.util.HashMap<>();
    private int listBase;
    private int compilingListId;
    private int compilingListMode;
    private int compilingListSideEffects;
    private int compilingListTentativeSideEffects;
    private final int[] compilingListAttribMasks = new int[MAX_ATTRIB_STACK];
    private int compilingListAttribDepth;

    public SimulatedGlState() {
        for (int mode = 0; mode < MODE_COUNT; mode++) {
            matrixDepths[mode] = 1;
            identity(matrixStacks[mode], 0);
        }
    }

    public void onUseProgram(final int program) {
        currentProgram = program;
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
    private final java.util.BitSet textureNameBits = new java.util.BitSet(1024);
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
            return textureNameBits.get(texture);
        }
        return overflowTextureNames != null && overflowTextureNames.contains(texture);
    }

    public void onGenTexture(final int texture) {
        addTextureName(texture);
    }

    private void addTextureName(final int texture) {
        if (texture >= 0 && texture < FAST_TEXTURE_ID_LIMIT) {
            textureNameBits.set(texture);
            return;
        }
        if (overflowTextureNames == null) {
            overflowTextureNames = new java.util.HashSet<>();
        }
        overflowTextureNames.add(texture);
    }

    private void removeTextureName(final int texture) {
        if (texture >= 0 && texture < FAST_TEXTURE_ID_LIMIT) {
            textureNameBits.clear(texture);
            return;
        }
        if (overflowTextureNames != null) {
            overflowTextureNames.remove(texture);
        }
    }

    private void clearTextureNames() {
        textureNameBits.clear();
        if (overflowTextureNames != null) {
            overflowTextureNames.clear();
        }
    }

    public void onActiveTexture(final int texture) {
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_ACTIVE_TEXTURE, GL11.GL_TEXTURE_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        activeTexture = texture;
        activeTextureValid = true;
    }

    public void onDrawBuffer(final int mode) {
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_DRAW_BUFFER, GL11.GL_COLOR_BUFFER_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        drawBuffer = mode;
        drawBufferValid = true;
    }

    /**
     * glDrawBuffers 簿记：GL_DRAW_BUFFER 单值查询的规范语义即 DRAW_BUFFER0，
     * 记录 buffers 首元素（与模组保存/恢复惯用法逐指令一致）。
     */
    public void onDrawBuffers(final int firstBuffer) {
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_DRAW_BUFFER, GL11.GL_COLOR_BUFFER_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        drawBuffer = firstBuffer;
        drawBufferValid = true;
    }

    public void onViewport(final int x, final int y, final int width, final int height) {
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_VIEWPORT, GL11.GL_VIEWPORT_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
        viewportValid = true;
    }

    public void onBindTexture(final int target, final int texture) {
        if (compilingListId != 0) {
            if (target == GL11.GL_TEXTURE_2D) {
                recordListSideEffect(LIST_SIDE_TEX2D_BINDING, GL11.GL_TEXTURE_BIT);
            }
            if (compilingListMode == GL11.GL_COMPILE) {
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
            texture2dBindingValidMask = 0;
            return;
        }
        final int unit = activeTexture - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TEXTURE_UNITS) {
            texture2dBinding[unit] = texture;
            texture2dBindingValidMask |= (1 << unit);
        }
    }

    public void onDeleteTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        removeTextureName(texture);
        texLevel0Params.remove(texture);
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
        if (compilingListId != 0) {
            if (target == GL11.GL_TEXTURE_2D && level == 0) {
                recordListSideEffect(LIST_SIDE_TEX_PARAMS, 0);
            }
            if (compilingListMode == GL11.GL_COMPILE) {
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
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_MATRIX_MODE, GL11.GL_TRANSFORM_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        matrixMode = mode;
        matrixModeValid = true;
    }

    public void onEnable(final int cap) {
        final int slot = capSlot(cap);
        if (compilingListId != 0) {
            if (slot >= 0) {
                recordListSideEffect(LIST_SIDE_CAPS, CAP_PUSH_MASKS[slot]);
            }
            if (compilingListMode == GL11.GL_COMPILE) {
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
        }
    }

    public void onDisable(final int cap) {
        final int slot = capSlot(cap);
        if (compilingListId != 0) {
            if (slot >= 0) {
                recordListSideEffect(LIST_SIDE_CAPS, CAP_PUSH_MASKS[slot]);
            }
            if (compilingListMode == GL11.GL_COMPILE) {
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
        }
    }

    public void onBlendEquation(final int mode) {
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_BLEND_EQ, GL11.GL_COLOR_BUFFER_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        blendEquation = mode;
        blendEquationValid = true;
    }

    public void onAlphaFunc(final int func, final float ref) {
        if (compilingListId != 0) {
            recordListSideEffect(LIST_SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT);
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        alphaFunc = func;
        alphaRef = ref;
        alphaFuncValid = true;
        alphaRefValid = true;
    }

    /** glBindBuffer 簿记；其余 target（PIXEL_PACK 等）不跟踪。 */
    public void onBindBuffer(final int target, final int buffer) {
        if (target == GL15.GL_ARRAY_BUFFER) {
            arrayBufferBinding = buffer;
            arrayBufferBindingValid = true;
        } else if (target == GL15.GL_ELEMENT_ARRAY_BUFFER) {
            elementArrayBufferBinding = buffer;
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
        if (list == 0) {
            return;
        }
        compilingListId = list;
        compilingListMode = mode;
        compilingListSideEffects = 0;
        compilingListTentativeSideEffects = 0;
        compilingListAttribDepth = 0;
    }

    public void onEndList() {
        if (compilingListId == 0) {
            return;
        }
        int effects = compilingListSideEffects;
        if (compilingListAttribDepth != 0) {
            effects |= compilingListTentativeSideEffects | LIST_SIDE_ATTRIB_UNPAIRED;
        }
        displayListSideEffects.put(compilingListId, effects);
        compilingListId = 0;
        compilingListMode = 0;
        compilingListSideEffects = 0;
        compilingListTentativeSideEffects = 0;
        compilingListAttribDepth = 0;
    }

    public void onDeleteLists(final int list, final int range) {
        if (range <= 0 || displayListSideEffects.isEmpty()) {
            return;
        }
        if (range <= displayListSideEffects.size()) {
            for (int i = 0; i < range; i++) {
                displayListSideEffects.remove(list + i);
            }
        } else {
            final long endExclusive = (long) list + range;
            displayListSideEffects.keySet().removeIf(id -> id >= list && id < endExclusive);
        }
    }

    public void onListBase(final int base) {
        if (compilingListId != 0 && compilingListMode == GL11.GL_COMPILE) {
            return;
        }
        listBase = base;
    }

    /** 未知显示列表的保守全失效入口。 */
    public void onCallList() {
        if (compilingListId != 0) {
            compilingListSideEffects |= LIST_SIDE_ALL;
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        invalidateByListSideEffects(LIST_SIDE_ALL);
    }

    /** 按编译期记录的副作用掩码精确失效；未记录的列表保守执行全失效。 */
    public void onCallList(final int list) {
        if (list == 0) {
            return;
        }
        final Integer recorded = displayListSideEffects.get(list);
        final int effects = recorded != null ? recorded : LIST_SIDE_ALL;
        if (compilingListId != 0) {
            compilingListSideEffects |= effects;
            if (compilingListMode == GL11.GL_COMPILE) {
                return;
            }
        }
        invalidateByListSideEffects(effects);
    }

    public void onCallLists(final ByteBuffer lists) {
        if (lists == null) {
            return;
        }
        for (int i = lists.position(); i < lists.limit(); i++) {
            onCallList(listBase + (lists.get(i) & 0xFF));
        }
    }

    public void onCallLists(final ShortBuffer lists) {
        if (lists == null) {
            return;
        }
        for (int i = lists.position(); i < lists.limit(); i++) {
            onCallList(listBase + (lists.get(i) & 0xFFFF));
        }
    }

    public void onCallLists(final IntBuffer lists) {
        if (lists == null) {
            return;
        }
        for (int i = lists.position(); i < lists.limit(); i++) {
            onCallList(listBase + lists.get(i));
        }
    }

    private boolean recordMatrixMutationAndCheckCompileOnly() {
        if (compilingListId == 0) {
            return false;
        }
        compilingListSideEffects |= LIST_SIDE_MATRICES;
        return compilingListMode == GL11.GL_COMPILE;
    }

    private void recordListSideEffect(final int sideEffectBit, final int coveringAttribMask) {
        if (coveringAttribMask != 0 && isCoveredByListAttrib(coveringAttribMask)) {
            compilingListTentativeSideEffects |= sideEffectBit;
        } else {
            compilingListSideEffects |= sideEffectBit;
        }
    }

    private boolean isCoveredByListAttrib(final int coveringAttribMask) {
        final int limit = Math.min(compilingListAttribDepth, MAX_ATTRIB_STACK);
        for (int i = 0; i < limit; i++) {
            if ((compilingListAttribMasks[i] & coveringAttribMask) != 0) {
                return true;
            }
        }
        return false;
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
            blendEquationValid = false;
        }
        if ((mask & LIST_SIDE_ALPHA_FUNC) != 0) {
            alphaFuncValid = false;
            alphaRefValid = false;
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
        if (compilingListId != 0) {
            if (compilingListAttribDepth < MAX_ATTRIB_STACK) {
                compilingListAttribMasks[compilingListAttribDepth++] = mask;
            } else {
                compilingListSideEffects |= LIST_SIDE_ATTRIB_UNPAIRED;
            }
            if (compilingListMode == GL11.GL_COMPILE) {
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
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0 && drawBufferValid) {
            attribDrawBufferSnaps[attribDepth] = drawBuffer;
            attribDrawBufferSnapValid[attribDepth] = true;
        } else {
            attribDrawBufferSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0 && blendEquationValid) {
            attribBlendEqSnaps[attribDepth] = blendEquation;
            attribBlendEqSnapValid[attribDepth] = true;
        } else {
            attribBlendEqSnapValid[attribDepth] = false;
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0 && alphaFuncValid && alphaRefValid) {
            attribAlphaFuncSnaps[attribDepth] = alphaFunc;
            attribAlphaRefSnaps[attribDepth] = alphaRef;
            attribAlphaSnapValid[attribDepth] = true;
        } else {
            attribAlphaSnapValid[attribDepth] = false;
        }
        attribMasks[attribDepth++] = mask;
    }

    public void onPopAttrib() {
        if (compilingListId != 0) {
            if (compilingListAttribDepth > 0) {
                compilingListAttribDepth--;
            } else {
                compilingListSideEffects |= LIST_SIDE_ATTRIB_UNPAIRED;
            }
            if (compilingListMode == GL11.GL_COMPILE) {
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
            if (attribBlendEqSnapValid[attribDepth]) {
                blendEquation = attribBlendEqSnaps[attribDepth];
                blendEquationValid = true;
            } else {
                blendEquationValid = false;
            }
            if (attribAlphaSnapValid[attribDepth]) {
                alphaFunc = attribAlphaFuncSnaps[attribDepth];
                alphaRef = attribAlphaRefSnaps[attribDepth];
                alphaFuncValid = true;
                alphaRefValid = true;
            } else {
                alphaFuncValid = false;
                alphaRefValid = false;
            }
        }
    }

    /** glPushClientAttrib 簿记：仅 CLIENT_VERTEX_ARRAY_BIT 覆盖的 ARRAY_BUFFER 绑定。 */
    public void onPushClientAttrib(final int mask) {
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
        currentProgram = 0;
        activeTexture = GL13.GL_TEXTURE0;
        activeTextureValid = true;
        drawBuffer = GL11.GL_BACK;
        drawBufferValid = true;
        viewportValid = false;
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
        blendEquation = GL14.GL_FUNC_ADD;
        blendEquationValid = true;
        alphaFunc = GL11.GL_ALWAYS;
        alphaRef = 0.0f;
        alphaFuncValid = true;
        alphaRefValid = true;
        arrayBufferBinding = 0;
        arrayBufferBindingValid = true;
        elementArrayBufferBinding = 0;
        clientDepth = 0;
        programNames.clear();
        pendingDeletePrograms.clear();
        clearTextureNames();
        texLevel0Params.clear();
        capsCache.clear();
        displayListSideEffects.clear();
        listBase = 0;
        compilingListId = 0;
        compilingListMode = 0;
        compilingListSideEffects = 0;
        compilingListTentativeSideEffects = 0;
        compilingListAttribDepth = 0;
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
            case GL14.GL_BLEND_EQUATION:
                return blendEquationValid ? blendEquation : null;
            case GL11.GL_ALPHA_TEST_FUNC:
                return alphaFuncValid ? alphaFunc : null;
            case GL15.GL_ARRAY_BUFFER_BINDING:
                return arrayBufferBindingValid ? arrayBufferBinding : null;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING:
                return elementArrayBufferBinding;
            default:
                return null;
        }
    }

    public Boolean getBoolean(final int pname) {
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

    /** glGetInteger(pname, IntBuffer) 仿真：当前仅 GL_VIEWPORT（4 值）。 */
    public boolean getInteger(final int pname, final IntBuffer params) {
        if (pname != GL11.GL_VIEWPORT || !viewportValid || params.remaining() < 4) {
            return false;
        }
        params.put(params.position(), viewport, 0, 4);
        return true;
    }


    public void adoptBoolean(final int pname, final boolean value) {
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
            case GL14.GL_BLEND_EQUATION:
                blendEquation = value;
                blendEquationValid = true;
                break;
            case GL11.GL_ALPHA_TEST_FUNC:
                alphaFunc = value;
                alphaFuncValid = true;
                break;
            case GL15.GL_ARRAY_BUFFER_BINDING:
                arrayBufferBinding = value;
                arrayBufferBindingValid = true;
                break;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING:
                elementArrayBufferBinding = value;
                break;
            default:
                break;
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
        blendEquation = snapshot.blendEquation;
        blendEquationValid = true;
        alphaFunc = snapshot.alphaFunc;
        alphaFuncValid = true;
        alphaRef = snapshot.alphaRef;
        alphaRefValid = true;
        arrayBufferBinding = snapshot.arrayBufferBinding;
        arrayBufferBindingValid = true;
        elementArrayBufferBinding = snapshot.elementArrayBufferBinding;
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
