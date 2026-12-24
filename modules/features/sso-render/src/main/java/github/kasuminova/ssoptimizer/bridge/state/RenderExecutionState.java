package github.kasuminova.ssoptimizer.bridge.state;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.BitSet;

/** 渲染线程独占执行的真实 OpenGL 状态镜像，用于判定矩阵折叠与实例化着色器的安全条件。 */
public final class RenderExecutionState {
    public static final int MAX_ATTRIB_STACK = 64;
    public static final int DEFAULT_MAX_ATTRIB_STACK = 16;
    public static final int DEFAULT_MAX_TEXTURE_STACK_DEPTH = 10;
    private static final int MAX_TEXTURE_PUSHES_CAP = 64;
    public static final int MAX_TRACKED_TEX_UNITS = 16;
    private static final int ALL_UNITS_KNOWN_MASK = (1 << MAX_TRACKED_TEX_UNITS) - 1;

    public static final int SIDE_TEX_ENV = 1;
    public static final int SIDE_TEX_MATRIX = 1 << 1;
    public static final int SIDE_NON_ZERO_TEX_UNIT = 1 << 2;
    public static final int SIDE_ALPHA_TEST = 1 << 3;
    public static final int SIDE_FOG = 1 << 4;
    public static final int SIDE_PROGRAM = 1 << 5;
    public static final int SIDE_MATRIX_MODE = 1 << 6;
    public static final int SIDE_ACTIVE_TEX_UNIT = 1 << 7;
    public static final int SIDE_UNKNOWN = 1 << 8;
    public static final int SIDE_ALPHA_FUNC = 1 << 9;

    private int activeProgram;
    private boolean programUnknown;
    private int programPipeline;
    private int activeTextureUnit = GL13.GL_TEXTURE0;
    private boolean activeTextureUnitUnknown;
    private int matrixMode = GL11.GL_MODELVIEW;
    private boolean matrixModeUnknown;
    private boolean textureMatrixIdentity = true;
    private long textureMatrixStackMask;
    private int textureMatrixDepth;
    private int maxTexturePushes = DEFAULT_MAX_TEXTURE_STACK_DEPTH - 1;
    private boolean alphaTestEnabled;
    private int alphaFunc = GL11.GL_ALWAYS;
    private float alphaRef;
    private boolean alphaFuncUnknown;
    private boolean fogEnabled;
    private boolean texEnvDefault = true;
    private int boundVao;
    private int vao0ElementArrayBufferBinding;
    private final int[] boundTex2d = new int[MAX_TRACKED_TEX_UNITS];
    private int boundTex2dKnownMask = ALL_UNITS_KNOWN_MASK;
    private final BitSet knownTex2dIds = new BitSet();
    private final BitSet knownNon2dTexIds = new BitSet();

    private final int[] attribMasks = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaTest = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribAlphaFunc = new int[MAX_ATTRIB_STACK];
    private final float[] attribAlphaRef = new float[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaFuncUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribFog = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribMatrixMode = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribMatrixModeUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribTexEnvDefault = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribActiveTextureUnit = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribActiveTextureUnitUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribListBase = new int[MAX_ATTRIB_STACK];
    private final int[][] attribBoundTex2d = new int[MAX_ATTRIB_STACK][MAX_TRACKED_TEX_UNITS];
    private final int[] attribBoundTex2dKnownMask = new int[MAX_ATTRIB_STACK];
    private int attribDepth;
    private int maxAttribStackDepth = DEFAULT_MAX_ATTRIB_STACK;

    private final DisplayListEffectTracker displayLists =
            new DisplayListEffectTracker(MAX_ATTRIB_STACK, DEFAULT_MAX_ATTRIB_STACK);
    private final int[] compilingListAttribActiveTexUnit = new int[MAX_ATTRIB_STACK];
    private final int[] compilingListAttribMatrixMode = new int[MAX_ATTRIB_STACK];
    private int compilingListInitialMatrixMode = GL11.GL_MODELVIEW;
    private int compilingListMatrixMode = GL11.GL_MODELVIEW;
    private int compilingListInitialActiveTextureUnit = GL13.GL_TEXTURE0;
    private int compilingListActiveTextureUnit = GL13.GL_TEXTURE0;
    private int compilingListTexMatrixDepth;

    public boolean canFold2dMatrix() {
        return activeProgram == 0
                && !programUnknown
                && programPipeline == 0
                && !matrixModeUnknown
                && matrixMode == GL11.GL_MODELVIEW;
    }

    public boolean canUseInstancedShader() {
        return activeProgram == 0
                && !programUnknown
                && programPipeline == 0
                && !matrixModeUnknown
                && !activeTextureUnitUnknown
                && activeTextureUnit == GL13.GL_TEXTURE0
                && textureMatrixIdentity
                && (!alphaTestEnabled || isAlphaTestNotEqualZero())
                && !fogEnabled
                && texEnvDefault;
    }

    public boolean isAlphaTestNotEqualZero() {
        return alphaTestEnabled
                && !alphaFuncUnknown
                && alphaFunc == GL11.GL_NOTEQUAL
                && alphaRef == 0.0f;
    }

    public boolean isAlphaTestBlockingInstanced() {
        return alphaTestEnabled && !isAlphaTestNotEqualZero();
    }

    public int alphaFunc() {
        return alphaFunc;
    }

    public float alphaRef() {
        return alphaRef;
    }

    /**
     * 计算当前可安全使用的连续纹理槽位数量（下限 1，仅占 GL_TEXTURE0）。
     * 只要某个非 0 单元的 2D 绑定未知，就收紧上限避免覆写外部未知纹理单元。
     */
    public int availableTextureSlots(final int maxHardwareSlots) {
        final int limit = Math.min(MAX_TRACKED_TEX_UNITS, Math.max(1, maxHardwareSlots));
        for (int unit = 1; unit < limit; unit++) {
            if ((boundTex2dKnownMask & (1 << unit)) == 0) {
                return unit;
            }
        }
        return limit;
    }

    /** 按真实 OpenGL 驱动上限配置纹理矩阵栈和属性栈深度。 */
    public void configureStackLimits(final int maxTextureStackDepth, final int maxAttribDepth) {
        if (maxTextureStackDepth >= 2) {
            maxTexturePushes = Math.min(MAX_TEXTURE_PUSHES_CAP, Math.max(1, maxTextureStackDepth - 1));
            if (textureMatrixDepth > maxTexturePushes) {
                textureMatrixDepth = maxTexturePushes;
            }
        }
        if (maxAttribDepth >= 1) {
            maxAttribStackDepth = Math.min(MAX_ATTRIB_STACK, maxAttribDepth);
            if (attribDepth > maxAttribStackDepth) {
                attribDepth = maxAttribStackDepth;
            }
            displayLists.setMaxAttribStackDepth(maxAttribStackDepth);
        }
    }

    /**
     * 当非 0 纹理单元存在未知的 2D 绑定（例如由 DSA 创建后未曾 glBindTexture）时，
     * 仅在渲染线程针对未知单元回读一次 GL_TEXTURE_BINDING_2D 并恢复 GL_TEXTURE0。
     * 调用前提：canUseInstancedShader() 为 true（当前活跃单元必为 GL_TEXTURE0）。
     */
    public void resolveUnknownTex2dBindingsIfNeeded(final int maxHardwareSlots) {
        final int limit = Math.min(MAX_TRACKED_TEX_UNITS, Math.max(1, maxHardwareSlots));
        boolean switchedUnit = false;
        try {
            for (int unit = 1; unit < limit; unit++) {
                if ((boundTex2dKnownMask & (1 << unit)) == 0) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                    switchedUnit = true;
                    final int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                    boundTex2d[unit] = binding;
                    boundTex2dKnownMask |= (1 << unit);
                    if (binding > 0) {
                        knownTex2dIds.set(binding);
                        knownNon2dTexIds.clear(binding);
                    }
                }
            }
        } finally {
            if (switchedUnit) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
        }
    }

    public int boundTex2d(final int unit) {
        return boundTex2d[unit];
    }

    public boolean isTex2dKnown(final int unit) {
        return unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && (boundTex2dKnownMask & (1 << unit)) != 0;
    }

    public int activeProgram() {
        return activeProgram;
    }

    public boolean isProgramBlocking() {
        return activeProgram != 0 || programUnknown;
    }

    public int programPipeline() {
        return programPipeline;
    }

    public int activeTextureUnit() {
        return activeTextureUnit;
    }

    public boolean isActiveTextureUnitBlocking() {
        return activeTextureUnitUnknown || activeTextureUnit != GL13.GL_TEXTURE0;
    }

    public int matrixMode() {
        return matrixMode;
    }

    public boolean isMatrixModeUnknown() {
        return matrixModeUnknown;
    }

    public boolean isTextureMatrixIdentity() {
        return textureMatrixIdentity;
    }

    public boolean isAlphaTestEnabled() {
        return alphaTestEnabled;
    }

    public boolean isFogEnabled() {
        return fogEnabled;
    }

    public boolean isTexEnvDefault() {
        return texEnvDefault;
    }

    public int boundVao() {
        return boundVao;
    }

    public int vao0ElementArrayBufferBinding() {
        return vao0ElementArrayBufferBinding;
    }

    public int displayListSideEffects(final int list) {
        final Integer recorded = displayLists.recordedEffects(list);
        return recorded != null ? recorded : 0;
    }

    public void onNewList(final int list, final int mode) {
        if (!displayLists.beginList(list, mode)) {
            return;
        }
        compilingListInitialMatrixMode = matrixMode;
        compilingListMatrixMode = matrixMode;
        compilingListInitialActiveTextureUnit = activeTextureUnit;
        compilingListActiveTextureUnit = activeTextureUnit;
        compilingListTexMatrixDepth = 0;
    }

    public void onEndList() {
        if (!displayLists.isCompiling()) {
            return;
        }
        int extra = 0;
        if (compilingListTexMatrixDepth != 0) {
            extra |= SIDE_TEX_MATRIX;
        }
        if (compilingListMatrixMode != compilingListInitialMatrixMode) {
            extra |= SIDE_MATRIX_MODE;
        }
        if (compilingListActiveTextureUnit != compilingListInitialActiveTextureUnit) {
            extra |= SIDE_ACTIVE_TEX_UNIT;
        }
        displayLists.finishList(extra, 0);
        resetCompileExtras();
    }

    public void onDeleteLists(final int list, final int range) {
        displayLists.deleteLists(list, range);
    }

    public void onListBase(final int base) {
        displayLists.setListBase(base);
    }

    public void onCallList(final int list) {
        final Integer recorded = displayLists.recordedEffects(list);
        if (recorded == null) {
            return;
        }
        final int effects = recorded;
        if (displayLists.isCompiling()) {
            mergeChildListSideEffects(effects);
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        applyDisplayListSideEffects(effects);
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

    private void mergeChildListSideEffects(final int childEffects) {
        if (childEffects == 0) {
            return;
        }
        if ((childEffects & SIDE_UNKNOWN) != 0) {
            displayLists.addImmediateSideEffect(SIDE_UNKNOWN);
        }
        if ((childEffects & SIDE_TEX_ENV) != 0) {
            displayLists.recordSideEffect(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
        }
        if ((childEffects & SIDE_TEX_MATRIX) != 0 && compilingListTexMatrixDepth == 0) {
            displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
        }
        if ((childEffects & SIDE_NON_ZERO_TEX_UNIT) != 0) {
            displayLists.recordSideEffect(SIDE_NON_ZERO_TEX_UNIT, GL11.GL_TEXTURE_BIT);
        }
        if ((childEffects & SIDE_ALPHA_TEST) != 0) {
            displayLists.recordSideEffect(SIDE_ALPHA_TEST, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_ALPHA_FUNC) != 0) {
            displayLists.recordSideEffect(SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_FOG) != 0) {
            displayLists.recordSideEffect(SIDE_FOG, GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT);
        }
        if ((childEffects & SIDE_PROGRAM) != 0) {
            displayLists.addImmediateSideEffect(SIDE_PROGRAM);
        }
        if ((childEffects & SIDE_MATRIX_MODE) != 0) {
            displayLists.recordSideEffect(SIDE_MATRIX_MODE, GL11.GL_TRANSFORM_BIT);
        }
        if ((childEffects & SIDE_ACTIVE_TEX_UNIT) != 0) {
            displayLists.recordSideEffect(SIDE_ACTIVE_TEX_UNIT, GL11.GL_TEXTURE_BIT);
        }
    }

    private void applyDisplayListSideEffects(final int effects) {
        if (effects == 0) {
            return;
        }
        if ((effects & SIDE_UNKNOWN) != 0) {
            onUnknownExternalState();
        }
        if ((effects & SIDE_TEX_ENV) != 0) {
            texEnvDefault = false;
        }
        if ((effects & SIDE_TEX_MATRIX) != 0) {
            textureMatrixIdentity = false;
        }
        if ((effects & SIDE_NON_ZERO_TEX_UNIT) != 0) {
            boundTex2dKnownMask &= 1;
        }
        if ((effects & SIDE_ALPHA_TEST) != 0) {
            alphaTestEnabled = true;
        }
        if ((effects & SIDE_ALPHA_FUNC) != 0) {
            alphaFuncUnknown = true;
        }
        if ((effects & SIDE_FOG) != 0) {
            fogEnabled = true;
        }
        if ((effects & SIDE_PROGRAM) != 0) {
            programUnknown = true;
        }
        if ((effects & SIDE_MATRIX_MODE) != 0) {
            matrixModeUnknown = true;
        }
        if ((effects & SIDE_ACTIVE_TEX_UNIT) != 0) {
            activeTextureUnitUnknown = true;
        }
    }

    private void resetCompileExtras() {
        compilingListInitialMatrixMode = GL11.GL_MODELVIEW;
        compilingListMatrixMode = GL11.GL_MODELVIEW;
        compilingListInitialActiveTextureUnit = GL13.GL_TEXTURE0;
        compilingListActiveTextureUnit = GL13.GL_TEXTURE0;
        compilingListTexMatrixDepth = 0;
    }

    public void onUseProgram(final int program) {
        if (displayLists.isCompiling()) {
            if (program != 0) {
                displayLists.addImmediateSideEffect(SIDE_PROGRAM);
            } else {
                displayLists.clearImmediateSideEffect(SIDE_PROGRAM);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        activeProgram = program;
        programUnknown = false;
    }

    public void onBindProgramPipeline(final int pipeline) {
        if (displayLists.isCompiling()) {
            if (pipeline != 0) {
                displayLists.addImmediateSideEffect(SIDE_PROGRAM);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        programPipeline = pipeline;
    }

    public void onActiveTexture(final int textureUnit) {
        if (displayLists.isCompiling()) {
            compilingListActiveTextureUnit = textureUnit;
            if (textureUnit != GL13.GL_TEXTURE0) {
                displayLists.recordSideEffect(SIDE_NON_ZERO_TEX_UNIT, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        activeTextureUnit = textureUnit;
        activeTextureUnitUnknown = false;
    }

    public void onMatrixMode(final int mode) {
        if (displayLists.isCompiling()) {
            compilingListMatrixMode = mode;
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        matrixMode = mode;
        matrixModeUnknown = false;
    }

    public void onMatrixLoadIdentity() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE && compilingListTexMatrixDepth == 0) {
                displayLists.clearImmediateSideEffect(SIDE_TEX_MATRIX);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (!matrixModeUnknown && matrixMode == GL11.GL_TEXTURE) {
            textureMatrixIdentity = true;
        }
    }

    public void onMatrixModified() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE && compilingListTexMatrixDepth == 0) {
                displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (matrixModeUnknown || matrixMode == GL11.GL_TEXTURE) {
            textureMatrixIdentity = false;
        }
    }

    public void onPushMatrix() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE) {
                compilingListTexMatrixDepth++;
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (matrixModeUnknown || matrixMode != GL11.GL_TEXTURE) {
            return;
        }
        if (textureMatrixDepth >= maxTexturePushes) {
            return;
        }
        if (textureMatrixIdentity) {
            textureMatrixStackMask |= (1L << textureMatrixDepth);
        } else {
            textureMatrixStackMask &= ~(1L << textureMatrixDepth);
        }
        textureMatrixDepth++;
    }

    public void onPopMatrix() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE) {
                if (compilingListTexMatrixDepth > 0) {
                    compilingListTexMatrixDepth--;
                } else {
                    displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (matrixModeUnknown || matrixMode != GL11.GL_TEXTURE) {
            return;
        }
        if (textureMatrixDepth <= 0) {
            return;
        }
        textureMatrixDepth--;
        textureMatrixIdentity = (textureMatrixStackMask & (1L << textureMatrixDepth)) != 0L;
    }

    public void onEnable(final int cap) {
        if (displayLists.isCompiling()) {
            if (cap == GL11.GL_ALPHA_TEST) {
                displayLists.recordSideEffect(SIDE_ALPHA_TEST, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_FOG) {
                displayLists.recordSideEffect(SIDE_FOG, GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_ALPHA_TEST) {
            alphaTestEnabled = true;
        } else if (cap == GL11.GL_FOG) {
            fogEnabled = true;
        }
    }

    public void onDisable(final int cap) {
        if (displayLists.isCompiling()) {
            if (cap == GL11.GL_ALPHA_TEST) {
                displayLists.clearSideEffectIfUncovered(SIDE_ALPHA_TEST,
                        GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_FOG) {
                displayLists.clearSideEffectIfUncovered(SIDE_FOG, GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_ALPHA_TEST) {
            alphaTestEnabled = false;
        } else if (cap == GL11.GL_FOG) {
            fogEnabled = false;
        }
    }

    public void onAlphaFunc(final int func, final float ref) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        alphaFunc = func;
        alphaRef = ref;
        alphaFuncUnknown = false;
    }

    public void onTexEnv(final int target, final int pname, final int param) {
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_ENV) {
                if (pname == GL11.GL_TEXTURE_ENV_MODE && param == GL11.GL_MODULATE) {
                    displayLists.clearSideEffectIfUncovered(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
                } else {
                    displayLists.recordSideEffect(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (target != GL11.GL_TEXTURE_ENV) {
            return;
        }
        if (pname == GL11.GL_TEXTURE_ENV_MODE) {
            texEnvDefault = (param == GL11.GL_MODULATE);
        } else {
            texEnvDefault = false;
        }
    }

    public void onTexEnvBuffer(final int target, final int pname) {
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_ENV) {
                displayLists.recordSideEffect(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (target == GL11.GL_TEXTURE_ENV) {
            texEnvDefault = false;
        }
    }

    public void onBindVertexArray(final int vao) {
        boundVao = vao;
    }

    public void onDeleteVertexArray(final int vao) {
        if (vao != 0 && boundVao == vao) {
            boundVao = 0;
        }
    }

    /** GL_ELEMENT_ARRAY_BUFFER 属于 VAO 状态，仅在默认 VAO 0 时更新其绑定簿记。 */
    public void onBindElementArrayBuffer(final int buffer) {
        if (boundVao == 0) {
            vao0ElementArrayBufferBinding = buffer;
        }
    }

    public void onDeleteBuffer(final int buffer) {
        if (buffer != 0 && vao0ElementArrayBufferBinding == buffer) {
            vao0ElementArrayBufferBinding = 0;
        }
    }

    public void onCreateTexture(final int target, final int texture) {
        if (texture <= 0) {
            return;
        }
        if (target == GL11.GL_TEXTURE_2D) {
            knownTex2dIds.set(texture);
            knownNon2dTexIds.clear(texture);
        } else {
            knownTex2dIds.clear(texture);
            knownNon2dTexIds.set(texture);
        }
    }

    public void onBindTexture(final int target, final int texture) {
        if (texture < 0) {
            return;
        }
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_2D && compilingListActiveTextureUnit != GL13.GL_TEXTURE0) {
                displayLists.recordSideEffect(SIDE_NON_ZERO_TEX_UNIT, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (texture > 0) {
            if (target == GL11.GL_TEXTURE_2D) {
                knownTex2dIds.set(texture);
                knownNon2dTexIds.clear(texture);
            } else {
                knownTex2dIds.clear(texture);
                knownNon2dTexIds.set(texture);
            }
        }
        if (target != GL11.GL_TEXTURE_2D) {
            return;
        }
        if (activeTextureUnitUnknown) {
            boundTex2dKnownMask &= 1;
            return;
        }
        final int unit = activeTextureUnit - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            boundTex2d[unit] = texture;
            boundTex2dKnownMask |= (1 << unit);
        }
    }

    public void onBindTextureUnit(final int unit, final int texture) {
        if (texture < 0) {
            return;
        }
        if (displayLists.isCompiling()) {
            if (unit > 0 && unit < MAX_TRACKED_TEX_UNITS) {
                displayLists.recordSideEffect(SIDE_NON_ZERO_TEX_UNIT, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            return;
        }
        if (texture == 0) {
            boundTex2d[unit] = 0;
            boundTex2dKnownMask |= (1 << unit);
        } else if (texture > 0 && knownTex2dIds.get(texture)) {
            boundTex2d[unit] = texture;
            boundTex2dKnownMask |= (1 << unit);
        } else if (texture > 0 && knownNon2dTexIds.get(texture)) {
            // 已知非 2D 纹理（如 TEXTURE_BUFFER / TEXTURE_3D）不改变该单元的 TEXTURE_2D 绑定。
        } else {
            boundTex2dKnownMask &= ~(1 << unit);
        }
    }

    public void onBindTextures(final int first, final int count, final IntBuffer textures) {
        final int base = textures != null ? textures.position() : 0;
        final int limit = textures != null ? textures.limit() : 0;
        for (int i = 0; i < count; i++) {
            final int unit = first + i;
            if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
                continue;
            }
            final int tex = (textures != null && base + i < limit) ? textures.get(base + i) : 0;
            onBindTextureUnit(unit, tex);
        }
    }

    public void onDeleteTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        knownTex2dIds.clear(texture);
        knownNon2dTexIds.clear(texture);
        for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
            if ((boundTex2dKnownMask & (1 << unit)) != 0 && boundTex2d[unit] == texture) {
                boundTex2d[unit] = 0;
            }
        }
    }

    public void onPushAttrib(final int mask) {
        if (displayLists.isCompiling()) {
            final int slot = displayLists.pushAttrib(mask, 0);
            if (slot >= 0) {
                compilingListAttribActiveTexUnit[slot] = compilingListActiveTextureUnit;
                compilingListAttribMatrixMode[slot] = compilingListMatrixMode;
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth >= maxAttribStackDepth) {
            return;
        }
        attribMasks[attribDepth] = mask;
        attribAlphaTest[attribDepth] = alphaTestEnabled;
        attribAlphaFunc[attribDepth] = alphaFunc;
        attribAlphaRef[attribDepth] = alphaRef;
        attribAlphaFuncUnknown[attribDepth] = alphaFuncUnknown;
        attribFog[attribDepth] = fogEnabled;
        attribMatrixMode[attribDepth] = matrixMode;
        attribMatrixModeUnknown[attribDepth] = matrixModeUnknown;
        attribTexEnvDefault[attribDepth] = texEnvDefault;
        attribActiveTextureUnit[attribDepth] = activeTextureUnit;
        attribActiveTextureUnitUnknown[attribDepth] = activeTextureUnitUnknown;
        attribListBase[attribDepth] = displayLists.listBase();
        System.arraycopy(boundTex2d, 0, attribBoundTex2d[attribDepth], 0, MAX_TRACKED_TEX_UNITS);
        attribBoundTex2dKnownMask[attribDepth] = boundTex2dKnownMask;
        attribDepth++;
    }

    public void onPopAttrib() {
        if (displayLists.isCompiling()) {
            final int slot = displayLists.popAttrib(SIDE_UNKNOWN);
            if (slot >= 0) {
                final int poppedMask = displayLists.attribMaskAt(slot);
                if ((poppedMask & GL11.GL_TEXTURE_BIT) != 0) {
                    compilingListActiveTextureUnit = compilingListAttribActiveTexUnit[slot];
                }
                if ((poppedMask & GL11.GL_TRANSFORM_BIT) != 0) {
                    compilingListMatrixMode = compilingListAttribMatrixMode[slot];
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (attribDepth <= 0) {
            return;
        }
        final int idx = --attribDepth;
        final int mask = attribMasks[idx];
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT)) != 0) {
            alphaTestEnabled = attribAlphaTest[idx];
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            alphaFunc = attribAlphaFunc[idx];
            alphaRef = attribAlphaRef[idx];
            alphaFuncUnknown = attribAlphaFuncUnknown[idx];
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT)) != 0) {
            fogEnabled = attribFog[idx];
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            matrixMode = attribMatrixMode[idx];
            matrixModeUnknown = attribMatrixModeUnknown[idx];
        }
        if ((mask & GL11.GL_LIST_BIT) != 0) {
            displayLists.restoreListBase(attribListBase[idx]);
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            texEnvDefault = attribTexEnvDefault[idx];
            activeTextureUnit = attribActiveTextureUnit[idx];
            activeTextureUnitUnknown = attribActiveTextureUnitUnknown[idx];
            System.arraycopy(attribBoundTex2d[idx], 0, boundTex2d, 0, MAX_TRACKED_TEX_UNITS);
            boundTex2dKnownMask = attribBoundTex2dKnownMask[idx];
        }
    }

    public void onUnknownExternalState() {
        programUnknown = true;
        activeTextureUnitUnknown = true;
        matrixModeUnknown = true;
        alphaFuncUnknown = true;
        texEnvDefault = false;
        textureMatrixIdentity = false;
        boundTex2dKnownMask &= 1;
    }

    public void onContextRecreated() {
        activeProgram = 0;
        programUnknown = false;
        programPipeline = 0;
        activeTextureUnit = GL13.GL_TEXTURE0;
        activeTextureUnitUnknown = false;
        matrixMode = GL11.GL_MODELVIEW;
        matrixModeUnknown = false;
        textureMatrixIdentity = true;
        textureMatrixStackMask = 0L;
        textureMatrixDepth = 0;
        maxTexturePushes = DEFAULT_MAX_TEXTURE_STACK_DEPTH - 1;
        alphaTestEnabled = false;
        alphaFunc = GL11.GL_ALWAYS;
        alphaRef = 0.0f;
        alphaFuncUnknown = false;
        fogEnabled = false;
        texEnvDefault = true;
        boundVao = 0;
        vao0ElementArrayBufferBinding = 0;
        Arrays.fill(boundTex2d, 0);
        boundTex2dKnownMask = ALL_UNITS_KNOWN_MASK;
        knownTex2dIds.clear();
        knownNon2dTexIds.clear();
        attribDepth = 0;
        maxAttribStackDepth = DEFAULT_MAX_ATTRIB_STACK;
        displayLists.reset(DEFAULT_MAX_ATTRIB_STACK);
        resetCompileExtras();
    }
}
