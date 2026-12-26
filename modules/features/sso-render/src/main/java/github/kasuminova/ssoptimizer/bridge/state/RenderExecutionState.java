package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.flare2d.state.GlStateTracker;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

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
    public static final int SIDE_BLEND_ENABLE = 1 << 10;
    public static final int SIDE_BLEND_FUNC = 1 << 11;
    public static final int SIDE_BLEND_EQUATION = 1 << 12;
    public static final int SIDE_STENCIL_ENABLE = 1 << 13;
    public static final int SIDE_COLOR_MASK = 1 << 14;
    public static final int SIDE_TEX2D_ENABLE = 1 << 15;

    private final GlStateTracker syncedTracker;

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
    private boolean alphaTestEnableUnknown;
    private int alphaFunc = GL11.GL_ALWAYS;
    private float alphaRef;
    private boolean alphaFuncUnknown;
    private boolean blendEnabled;
    private boolean blendEnableUnknown;
    private int blendSrcRgb = GL11.GL_ONE;
    private int blendDstRgb = GL11.GL_ZERO;
    private int blendSrcAlpha = GL11.GL_ONE;
    private int blendDstAlpha = GL11.GL_ZERO;
    private boolean blendFuncUnknown;
    private int blendEqRgb = GL14.GL_FUNC_ADD;
    private int blendEqAlpha = GL14.GL_FUNC_ADD;
    private boolean blendEquationUnknown;
    private boolean stencilEnabled;
    private boolean stencilEnableUnknown;
    private boolean colorMaskRed = true;
    private boolean colorMaskGreen = true;
    private boolean colorMaskBlue = true;
    private boolean colorMaskAlpha = true;
    private boolean colorMaskUnknown;
    private boolean fogEnabled;
    private boolean texEnvDefault = true;
    private int boundVao;
    private int vao0ElementArrayBufferBinding;
    private int drawFramebufferBinding;
    private boolean drawFramebufferUnknown;
    private int readFramebufferBinding;
    private boolean readFramebufferUnknown;
    private int uniformBufferBinding;
    private boolean uniformBufferUnknown;
    private int shaderStorageBufferBinding;
    private boolean shaderStorageBufferUnknown;
    private final int[] boundTex2d = new int[MAX_TRACKED_TEX_UNITS];
    private int boundTex2dKnownMask = ALL_UNITS_KNOWN_MASK;
    private int tex2dEnabledMask;
    private int tex2dEnableKnownMask = ALL_UNITS_KNOWN_MASK;
    private final BitSet knownTex2dIds = new BitSet();
    private final BitSet knownNon2dTexIds = new BitSet();

    private final int[] attribMasks = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaTest = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaTestUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribAlphaFunc = new int[MAX_ATTRIB_STACK];
    private final float[] attribAlphaRef = new float[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaFuncUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendEnabled = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendEnableUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribBlendSrcRgb = new int[MAX_ATTRIB_STACK];
    private final int[] attribBlendDstRgb = new int[MAX_ATTRIB_STACK];
    private final int[] attribBlendSrcAlpha = new int[MAX_ATTRIB_STACK];
    private final int[] attribBlendDstAlpha = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendFuncUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribBlendEqRgb = new int[MAX_ATTRIB_STACK];
    private final int[] attribBlendEqAlpha = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendEquationUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribStencilEnabled = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribStencilEnableUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskRed = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskGreen = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskBlue = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskAlpha = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribFog = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribMatrixMode = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribMatrixModeUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribTexEnvDefault = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribActiveTextureUnit = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribActiveTextureUnitUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[] attribListBase = new int[MAX_ATTRIB_STACK];
    private final int[][] attribBoundTex2d = new int[MAX_ATTRIB_STACK][MAX_TRACKED_TEX_UNITS];
    private final int[] attribBoundTex2dKnownMask = new int[MAX_ATTRIB_STACK];
    private final int[] attribTex2dEnabledMask = new int[MAX_ATTRIB_STACK];
    private final int[] attribTex2dEnableKnownMask = new int[MAX_ATTRIB_STACK];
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

    public RenderExecutionState() {
        this(null);
    }

    public RenderExecutionState(final GlStateTracker syncedTracker) {
        this.syncedTracker = syncedTracker;
    }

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
                    if (syncedTracker != null) {
                        syncedTracker.onLegacyBindTexture2dUnit(unit, binding);
                    }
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

    public boolean isTex2dEnabled(final int unit) {
        return unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && (tex2dEnabledMask & (1 << unit)) != 0;
    }

    public boolean isTex2dEnableKnown(final int unit) {
        return unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && (tex2dEnableKnownMask & (1 << unit)) != 0;
    }

    /** 显式校准指定纹理单元的 GL_TEXTURE_2D 启用态，并同步至关联的状态跟踪器。 */
    public void onTexture2dEnabledUnit(final int unit, final boolean enabled) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            return;
        }
        final int bit = 1 << unit;
        if (enabled) {
            tex2dEnabledMask |= bit;
        } else {
            tex2dEnabledMask &= ~bit;
        }
        tex2dEnableKnownMask |= bit;
        if (syncedTracker != null) {
            syncedTracker.onLegacyTexture2dEnabled(unit, enabled);
        }
    }

    /** 显式校准指定纹理单元的 GL_TEXTURE_2D 绑定，并同步至关联的状态跟踪器。 */
    public void onTexture2dBoundUnit(final int unit, final int texture) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS || texture < 0) {
            return;
        }
        boundTex2d[unit] = texture;
        boundTex2dKnownMask |= (1 << unit);
        if (texture > 0) {
            knownTex2dIds.set(texture);
            knownNon2dTexIds.clear(texture);
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyBindTexture2dUnit(unit, texture);
        }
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

    public int drawFramebufferBinding() {
        return drawFramebufferBinding;
    }

    public boolean isDrawFramebufferKnown() {
        return !drawFramebufferUnknown;
    }

    public int readFramebufferBinding() {
        return readFramebufferBinding;
    }

    public boolean isReadFramebufferKnown() {
        return !readFramebufferUnknown;
    }

    public int uniformBufferBinding() {
        return uniformBufferBinding;
    }

    public boolean isUniformBufferKnown() {
        return !uniformBufferUnknown;
    }

    public int shaderStorageBufferBinding() {
        return shaderStorageBufferBinding;
    }

    public boolean isShaderStorageBufferKnown() {
        return !shaderStorageBufferUnknown;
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
        if ((childEffects & SIDE_BLEND_ENABLE) != 0) {
            displayLists.recordSideEffect(SIDE_BLEND_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_BLEND_FUNC) != 0) {
            displayLists.recordSideEffect(SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_BLEND_EQUATION) != 0) {
            displayLists.recordSideEffect(SIDE_BLEND_EQUATION, GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_STENCIL_ENABLE) != 0) {
            displayLists.recordSideEffect(SIDE_STENCIL_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
        }
        if ((childEffects & SIDE_COLOR_MASK) != 0) {
            displayLists.recordSideEffect(SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_TEX2D_ENABLE) != 0) {
            displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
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
            if (syncedTracker != null) {
                syncedTracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
            }
        }
        if ((effects & SIDE_TEX_MATRIX) != 0) {
            textureMatrixIdentity = false;
        }
        if ((effects & SIDE_NON_ZERO_TEX_UNIT) != 0) {
            boundTex2dKnownMask &= 1;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyNonZeroTexture2dUnits();
            }
        }
        if ((effects & SIDE_ALPHA_TEST) != 0) {
            alphaTestEnabled = true;
            alphaTestEnableUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyCapability(GL11.GL_ALPHA_TEST);
            }
        }
        if ((effects & SIDE_ALPHA_FUNC) != 0) {
            alphaFuncUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyAlphaFunc();
            }
        }
        if ((effects & SIDE_FOG) != 0) {
            fogEnabled = true;
            if (syncedTracker != null) {
                syncedTracker.onLegacyEnable(GL11.GL_FOG);
            }
        }
        if ((effects & SIDE_PROGRAM) != 0) {
            programUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyProgram();
            }
        }
        if ((effects & SIDE_MATRIX_MODE) != 0) {
            matrixModeUnknown = true;
        }
        if ((effects & SIDE_ACTIVE_TEX_UNIT) != 0) {
            activeTextureUnitUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyActiveTextureUnit();
            }
        }
        if ((effects & SIDE_BLEND_ENABLE) != 0) {
            blendEnableUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyCapability(GL11.GL_BLEND);
            }
        }
        if ((effects & SIDE_BLEND_FUNC) != 0) {
            blendFuncUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyBlendFunc();
            }
        }
        if ((effects & SIDE_BLEND_EQUATION) != 0) {
            blendEquationUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyBlendEquation();
            }
        }
        if ((effects & SIDE_STENCIL_ENABLE) != 0) {
            stencilEnableUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyCapability(GL11.GL_STENCIL_TEST);
            }
        }
        if ((effects & SIDE_COLOR_MASK) != 0) {
            colorMaskUnknown = true;
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyColorMask();
            }
        }
        if ((effects & SIDE_TEX2D_ENABLE) != 0) {
            tex2dEnableKnownMask = 0;
            if (syncedTracker != null) {
                for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                    syncedTracker.invalidateLegacyTexture2dEnable(unit);
                }
            }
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
        if (syncedTracker != null) {
            syncedTracker.onLegacyUseProgram(program);
        }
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
        if (syncedTracker != null) {
            syncedTracker.onLegacyActiveTexture(textureUnit);
        }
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
        if (syncedTracker != null) {
            syncedTracker.onLegacyMatrixMode(mode);
        }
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
            } else if (cap == GL11.GL_BLEND) {
                displayLists.recordSideEffect(SIDE_BLEND_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_STENCIL_TEST) {
                displayLists.recordSideEffect(SIDE_STENCIL_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
            } else if (cap == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_ALPHA_TEST) {
            alphaTestEnabled = true;
            alphaTestEnableUnknown = false;
        } else if (cap == GL11.GL_FOG) {
            fogEnabled = true;
        } else if (cap == GL11.GL_BLEND) {
            blendEnabled = true;
            blendEnableUnknown = false;
        } else if (cap == GL11.GL_STENCIL_TEST) {
            stencilEnabled = true;
            stencilEnableUnknown = false;
        } else if (cap == GL11.GL_TEXTURE_2D) {
            if (activeTextureUnitUnknown) {
                tex2dEnableKnownMask = 0;
            } else {
                final int unit = activeTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    final int bit = 1 << unit;
                    tex2dEnabledMask |= bit;
                    tex2dEnableKnownMask |= bit;
                }
            }
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyEnable(cap);
        }
    }

    public void onDisable(final int cap) {
        if (displayLists.isCompiling()) {
            if (cap == GL11.GL_ALPHA_TEST) {
                displayLists.clearSideEffectIfUncovered(SIDE_ALPHA_TEST,
                        GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_FOG) {
                displayLists.clearSideEffectIfUncovered(SIDE_FOG, GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT);
            } else if (cap == GL11.GL_BLEND) {
                displayLists.recordSideEffect(SIDE_BLEND_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_STENCIL_TEST) {
                displayLists.recordSideEffect(SIDE_STENCIL_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
            } else if (cap == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_ALPHA_TEST) {
            alphaTestEnabled = false;
            alphaTestEnableUnknown = false;
        } else if (cap == GL11.GL_FOG) {
            fogEnabled = false;
        } else if (cap == GL11.GL_BLEND) {
            blendEnabled = false;
            blendEnableUnknown = false;
        } else if (cap == GL11.GL_STENCIL_TEST) {
            stencilEnabled = false;
            stencilEnableUnknown = false;
        } else if (cap == GL11.GL_TEXTURE_2D) {
            if (activeTextureUnitUnknown) {
                tex2dEnableKnownMask = 0;
            } else {
                final int unit = activeTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    final int bit = 1 << unit;
                    tex2dEnabledMask &= ~bit;
                    tex2dEnableKnownMask |= bit;
                }
            }
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyDisable(cap);
        }
    }

    public void onCapUnknown(final int cap) {
        if (displayLists.isCompiling()) {
            if (cap == GL11.GL_BLEND) {
                displayLists.recordSideEffect(SIDE_BLEND_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_ALPHA_TEST) {
                displayLists.recordSideEffect(SIDE_ALPHA_TEST, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_STENCIL_TEST) {
                displayLists.recordSideEffect(SIDE_STENCIL_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
            } else if (cap == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (cap == GL11.GL_BLEND) {
            blendEnableUnknown = true;
        } else if (cap == GL11.GL_ALPHA_TEST) {
            alphaTestEnableUnknown = true;
        } else if (cap == GL11.GL_STENCIL_TEST) {
            stencilEnableUnknown = true;
        } else if (cap == GL11.GL_TEXTURE_2D) {
            if (activeTextureUnitUnknown) {
                tex2dEnableKnownMask = 0;
            } else {
                final int unit = activeTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    tex2dEnableKnownMask &= ~(1 << unit);
                }
            }
        }
        if (syncedTracker != null) {
            syncedTracker.invalidateLegacyCapability(cap);
        }
    }

    public void onBlendFunc(final int sfactor, final int dfactor) {
        onBlendFuncSeparate(sfactor, dfactor, sfactor, dfactor);
    }

    public void onBlendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendSrcRgb = srcRgb;
        blendDstRgb = dstRgb;
        blendSrcAlpha = srcAlpha;
        blendDstAlpha = dstAlpha;
        blendFuncUnknown = false;
        if (syncedTracker != null) {
            syncedTracker.onLegacyBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    public void onBlendFuncUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendFuncUnknown = true;
        if (syncedTracker != null) {
            syncedTracker.invalidateLegacyBlendFunc();
        }
    }

    public void onBlendEquation(final int mode) {
        onBlendEquationSeparate(mode, mode);
    }

    public void onBlendEquationSeparate(final int modeRgb, final int modeAlpha) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_EQUATION, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEqRgb = modeRgb;
        blendEqAlpha = modeAlpha;
        blendEquationUnknown = false;
        if (syncedTracker != null) {
            syncedTracker.onLegacyBlendEquationSeparate(modeRgb, modeAlpha);
        }
    }

    public void onBlendEquationUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_EQUATION, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        blendEquationUnknown = true;
        if (syncedTracker != null) {
            syncedTracker.invalidateLegacyBlendEquation();
        }
    }

    public void onColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        colorMaskRed = red;
        colorMaskGreen = green;
        colorMaskBlue = blue;
        colorMaskAlpha = alpha;
        colorMaskUnknown = false;
        if (syncedTracker != null) {
            syncedTracker.onLegacyColorMask(red, green, blue, alpha);
        }
    }

    public void onColorMaskUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        colorMaskUnknown = true;
        if (syncedTracker != null) {
            syncedTracker.invalidateLegacyColorMask();
        }
    }

    public void onAlphaFunc(final int func, final float ref) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        alphaFunc = func;
        alphaRef = ref;
        alphaFuncUnknown = false;
        if (syncedTracker != null) {
            syncedTracker.onLegacyAlphaFunc(func, ref);
        }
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
        if (syncedTracker != null) {
            syncedTracker.onLegacyTexEnv(target, pname, param);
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
            if (syncedTracker != null) {
                syncedTracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
            }
        }
    }

    public void onBindVertexArray(final int vao) {
        boundVao = vao;
        if (syncedTracker != null) {
            syncedTracker.onLegacyBindVao(vao);
        }
    }

    public void onDeleteVertexArray(final int vao) {
        if (vao != 0 && boundVao == vao) {
            boundVao = 0;
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyDeleteVao(vao);
        }
    }

    /** GL_ELEMENT_ARRAY_BUFFER 属于 VAO 状态，仅在默认 VAO 0 时更新其绑定簿记。 */
    public void onBindElementArrayBuffer(final int buffer) {
        if (boundVao == 0) {
            vao0ElementArrayBufferBinding = buffer;
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, buffer);
        }
    }

    public void onBindFramebuffer(final int target, final int framebuffer) {
        if (target == GL30.GL_FRAMEBUFFER) {
            drawFramebufferBinding = framebuffer;
            drawFramebufferUnknown = false;
            readFramebufferBinding = framebuffer;
            readFramebufferUnknown = false;
        } else if (target == GL30.GL_DRAW_FRAMEBUFFER) {
            drawFramebufferBinding = framebuffer;
            drawFramebufferUnknown = false;
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            readFramebufferBinding = framebuffer;
            readFramebufferUnknown = false;
        } else {
            return;
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyBindFramebuffer(target, framebuffer);
        }
    }

    public void onDeleteFramebuffer(final int framebuffer) {
        if (framebuffer == 0) {
            return;
        }
        if (!drawFramebufferUnknown && drawFramebufferBinding == framebuffer) {
            drawFramebufferBinding = 0;
        }
        if (!readFramebufferUnknown && readFramebufferBinding == framebuffer) {
            readFramebufferBinding = 0;
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyDeleteFramebuffer(framebuffer);
        }
    }

    public void onBindGenericBuffer(final int target, final int buffer) {
        if (target == GL31.GL_UNIFORM_BUFFER) {
            uniformBufferBinding = buffer;
            uniformBufferUnknown = false;
        } else if (target == GL43.GL_SHADER_STORAGE_BUFFER) {
            shaderStorageBufferBinding = buffer;
            shaderStorageBufferUnknown = false;
        } else {
            return;
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyBindBuffer(target, buffer);
        }
    }

    public void onDeleteBuffer(final int buffer) {
        if (buffer != 0) {
            if (vao0ElementArrayBufferBinding == buffer) {
                vao0ElementArrayBufferBinding = 0;
            }
            if (!uniformBufferUnknown && uniformBufferBinding == buffer) {
                uniformBufferBinding = 0;
            }
            if (!shaderStorageBufferUnknown && shaderStorageBufferBinding == buffer) {
                shaderStorageBufferBinding = 0;
            }
        }
        if (syncedTracker != null) {
            syncedTracker.onLegacyDeleteBuffer(buffer);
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
            if (syncedTracker != null) {
                syncedTracker.onLegacyBindTexture2d(texture);
            }
            return;
        }
        final int unit = activeTextureUnit - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            boundTex2d[unit] = texture;
            boundTex2dKnownMask |= (1 << unit);
            if (syncedTracker != null) {
                syncedTracker.onLegacyBindTexture2dUnit(unit, texture);
            }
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
            if (syncedTracker != null) {
                syncedTracker.onLegacyBindTexture2dUnit(unit, 0);
            }
        } else if (texture > 0 && knownTex2dIds.get(texture)) {
            boundTex2d[unit] = texture;
            boundTex2dKnownMask |= (1 << unit);
            if (syncedTracker != null) {
                syncedTracker.onLegacyBindTexture2dUnit(unit, texture);
            }
        } else if (texture > 0 && knownNon2dTexIds.get(texture)) {
            // 已知非 2D 纹理（如 TEXTURE_BUFFER / TEXTURE_3D）不改变该单元的 TEXTURE_2D 绑定。
        } else {
            boundTex2dKnownMask &= ~(1 << unit);
            if (syncedTracker != null) {
                syncedTracker.invalidateLegacyTexture2dUnit(unit);
            }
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
        if (syncedTracker != null) {
            syncedTracker.onLegacyDeleteTexture2d(texture);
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
        attribAlphaTestUnknown[attribDepth] = alphaTestEnableUnknown;
        attribAlphaFunc[attribDepth] = alphaFunc;
        attribAlphaRef[attribDepth] = alphaRef;
        attribAlphaFuncUnknown[attribDepth] = alphaFuncUnknown;
        attribBlendEnabled[attribDepth] = blendEnabled;
        attribBlendEnableUnknown[attribDepth] = blendEnableUnknown;
        attribBlendSrcRgb[attribDepth] = blendSrcRgb;
        attribBlendDstRgb[attribDepth] = blendDstRgb;
        attribBlendSrcAlpha[attribDepth] = blendSrcAlpha;
        attribBlendDstAlpha[attribDepth] = blendDstAlpha;
        attribBlendFuncUnknown[attribDepth] = blendFuncUnknown;
        attribBlendEqRgb[attribDepth] = blendEqRgb;
        attribBlendEqAlpha[attribDepth] = blendEqAlpha;
        attribBlendEquationUnknown[attribDepth] = blendEquationUnknown;
        attribStencilEnabled[attribDepth] = stencilEnabled;
        attribStencilEnableUnknown[attribDepth] = stencilEnableUnknown;
        attribColorMaskRed[attribDepth] = colorMaskRed;
        attribColorMaskGreen[attribDepth] = colorMaskGreen;
        attribColorMaskBlue[attribDepth] = colorMaskBlue;
        attribColorMaskAlpha[attribDepth] = colorMaskAlpha;
        attribColorMaskUnknown[attribDepth] = colorMaskUnknown;
        attribFog[attribDepth] = fogEnabled;
        attribMatrixMode[attribDepth] = matrixMode;
        attribMatrixModeUnknown[attribDepth] = matrixModeUnknown;
        attribTexEnvDefault[attribDepth] = texEnvDefault;
        attribActiveTextureUnit[attribDepth] = activeTextureUnit;
        attribActiveTextureUnitUnknown[attribDepth] = activeTextureUnitUnknown;
        attribListBase[attribDepth] = displayLists.listBase();
        System.arraycopy(boundTex2d, 0, attribBoundTex2d[attribDepth], 0, MAX_TRACKED_TEX_UNITS);
        attribBoundTex2dKnownMask[attribDepth] = boundTex2dKnownMask;
        attribTex2dEnabledMask[attribDepth] = tex2dEnabledMask;
        attribTex2dEnableKnownMask[attribDepth] = tex2dEnableKnownMask;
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
            alphaTestEnableUnknown = attribAlphaTestUnknown[idx];
            blendEnabled = attribBlendEnabled[idx];
            blendEnableUnknown = attribBlendEnableUnknown[idx];
            if (syncedTracker != null) {
                if (alphaTestEnableUnknown) {
                    syncedTracker.invalidateLegacyCapability(GL11.GL_ALPHA_TEST);
                } else if (alphaTestEnabled) {
                    syncedTracker.onLegacyEnable(GL11.GL_ALPHA_TEST);
                } else {
                    syncedTracker.onLegacyDisable(GL11.GL_ALPHA_TEST);
                }
                if (blendEnableUnknown) {
                    syncedTracker.invalidateLegacyCapability(GL11.GL_BLEND);
                } else if (blendEnabled) {
                    syncedTracker.onLegacyEnable(GL11.GL_BLEND);
                } else {
                    syncedTracker.onLegacyDisable(GL11.GL_BLEND);
                }
            }
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            alphaFunc = attribAlphaFunc[idx];
            alphaRef = attribAlphaRef[idx];
            alphaFuncUnknown = attribAlphaFuncUnknown[idx];
            blendSrcRgb = attribBlendSrcRgb[idx];
            blendDstRgb = attribBlendDstRgb[idx];
            blendSrcAlpha = attribBlendSrcAlpha[idx];
            blendDstAlpha = attribBlendDstAlpha[idx];
            blendFuncUnknown = attribBlendFuncUnknown[idx];
            blendEqRgb = attribBlendEqRgb[idx];
            blendEqAlpha = attribBlendEqAlpha[idx];
            blendEquationUnknown = attribBlendEquationUnknown[idx];
            colorMaskRed = attribColorMaskRed[idx];
            colorMaskGreen = attribColorMaskGreen[idx];
            colorMaskBlue = attribColorMaskBlue[idx];
            colorMaskAlpha = attribColorMaskAlpha[idx];
            colorMaskUnknown = attribColorMaskUnknown[idx];
            if (syncedTracker != null) {
                if (alphaFuncUnknown) {
                    syncedTracker.invalidateLegacyAlphaFunc();
                } else {
                    syncedTracker.onLegacyAlphaFunc(alphaFunc, alphaRef);
                }
                if (blendFuncUnknown) {
                    syncedTracker.invalidateLegacyBlendFunc();
                } else {
                    syncedTracker.onLegacyBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
                }
                if (blendEquationUnknown) {
                    syncedTracker.invalidateLegacyBlendEquation();
                } else {
                    syncedTracker.onLegacyBlendEquationSeparate(blendEqRgb, blendEqAlpha);
                }
                if (colorMaskUnknown) {
                    syncedTracker.invalidateLegacyColorMask();
                } else {
                    syncedTracker.onLegacyColorMask(colorMaskRed, colorMaskGreen, colorMaskBlue, colorMaskAlpha);
                }
            }
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT)) != 0) {
            stencilEnabled = attribStencilEnabled[idx];
            stencilEnableUnknown = attribStencilEnableUnknown[idx];
            if (syncedTracker != null) {
                if (stencilEnableUnknown) {
                    syncedTracker.invalidateLegacyCapability(GL11.GL_STENCIL_TEST);
                } else if (stencilEnabled) {
                    syncedTracker.onLegacyEnable(GL11.GL_STENCIL_TEST);
                } else {
                    syncedTracker.onLegacyDisable(GL11.GL_STENCIL_TEST);
                }
            }
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT)) != 0) {
            fogEnabled = attribFog[idx];
            if (syncedTracker != null) {
                if (fogEnabled) {
                    syncedTracker.onLegacyEnable(GL11.GL_FOG);
                } else {
                    syncedTracker.onLegacyDisable(GL11.GL_FOG);
                }
            }
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            matrixMode = attribMatrixMode[idx];
            matrixModeUnknown = attribMatrixModeUnknown[idx];
            if (syncedTracker != null) {
                syncedTracker.onLegacyMatrixMode(matrixMode);
            }
        }
        if ((mask & GL11.GL_LIST_BIT) != 0) {
            displayLists.restoreListBase(attribListBase[idx]);
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT)) != 0) {
            tex2dEnabledMask = attribTex2dEnabledMask[idx];
            tex2dEnableKnownMask = attribTex2dEnableKnownMask[idx];
            if (syncedTracker != null) {
                for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                    final int bit = 1 << unit;
                    if ((tex2dEnableKnownMask & bit) != 0) {
                        syncedTracker.onLegacyTexture2dEnabled(unit, (tex2dEnabledMask & bit) != 0);
                    } else {
                        syncedTracker.invalidateLegacyTexture2dEnable(unit);
                    }
                }
            }
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            texEnvDefault = attribTexEnvDefault[idx];
            activeTextureUnit = attribActiveTextureUnit[idx];
            activeTextureUnitUnknown = attribActiveTextureUnitUnknown[idx];
            System.arraycopy(attribBoundTex2d[idx], 0, boundTex2d, 0, MAX_TRACKED_TEX_UNITS);
            boundTex2dKnownMask = attribBoundTex2dKnownMask[idx];
            if (syncedTracker != null) {
                syncedTracker.onLegacyTexEnv(
                        GL11.GL_TEXTURE_ENV,
                        GL11.GL_TEXTURE_ENV_MODE,
                        texEnvDefault ? GL11.GL_MODULATE : GL11.GL_REPLACE);
                if (activeTextureUnitUnknown) {
                    syncedTracker.invalidateLegacyActiveTextureUnit();
                } else {
                    syncedTracker.onLegacyActiveTexture(activeTextureUnit);
                }
                for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                    if ((boundTex2dKnownMask & (1 << unit)) != 0) {
                        syncedTracker.onLegacyBindTexture2dUnit(unit, boundTex2d[unit]);
                    } else {
                        syncedTracker.invalidateLegacyTexture2dUnit(unit);
                    }
                }
            }
        }
    }

    public void onUnknownExternalState() {
        programUnknown = true;
        activeTextureUnitUnknown = true;
        matrixModeUnknown = true;
        alphaTestEnableUnknown = true;
        alphaFuncUnknown = true;
        blendEnableUnknown = true;
        blendFuncUnknown = true;
        blendEquationUnknown = true;
        stencilEnableUnknown = true;
        colorMaskUnknown = true;
        drawFramebufferUnknown = true;
        readFramebufferUnknown = true;
        uniformBufferUnknown = true;
        shaderStorageBufferUnknown = true;
        texEnvDefault = false;
        textureMatrixIdentity = false;
        boundTex2dKnownMask &= 1;
        tex2dEnableKnownMask = 0;
        if (syncedTracker != null) {
            syncedTracker.invalidateLegacyUnknown();
        }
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
        alphaTestEnableUnknown = false;
        alphaFunc = GL11.GL_ALWAYS;
        alphaRef = 0.0f;
        alphaFuncUnknown = false;
        blendEnabled = false;
        blendEnableUnknown = false;
        blendSrcRgb = GL11.GL_ONE;
        blendDstRgb = GL11.GL_ZERO;
        blendSrcAlpha = GL11.GL_ONE;
        blendDstAlpha = GL11.GL_ZERO;
        blendFuncUnknown = false;
        blendEqRgb = GL14.GL_FUNC_ADD;
        blendEqAlpha = GL14.GL_FUNC_ADD;
        blendEquationUnknown = false;
        stencilEnabled = false;
        stencilEnableUnknown = false;
        colorMaskRed = true;
        colorMaskGreen = true;
        colorMaskBlue = true;
        colorMaskAlpha = true;
        colorMaskUnknown = false;
        fogEnabled = false;
        texEnvDefault = true;
        boundVao = 0;
        vao0ElementArrayBufferBinding = 0;
        drawFramebufferBinding = 0;
        drawFramebufferUnknown = false;
        readFramebufferBinding = 0;
        readFramebufferUnknown = false;
        uniformBufferBinding = 0;
        uniformBufferUnknown = false;
        shaderStorageBufferBinding = 0;
        shaderStorageBufferUnknown = false;
        Arrays.fill(boundTex2d, 0);
        boundTex2dKnownMask = ALL_UNITS_KNOWN_MASK;
        tex2dEnabledMask = 0;
        tex2dEnableKnownMask = ALL_UNITS_KNOWN_MASK;
        knownTex2dIds.clear();
        knownNon2dTexIds.clear();
        attribDepth = 0;
        maxAttribStackDepth = DEFAULT_MAX_ATTRIB_STACK;
        displayLists.reset(DEFAULT_MAX_ATTRIB_STACK);
        resetCompileExtras();
    }
}
