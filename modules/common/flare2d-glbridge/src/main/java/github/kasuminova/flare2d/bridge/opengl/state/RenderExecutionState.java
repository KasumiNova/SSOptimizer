package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.Objects;

/**
 * 渲染线程独占执行的桥接附加状态追踪器。
 *
 * <p>通用 OpenGL 兼容域状态以 {@link GlStateTracker} 作为唯一事实源，本类不再保留重复镜像字段，
 * 仅维护纹理矩阵栈、属性栈快照、显示列表副作用、程序管线绑定与纹理类型表。
 */
public final class RenderExecutionState {

    public static final int MAX_ATTRIB_STACK         = 64;
    public static final int DEFAULT_MAX_ATTRIB_STACK = 16;

    public static final int  DEFAULT_MAX_TEXTURE_STACK_DEPTH = 10;
    private static final int MAX_TEXTURE_PUSHES_CAP          = 64;
    private static final int FAST_TEXTURE_ID_LIMIT           = 65536;

    public static final int  MAX_TRACKED_TEX_UNITS = GlStateTracker.MAX_TRACKED_TEX_UNITS;
    private static final int ALL_TEX_UNITS_MASK    = (1 << MAX_TRACKED_TEX_UNITS) - 1;

    // sso-audit:ignore-field-alignment
    public static final int SIDE_TEX_ENV           = 1;
    public static final int SIDE_TEX_MATRIX        = 1 << 1;
    public static final int SIDE_NON_ZERO_TEX_UNIT = 1 << 2;
    public static final int SIDE_ALPHA_TEST        = 1 << 3;
    public static final int SIDE_FOG               = 1 << 4;
    public static final int SIDE_PROGRAM           = 1 << 5;
    public static final int SIDE_MATRIX_MODE       = 1 << 6;
    public static final int SIDE_ACTIVE_TEX_UNIT   = 1 << 7;
    public static final int SIDE_UNKNOWN           = 1 << 8;
    public static final int SIDE_ALPHA_FUNC        = 1 << 9;
    public static final int SIDE_BLEND_ENABLE      = 1 << 10;
    public static final int SIDE_BLEND_FUNC        = 1 << 11;
    public static final int SIDE_BLEND_EQUATION    = 1 << 12;
    public static final int SIDE_STENCIL_ENABLE    = 1 << 13;
    public static final int SIDE_COLOR_MASK        = 1 << 14;
    public static final int SIDE_TEX2D_ENABLE      = 1 << 15;
    public static final int SIDE_CLIP_PLANE        = 1 << 16;
    public static final int SIDE_TEX_GEN           = 1 << 17;
    public static final int SIDE_POLYGON_MODE      = 1 << 18;
    public static final int SIDE_STENCIL_PARAMS    = 1 << 19;
    public static final int SIDE_SCISSOR_ENABLE    = 1 << 20;
    public static final int SIDE_CLEAR_STENCIL     = 1 << 21;

    private static final int ALL_CLIP_PLANES_MASK = (1 << 6) - 1;

    private final GlStateTracker tracker;

    private int programPipeline;

    private final boolean[] textureMatrixIdentity  = new boolean[MAX_TRACKED_TEX_UNITS];
    private final long[]    textureMatrixStackMask = new long[MAX_TRACKED_TEX_UNITS];
    private final int[]     textureMatrixDepth     = new int[MAX_TRACKED_TEX_UNITS];

    private int maxTexturePushes = DEFAULT_MAX_TEXTURE_STACK_DEPTH - 1;

    private int clipPlaneEnabledMask;
    private int clipPlaneKnownMask = ALL_CLIP_PLANES_MASK;

    private final int[] texGenEnabledMask = new int[GlCapRegistry.TEX_GEN_COUNT];
    private final int[] texGenKnownMask   = {
            ALL_TEX_UNITS_MASK, ALL_TEX_UNITS_MASK, ALL_TEX_UNITS_MASK, ALL_TEX_UNITS_MASK
    };

    private int     polygonModeFront = GL11.GL_FILL;
    private int     polygonModeBack  = GL11.GL_FILL;
    private boolean polygonModeKnown = true;

    private boolean      lightingEnabled;
    private boolean      lightingKnown      = true;
    private final long[] knownTex2dWords    = new long[FAST_TEXTURE_ID_LIMIT >>> 6];
    private final long[] knownNon2dTexWords = new long[FAST_TEXTURE_ID_LIMIT >>> 6];

    private @Nullable IntOpenHashSet overflowKnownTex2dIds;
    private @Nullable IntOpenHashSet overflowKnownNon2dTexIds;

    private boolean knownTex2dWordsDirty;
    private boolean knownNon2dTexWordsDirty;

    private final int[] attribMasks = new int[MAX_ATTRIB_STACK];

    private final boolean[] attribAlphaTest        = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaTestUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[]     attribAlphaFunc        = new int[MAX_ATTRIB_STACK];
    private final float[]   attribAlphaRef         = new float[MAX_ATTRIB_STACK];
    private final boolean[] attribAlphaFuncUnknown = new boolean[MAX_ATTRIB_STACK];

    private final boolean[] attribBlendEnabled         = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendEnableUnknown   = new boolean[MAX_ATTRIB_STACK];
    private final int[]     attribBlendSrcRgb          = new int[MAX_ATTRIB_STACK];
    private final int[]     attribBlendDstRgb          = new int[MAX_ATTRIB_STACK];
    private final int[]     attribBlendSrcAlpha        = new int[MAX_ATTRIB_STACK];
    private final int[]     attribBlendDstAlpha        = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendFuncUnknown     = new boolean[MAX_ATTRIB_STACK];
    private final int[]     attribBlendEqRgb           = new int[MAX_ATTRIB_STACK];
    private final int[]     attribBlendEqAlpha         = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribBlendEquationUnknown = new boolean[MAX_ATTRIB_STACK];

    private final boolean[] attribStencilEnabled       = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribStencilEnableUnknown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribScissorEnabled       = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribScissorEnableUnknown = new boolean[MAX_ATTRIB_STACK];
    private final int[]     attribClearStencil         = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribClearStencilUnknown  = new boolean[MAX_ATTRIB_STACK];

    private final boolean[] attribColorMaskRed     = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskGreen   = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskBlue    = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskAlpha   = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribColorMaskUnknown = new boolean[MAX_ATTRIB_STACK];

    private final boolean[] attribFog      = new boolean[MAX_ATTRIB_STACK];
    private final int[]     attribListBase = new int[MAX_ATTRIB_STACK];

    private final int[]     attribMatrixMode        = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribMatrixModeUnknown = new boolean[MAX_ATTRIB_STACK];

    private final int[]     attribTexEnvNonDefaultMask     = new int[MAX_ATTRIB_STACK];
    private final int[]     attribTexEnvKnownMask          = new int[MAX_ATTRIB_STACK];
    private final int[]     attribActiveTextureUnit        = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribActiveTextureUnitUnknown = new boolean[MAX_ATTRIB_STACK];

    private final int[][] attribBoundTex2d           = new int[MAX_ATTRIB_STACK][MAX_TRACKED_TEX_UNITS];
    private final int[]   attribBoundTex2dKnownMask  = new int[MAX_ATTRIB_STACK];
    private final int[]   attribTex2dEnabledMask     = new int[MAX_ATTRIB_STACK];
    private final int[]   attribTex2dEnableKnownMask = new int[MAX_ATTRIB_STACK];

    private final int[]   attribClipPlaneEnabledMask = new int[MAX_ATTRIB_STACK];
    private final int[]   attribClipPlaneKnownMask   = new int[MAX_ATTRIB_STACK];
    private final int[][] attribTexGenEnabledMask    = new int[MAX_ATTRIB_STACK][GlCapRegistry.TEX_GEN_COUNT];
    private final int[][] attribTexGenKnownMask      = new int[MAX_ATTRIB_STACK][GlCapRegistry.TEX_GEN_COUNT];

    private final int[]     attribPolygonModeFront = new int[MAX_ATTRIB_STACK];
    private final int[]     attribPolygonModeBack  = new int[MAX_ATTRIB_STACK];
    private final boolean[] attribPolygonModeKnown = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribLightingEnabled  = new boolean[MAX_ATTRIB_STACK];
    private final boolean[] attribLightingKnown    = new boolean[MAX_ATTRIB_STACK];

    private int attribDepth;
    private int maxAttribStackDepth = DEFAULT_MAX_ATTRIB_STACK;

    private final DisplayListEffectTracker displayLists = new DisplayListEffectTracker(MAX_ATTRIB_STACK,
            DEFAULT_MAX_ATTRIB_STACK);

    private final int[] compilingListAttribActiveTexUnit = new int[MAX_ATTRIB_STACK];
    private final int[] compilingListAttribMatrixMode    = new int[MAX_ATTRIB_STACK];

    private int compilingListInitialMatrixMode = GL11.GL_MODELVIEW;
    private int compilingListMatrixMode        = GL11.GL_MODELVIEW;

    private int compilingListInitialActiveTextureUnit = GL13.GL_TEXTURE0;
    private int compilingListActiveTextureUnit        = GL13.GL_TEXTURE0;

    private final int[] compilingListTexMatrixDepth = new int[MAX_TRACKED_TEX_UNITS];
    private int         compilingListTexMatrixDirtyMask;
    private int         compilingListTexEnvDirtyMask;
    private boolean     compilingListTexEnvUnknown;

    public RenderExecutionState() {
        this(GlStateTracker.create(GlBackend.lwjgl3()));
    }

    public RenderExecutionState(final GlStateTracker tracker) {
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        Arrays.fill(this.textureMatrixIdentity, true);
    }

    public GlStateTracker stateTracker() {
        return tracker;
    }

    public boolean isFixedFunctionProgramForMatrixFold() {
        return tracker.isLegacyProgramKnown()
                && tracker.legacyProgram() == 0
                && programPipeline == 0;
    }

    public boolean canFold2dMatrix() {
        return isFixedFunctionProgramForMatrixFold()
                && tracker.isLegacyMatrixModeKnown()
                && tracker.legacyMatrixMode() == GL11.GL_MODELVIEW;
    }

    /**
     * 固定管线 OP_DRAW 顶点 2D 矩阵折叠门禁：除 MODELVIEW 外还要求确认关闭光照与自动纹理坐标生成。
     */
    public boolean canFold2dDrawMatrix() {
        return canFold2dMatrix()
                && isLightingDisabled()
                && areTexGenDisabled();
    }

    public boolean isLightingDisabled() {
        return lightingKnown && !lightingEnabled;
    }

    public boolean canUseInstancedShader() {
        return tracker.isLegacyProgramKnown()
                && tracker.legacyProgram() == 0
                && programPipeline == 0
                && tracker.isLegacyMatrixModeKnown()
                && tracker.isLegacyActiveTextureUnitKnown()
                && tracker.legacyActiveTextureUnit() == GL13.GL_TEXTURE0
                && isTextureMatrixIdentity()
                && (!tracker.isLegacyAlphaTestEnabled() || isAlphaTestNotEqualZero())
                && !tracker.isLegacyFogEnabled()
                && tracker.isLegacyTexEnvDefault()
                && areClipPlanesDisabled()
                && areTexGenDisabled()
                && !hasNonZeroTexture2dEnabledOrUnknown()
                && isPolygonModeFill();
    }

    public boolean areClipPlanesDisabled() {
        return clipPlaneKnownMask == ALL_CLIP_PLANES_MASK && clipPlaneEnabledMask == 0;
    }

    public boolean areTexGenDisabled() {
        return (texGenKnownMask[0] & texGenKnownMask[1] & texGenKnownMask[2] & texGenKnownMask[3] & ALL_TEX_UNITS_MASK) == ALL_TEX_UNITS_MASK
                && ((texGenEnabledMask[0] | texGenEnabledMask[1] | texGenEnabledMask[2] | texGenEnabledMask[3])
                        & ALL_TEX_UNITS_MASK) == 0;
    }

    public boolean hasNonZeroTexture2dEnabledOrUnknown() {
        return tracker.hasLegacyNonZeroTexture2dEnabledOrUnknown();
    }

    public boolean isPolygonModeFill() {
        return polygonModeKnown
                && polygonModeFront == GL11.GL_FILL
                && polygonModeBack == GL11.GL_FILL;
    }

    public boolean isAlphaTestNotEqualZero() {
        return tracker.isLegacyAlphaTestEnabled()
                && tracker.isLegacyAlphaFuncKnown()
                && tracker.legacyAlphaFunc() == GL11.GL_NOTEQUAL
                && tracker.legacyAlphaRef() == 0.0f;
    }

    public boolean isAlphaTestBlockingInstanced() {
        return tracker.isLegacyAlphaTestEnabled() && !isAlphaTestNotEqualZero();
    }

    public int alphaFunc() {
        return tracker.legacyAlphaFunc();
    }

    public float alphaRef() {
        return tracker.legacyAlphaRef();
    }

    /**
     * 计算当前可安全使用的连续纹理槽位数量（下限 1，仅占 GL_TEXTURE0）。
     * 只要某个非 0 单元的 2D 绑定未知，就收紧上限避免覆写外部未知纹理单元。
     */
    public int availableTextureSlots(final int maxHardwareSlots) {
        return tracker.availableTextureSlots(maxHardwareSlots);
    }

    /**
     * 按真实 OpenGL 驱动上限配置纹理矩阵栈和属性栈深度。
     */
    public void configureStackLimits(final int maxTextureStackDepth, final int maxAttribDepth) {
        if (maxTextureStackDepth >= 2) {
            maxTexturePushes = Math.min(MAX_TEXTURE_PUSHES_CAP, Math.max(1, maxTextureStackDepth - 1));
            for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                if (textureMatrixDepth[unit] > maxTexturePushes) {
                    textureMatrixDepth[unit] = maxTexturePushes;
                }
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
     * 通过 {@link GlStateTracker#captureLegacyTexture2dIfUnknown(int)} 按需采样一次建立基线。
     */
    public void resolveUnknownTex2dBindingsIfNeeded(final int maxHardwareSlots) {
        final int limit = Math.min(MAX_TRACKED_TEX_UNITS, Math.max(1, maxHardwareSlots));
        for (int unit = 1; unit < limit; unit++) {
            if (!tracker.isLegacyTexture2dKnown(unit)) {
                tracker.captureLegacyTexture2dIfUnknown(unit);
                if (tracker.isLegacyTexture2dKnown(unit)) {
                    final int binding = tracker.legacyBoundTexture2d(unit);
                    if (binding > 0) {
                        markTexture2d(binding);
                    }
                }
            }
        }
    }

    public int boundTex2d(final int unit) {
        return tracker.legacyBoundTexture2d(unit);
    }

    public boolean isTex2dKnown(final int unit) {
        return tracker.isLegacyTexture2dKnown(unit);
    }

    public boolean isTex2dEnabled(final int unit) {
        return tracker.isLegacyTexture2dEnabled(unit);
    }

    public boolean isTex2dEnableKnown(final int unit) {
        return tracker.isLegacyTexture2dEnableKnown(unit);
    }

    /**
     * 显式校准指定纹理单元的 GL_TEXTURE_2D 启用态。
     */
    public void onTexture2dEnabledUnit(final int unit, final boolean enabled) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            return;
        }
        tracker.onLegacyTexture2dEnabled(unit, enabled);
    }

    /**
     * 显式校准指定纹理单元的 GL_TEXTURE_2D 绑定。
     */
    public void onTexture2dBoundUnit(final int unit, final int texture) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS || texture < 0) {
            return;
        }
        if (texture > 0) {
            markTexture2d(texture);
        }
        tracker.onLegacyBindTexture2dUnit(unit, texture);
    }

    public int activeProgram() {
        return tracker.legacyProgram();
    }

    public boolean isProgramBlocking() {
        return !tracker.isLegacyProgramKnown() || tracker.legacyProgram() != 0;
    }

    public int programPipeline() {
        return programPipeline;
    }

    public int activeTextureUnit() {
        return tracker.legacyActiveTextureUnit();
    }

    public boolean isActiveTextureUnitBlocking() {
        return !tracker.isLegacyActiveTextureUnitKnown()
                || tracker.legacyActiveTextureUnit() != GL13.GL_TEXTURE0;
    }

    public int matrixMode() {
        return tracker.legacyMatrixMode();
    }

    public boolean isMatrixModeUnknown() {
        return !tracker.isLegacyMatrixModeKnown();
    }

    public boolean isTextureMatrixIdentity() {
        final int unit = activeTextureUnitIndex();
        if (unit >= 0) {
            return textureMatrixIdentity[unit];
        }
        for (int i = 0; i < MAX_TRACKED_TEX_UNITS; i++) {
            if (!textureMatrixIdentity[i]) {
                return false;
            }
        }
        return true;
    }

    public boolean isTextureMatrixIdentity(final int unit) {
        return unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && textureMatrixIdentity[unit];
    }

    private int activeTextureUnitIndex() {
        if (!tracker.isLegacyActiveTextureUnitKnown()) {
            return -1;
        }
        final int unit = tracker.legacyActiveTextureUnit() - GL13.GL_TEXTURE0;
        return (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) ? unit : -1;
    }

    public boolean isAlphaTestEnabled() {
        return tracker.isLegacyAlphaTestEnabled();
    }

    public boolean isFogEnabled() {
        return tracker.isLegacyFogEnabled();
    }

    public boolean isTexEnvDefault() {
        return tracker.isLegacyTexEnvDefault();
    }

    public int boundVao() {
        return tracker.legacyVao();
    }

    public int vao0ElementArrayBufferBinding() {
        return tracker.legacyVao0ElementArrayBuffer();
    }

    public int drawFramebufferBinding() {
        return tracker.legacyDrawFramebuffer();
    }

    public boolean isDrawFramebufferKnown() {
        return tracker.isLegacyDrawFramebufferKnown();
    }

    public int readFramebufferBinding() {
        return tracker.legacyReadFramebuffer();
    }

    public boolean isReadFramebufferKnown() {
        return tracker.isLegacyReadFramebufferKnown();
    }

    public int uniformBufferBinding() {
        return tracker.legacyUniformBuffer();
    }

    public boolean isUniformBufferKnown() {
        return tracker.isLegacyUniformBufferKnown();
    }

    public int shaderStorageBufferBinding() {
        return tracker.legacyShaderStorageBuffer();
    }

    public boolean isShaderStorageBufferKnown() {
        return tracker.isLegacyShaderStorageBufferKnown();
    }

    public int displayListSideEffects(final int list) {
        final Integer recorded = displayLists.recordedEffects(list);
        return recorded != null ? recorded : 0;
    }

    public void onNewList(final int list, final int mode) {
        if (!displayLists.beginList(list, mode)) {
            return;
        }
        final int currentMatrixMode = tracker.legacyMatrixMode();
        final int currentActiveUnit = tracker.legacyActiveTextureUnit();
        compilingListInitialMatrixMode = currentMatrixMode;
        compilingListMatrixMode = currentMatrixMode;
        compilingListInitialActiveTextureUnit = currentActiveUnit;
        compilingListActiveTextureUnit = currentActiveUnit;
        Arrays.fill(compilingListTexMatrixDepth, 0);
        compilingListTexMatrixDirtyMask = 0;
        compilingListTexEnvDirtyMask = 0;
        compilingListTexEnvUnknown = false;
    }

    public void onEndList() {
        if (!displayLists.isCompiling()) {
            return;
        }
        int extra = 0;
        for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
            if (compilingListTexMatrixDepth[unit] != 0) {
                extra |= SIDE_TEX_MATRIX;
                break;
            }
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
        if ((childEffects & SIDE_TEX_MATRIX) != 0) {
            final int unit = compilingListActiveTextureUnit - GL13.GL_TEXTURE0;
            if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS || compilingListTexMatrixDepth[unit] == 0) {
                compilingListTexMatrixDirtyMask = -1;
                displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
            }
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
        if ((childEffects & SIDE_STENCIL_PARAMS) != 0) {
            displayLists.recordSideEffect(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT);
        }
        if ((childEffects & SIDE_SCISSOR_ENABLE) != 0) {
            displayLists.recordSideEffect(SIDE_SCISSOR_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT);
        }
        if ((childEffects & SIDE_CLEAR_STENCIL) != 0) {
            displayLists.recordSideEffect(SIDE_CLEAR_STENCIL, GL11.GL_STENCIL_BUFFER_BIT);
        }
        if ((childEffects & SIDE_COLOR_MASK) != 0) {
            displayLists.recordSideEffect(SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT);
        }
        if ((childEffects & SIDE_TEX2D_ENABLE) != 0) {
            displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
        }
        if ((childEffects & SIDE_CLIP_PLANE) != 0) {
            displayLists.recordSideEffect(SIDE_CLIP_PLANE, GL11.GL_ENABLE_BIT | GL11.GL_TRANSFORM_BIT);
        }
        if ((childEffects & SIDE_TEX_GEN) != 0) {
            displayLists.recordSideEffect(SIDE_TEX_GEN, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
        }
        if ((childEffects & SIDE_POLYGON_MODE) != 0) {
            displayLists.recordSideEffect(SIDE_POLYGON_MODE, GL11.GL_POLYGON_BIT);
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
            if ((effects & (SIDE_NON_ZERO_TEX_UNIT | SIDE_ACTIVE_TEX_UNIT)) != 0
                    || !tracker.isLegacyActiveTextureUnitKnown()) {
                tracker.invalidateLegacyTexEnv();
            } else {
                tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
            }
        }
        if ((effects & SIDE_TEX_MATRIX) != 0) {
            if ((effects & (SIDE_NON_ZERO_TEX_UNIT | SIDE_ACTIVE_TEX_UNIT)) != 0
                    || !tracker.isLegacyActiveTextureUnitKnown()) {
                Arrays.fill(textureMatrixIdentity, false);
            } else {
                final int unit = activeTextureUnitIndex();
                if (unit >= 0) {
                    textureMatrixIdentity[unit] = false;
                } else {
                    Arrays.fill(textureMatrixIdentity, false);
                }
            }
        }
        if ((effects & SIDE_NON_ZERO_TEX_UNIT) != 0) {
            tracker.invalidateLegacyNonZeroTexture2dUnits();
        }
        if ((effects & SIDE_ALPHA_TEST) != 0) {
            // 列表内可能启用了 Alpha Test，先标记开启态阻断普通实例化着色器，再标记未知以迫使覆写前查询驱动基线。
            tracker.onLegacyEnable(GL11.GL_ALPHA_TEST);
            tracker.invalidateLegacyCapability(GL11.GL_ALPHA_TEST);
        }
        if ((effects & SIDE_ALPHA_FUNC) != 0) {
            tracker.invalidateLegacyAlphaFunc();
        }
        if ((effects & SIDE_FOG) != 0) {
            tracker.onLegacyEnable(GL11.GL_FOG);
        }
        if ((effects & SIDE_PROGRAM) != 0) {
            tracker.invalidateLegacyProgram();
        }
        if ((effects & SIDE_MATRIX_MODE) != 0) {
            tracker.invalidateLegacyMatrixMode();
        }
        if ((effects & SIDE_ACTIVE_TEX_UNIT) != 0) {
            tracker.invalidateLegacyActiveTextureUnit();
        }
        if ((effects & SIDE_BLEND_ENABLE) != 0) {
            tracker.invalidateLegacyCapability(GL11.GL_BLEND);
        }
        if ((effects & SIDE_BLEND_FUNC) != 0) {
            tracker.invalidateLegacyBlendFunc();
        }
        if ((effects & SIDE_BLEND_EQUATION) != 0) {
            tracker.invalidateLegacyBlendEquation();
        }
        if ((effects & SIDE_STENCIL_ENABLE) != 0) {
            tracker.invalidateLegacyCapability(GL11.GL_STENCIL_TEST);
        }
        if ((effects & SIDE_STENCIL_PARAMS) != 0) {
            tracker.invalidateLegacyStencilParams();
        }
        if ((effects & SIDE_CLEAR_STENCIL) != 0) {
            tracker.invalidateLegacyClearStencil();
        }
        if ((effects & SIDE_SCISSOR_ENABLE) != 0) {
            tracker.invalidateLegacyScissorEnabled();
        }
        if ((effects & SIDE_COLOR_MASK) != 0) {
            tracker.invalidateLegacyColorMask();
        }
        if ((effects & SIDE_TEX2D_ENABLE) != 0) {
            for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                tracker.invalidateLegacyTexture2dEnable(unit);
            }
        }
        if ((effects & SIDE_CLIP_PLANE) != 0) {
            clipPlaneKnownMask = 0;
        }
        if ((effects & SIDE_TEX_GEN) != 0) {
            Arrays.fill(texGenKnownMask, 0);
        }
        if ((effects & SIDE_POLYGON_MODE) != 0) {
            polygonModeKnown = false;
        }
    }

    private void resetCompileExtras() {
        compilingListInitialMatrixMode = GL11.GL_MODELVIEW;
        compilingListMatrixMode = GL11.GL_MODELVIEW;
        compilingListInitialActiveTextureUnit = GL13.GL_TEXTURE0;
        compilingListActiveTextureUnit = GL13.GL_TEXTURE0;
        Arrays.fill(compilingListTexMatrixDepth, 0);
        compilingListTexMatrixDirtyMask = 0;
        compilingListTexEnvDirtyMask = 0;
        compilingListTexEnvUnknown = false;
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
        tracker.onLegacyUseProgram(program);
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
        tracker.onLegacyActiveTexture(textureUnit);
    }

    public void onMatrixMode(final int mode) {
        if (displayLists.isCompiling()) {
            compilingListMatrixMode = mode;
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        tracker.onLegacyMatrixMode(mode);
    }

    public void onMatrixLoadIdentity() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE) {
                final int unit = compilingListActiveTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && compilingListTexMatrixDepth[unit] == 0) {
                    compilingListTexMatrixDirtyMask &= ~(1 << unit);
                    if (compilingListTexMatrixDirtyMask == 0) {
                        displayLists.clearImmediateSideEffect(SIDE_TEX_MATRIX);
                    }
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (tracker.isLegacyMatrixModeKnown() && tracker.legacyMatrixMode() == GL11.GL_TEXTURE) {
            final int unit = activeTextureUnitIndex();
            if (unit >= 0) {
                textureMatrixIdentity[unit] = true;
            }
        }
    }

    public void onMatrixModified() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE) {
                final int unit = compilingListActiveTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    if (compilingListTexMatrixDepth[unit] == 0) {
                        compilingListTexMatrixDirtyMask |= (1 << unit);
                        displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
                    }
                } else {
                    compilingListTexMatrixDirtyMask = -1;
                    displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (!tracker.isLegacyMatrixModeKnown() || tracker.legacyMatrixMode() == GL11.GL_TEXTURE) {
            if (!tracker.isLegacyActiveTextureUnitKnown()) {
                Arrays.fill(textureMatrixIdentity, false);
            } else {
                final int unit = tracker.legacyActiveTextureUnit() - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    textureMatrixIdentity[unit] = false;
                }
            }
        }
    }

    public void onPushMatrix() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE) {
                final int unit = compilingListActiveTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    compilingListTexMatrixDepth[unit]++;
                } else {
                    compilingListTexMatrixDirtyMask = -1;
                    displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (!tracker.isLegacyMatrixModeKnown()) {
            Arrays.fill(textureMatrixIdentity, false);
            return;
        }
        if (tracker.legacyMatrixMode() != GL11.GL_TEXTURE) {
            return;
        }
        if (!tracker.isLegacyActiveTextureUnitKnown()) {
            Arrays.fill(textureMatrixIdentity, false);
            return;
        }
        final int unit = tracker.legacyActiveTextureUnit() - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            return;
        }
        final int depth = textureMatrixDepth[unit];
        if (depth >= maxTexturePushes) {
            return;
        }
        if (textureMatrixIdentity[unit]) {
            textureMatrixStackMask[unit] |= (1L << depth);
        } else {
            textureMatrixStackMask[unit] &= ~(1L << depth);
        }
        textureMatrixDepth[unit] = depth + 1;
    }

    public void onPopMatrix() {
        if (displayLists.isCompiling()) {
            if (compilingListMatrixMode == GL11.GL_TEXTURE) {
                final int unit = compilingListActiveTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    if (compilingListTexMatrixDepth[unit] > 0) {
                        compilingListTexMatrixDepth[unit]--;
                    } else {
                        compilingListTexMatrixDirtyMask |= (1 << unit);
                        displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
                    }
                } else {
                    compilingListTexMatrixDirtyMask = -1;
                    displayLists.addImmediateSideEffect(SIDE_TEX_MATRIX);
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (!tracker.isLegacyMatrixModeKnown()) {
            Arrays.fill(textureMatrixIdentity, false);
            return;
        }
        if (tracker.legacyMatrixMode() != GL11.GL_TEXTURE) {
            return;
        }
        if (!tracker.isLegacyActiveTextureUnitKnown()) {
            Arrays.fill(textureMatrixIdentity, false);
            return;
        }
        final int unit = tracker.legacyActiveTextureUnit() - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            return;
        }
        final int depth = textureMatrixDepth[unit];
        if (depth <= 0) {
            return;
        }
        final int restoredDepth = depth - 1;
        textureMatrixDepth[unit] = restoredDepth;
        textureMatrixIdentity[unit] = (textureMatrixStackMask[unit] & (1L << restoredDepth)) != 0L;
    }

    public void onEnable(final int cap) {
        final int clipIdx = clipPlaneIndex(cap);
        final int texGenIdx = GlCapRegistry.texGenIndex(cap);
        if (displayLists.isCompiling()) {
            if (cap == GL11.GL_ALPHA_TEST) {
                displayLists.recordSideEffect(SIDE_ALPHA_TEST, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_FOG) {
                displayLists.recordSideEffect(SIDE_FOG, GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT);
            } else if (cap == GL11.GL_BLEND) {
                displayLists.recordSideEffect(SIDE_BLEND_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_STENCIL_TEST) {
                displayLists.recordSideEffect(SIDE_STENCIL_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
            } else if (cap == GL11.GL_SCISSOR_TEST) {
                displayLists.recordSideEffect(SIDE_SCISSOR_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT);
            } else if (cap == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            } else if (clipIdx >= 0) {
                displayLists.recordSideEffect(SIDE_CLIP_PLANE, GL11.GL_ENABLE_BIT | GL11.GL_TRANSFORM_BIT);
            } else if (texGenIdx >= 0) {
                displayLists.recordSideEffect(SIDE_TEX_GEN, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (clipIdx >= 0) {
            final int bit = 1 << clipIdx;
            clipPlaneEnabledMask |= bit;
            clipPlaneKnownMask |= bit;
            return;
        }
        if (texGenIdx >= 0) {
            setActiveTexGenEnabled(texGenIdx, true);
            return;
        }
        if (cap == GL11.GL_LIGHTING) {
            lightingEnabled = true;
            lightingKnown = true;
        }
        tracker.onLegacyEnable(cap);
    }

    public void onDisable(final int cap) {
        final int clipIdx = clipPlaneIndex(cap);
        final int texGenIdx = GlCapRegistry.texGenIndex(cap);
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
            } else if (cap == GL11.GL_SCISSOR_TEST) {
                displayLists.recordSideEffect(SIDE_SCISSOR_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT);
            } else if (cap == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            } else if (clipIdx >= 0) {
                displayLists.recordSideEffect(SIDE_CLIP_PLANE, GL11.GL_ENABLE_BIT | GL11.GL_TRANSFORM_BIT);
            } else if (texGenIdx >= 0) {
                displayLists.recordSideEffect(SIDE_TEX_GEN, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (clipIdx >= 0) {
            final int bit = 1 << clipIdx;
            clipPlaneEnabledMask &= ~bit;
            clipPlaneKnownMask |= bit;
            return;
        }
        if (texGenIdx >= 0) {
            setActiveTexGenEnabled(texGenIdx, false);
            return;
        }
        if (cap == GL11.GL_LIGHTING) {
            lightingEnabled = false;
            lightingKnown = true;
        }
        tracker.onLegacyDisable(cap);
    }

    public void onCapUnknown(final int cap) {
        final int clipIdx = clipPlaneIndex(cap);
        final int texGenIdx = GlCapRegistry.texGenIndex(cap);
        if (displayLists.isCompiling()) {
            if (cap == GL11.GL_BLEND) {
                displayLists.recordSideEffect(SIDE_BLEND_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_ALPHA_TEST) {
                displayLists.recordSideEffect(SIDE_ALPHA_TEST, GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
            } else if (cap == GL11.GL_STENCIL_TEST) {
                displayLists.recordSideEffect(SIDE_STENCIL_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT);
            } else if (cap == GL11.GL_SCISSOR_TEST) {
                displayLists.recordSideEffect(SIDE_SCISSOR_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT);
            } else if (cap == GL11.GL_TEXTURE_2D) {
                displayLists.recordSideEffect(SIDE_TEX2D_ENABLE, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            } else if (clipIdx >= 0) {
                displayLists.recordSideEffect(SIDE_CLIP_PLANE, GL11.GL_ENABLE_BIT | GL11.GL_TRANSFORM_BIT);
            } else if (texGenIdx >= 0) {
                displayLists.recordSideEffect(SIDE_TEX_GEN, GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (clipIdx >= 0) {
            clipPlaneKnownMask &= ~(1 << clipIdx);
            return;
        }
        if (texGenIdx >= 0) {
            texGenKnownMask[texGenIdx] = 0;
            return;
        }
        if (cap == GL11.GL_LIGHTING) {
            lightingKnown = false;
        }
        tracker.invalidateLegacyCapability(cap);
    }

    public void onPolygonMode(final int face, final int mode) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_POLYGON_MODE, GL11.GL_POLYGON_BIT)) {
            return;
        }
        if (face == GL11.GL_FRONT_AND_BACK) {
            polygonModeFront = mode;
            polygonModeBack = mode;
            polygonModeKnown = true;
        } else if (face == GL11.GL_FRONT) {
            polygonModeFront = mode;
        } else if (face == GL11.GL_BACK) {
            polygonModeBack = mode;
        } else {
            polygonModeKnown = false;
        }
    }

    private static int clipPlaneIndex(final int cap) {
        final int idx = cap - GL11.GL_CLIP_PLANE0;
        return (idx >= 0 && idx < 6) ? idx : -1;
    }

    private void setActiveTexGenEnabled(final int genIdx, final boolean enabled) {
        if (!tracker.isLegacyActiveTextureUnitKnown()) {
            texGenKnownMask[genIdx] = 0;
            return;
        }
        final int unit = tracker.legacyActiveTextureUnit() - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            texGenKnownMask[genIdx] = 0;
            return;
        }
        final int bit = 1 << unit;
        if (enabled) {
            texGenEnabledMask[genIdx] |= bit;
        } else {
            texGenEnabledMask[genIdx] &= ~bit;
        }
        texGenKnownMask[genIdx] |= bit;
    }

    public void onBlendFunc(final int sfactor, final int dfactor) {
        onBlendFuncSeparate(sfactor, dfactor, sfactor, dfactor);
    }

    public void onBlendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public void onBlendFuncUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.invalidateLegacyBlendFunc();
    }

    public void onBlendEquation(final int mode) {
        onBlendEquationSeparate(mode, mode);
    }

    public void onBlendEquationSeparate(final int modeRgb, final int modeAlpha) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_EQUATION, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyBlendEquationSeparate(modeRgb, modeAlpha);
    }

    public void onBlendEquationUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_BLEND_EQUATION, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.invalidateLegacyBlendEquation();
    }

    public void onColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyColorMask(red, green, blue, alpha);
    }

    public void onColorMaskUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_COLOR_MASK, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.invalidateLegacyColorMask();
    }

    public void onStencilFunc(final int func, final int ref, final int readMask) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyStencilFunc(func, ref, readMask);
    }

    public void onStencilOp(final int fail, final int depthFail, final int depthPass) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyStencilOp(fail, depthFail, depthPass);
    }

    public void onStencilMask(final int writeMask) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyStencilMask(writeMask);
    }

    public void onStencilFuncSeparate(final int face, final int func, final int ref, final int readMask) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyStencilFuncSeparate(face, func, ref, readMask);
    }

    public void onStencilOpSeparate(final int face, final int fail, final int depthFail, final int depthPass) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyStencilOpSeparate(face, fail, depthFail, depthPass);
    }

    public void onStencilMaskSeparate(final int face, final int writeMask) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyStencilMaskSeparate(face, writeMask);
    }

    public void onStencilParamsUnknown() {
        if (displayLists.recordAndCheckCompileOnly(SIDE_STENCIL_PARAMS, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.invalidateLegacyStencilParams();
    }

    public void onClearStencil(final int value) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_CLEAR_STENCIL, GL11.GL_STENCIL_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyClearStencil(value);
    }

    public void onAlphaFunc(final int func, final float ref) {
        if (displayLists.recordAndCheckCompileOnly(SIDE_ALPHA_FUNC, GL11.GL_COLOR_BUFFER_BIT)) {
            return;
        }
        tracker.onLegacyAlphaFunc(func, ref);
    }

    public void onTexEnv(final int target, final int pname, final int param) {
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_ENV) {
                final int unit = compilingListActiveTextureUnit - GL13.GL_TEXTURE0;
                if (pname == GL11.GL_TEXTURE_ENV_MODE && param == GL11.GL_MODULATE) {
                    if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                        compilingListTexEnvDirtyMask &= ~(1 << unit);
                        if (!compilingListTexEnvUnknown && compilingListTexEnvDirtyMask == 0) {
                            displayLists.clearSideEffectIfUncovered(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
                        }
                    }
                } else {
                    if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                        compilingListTexEnvDirtyMask |= (1 << unit);
                    } else {
                        compilingListTexEnvUnknown = true;
                    }
                    displayLists.recordSideEffect(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
                }
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        tracker.onLegacyTexEnv(target, pname, param);
    }

    public void onTexEnvBuffer(final int target, final int pname) {
        if (displayLists.isCompiling()) {
            if (target == GL11.GL_TEXTURE_ENV) {
                compilingListTexEnvUnknown = true;
                displayLists.recordSideEffect(SIDE_TEX_ENV, GL11.GL_TEXTURE_BIT);
            }
            if (displayLists.isCompileOnly()) {
                return;
            }
        }
        if (target == GL11.GL_TEXTURE_ENV) {
            tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        }
    }

    public void onBindVertexArray(final int vao) {
        tracker.onLegacyBindVao(vao);
    }

    public void onDeleteVertexArray(final int vao) {
        tracker.onLegacyDeleteVao(vao);
    }

    public void onBindElementArrayBuffer(final int buffer) {
        tracker.onLegacyBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, buffer);
    }

    public void onBindFramebuffer(final int target, final int framebuffer) {
        if (target == GL30.GL_FRAMEBUFFER
                || target == GL30.GL_DRAW_FRAMEBUFFER
                || target == GL30.GL_READ_FRAMEBUFFER) {
            tracker.onLegacyBindFramebuffer(target, framebuffer);
        }
    }

    public void onDeleteFramebuffer(final int framebuffer) {
        tracker.onLegacyDeleteFramebuffer(framebuffer);
    }

    public void onBindGenericBuffer(final int target, final int buffer) {
        if (target == GL31.GL_UNIFORM_BUFFER || target == GL43.GL_SHADER_STORAGE_BUFFER) {
            tracker.onLegacyBindBuffer(target, buffer);
        }
    }

    public void onDeleteBuffer(final int buffer) {
        tracker.onLegacyDeleteBuffer(buffer);
    }

    public void onCreateTexture(final int target, final int texture) {
        if (texture <= 0) {
            return;
        }
        if (target == GL11.GL_TEXTURE_2D) {
            markTexture2d(texture);
        } else {
            markNon2dTexture(texture);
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
                markTexture2d(texture);
            } else {
                markNon2dTexture(texture);
            }
        }
        if (target != GL11.GL_TEXTURE_2D) {
            return;
        }
        tracker.onLegacyBindTexture2d(texture);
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
            tracker.onLegacyBindTexture2dUnit(unit, 0);
        } else if (isKnownTexture2d(texture)) {
            tracker.onLegacyBindTexture2dUnit(unit, texture);
        } else if (isKnownNon2dTexture(texture)) {
            // 已知非 2D 纹理（如 TEXTURE_BUFFER / TEXTURE_3D）不改变该单元的 TEXTURE_2D 绑定。
        } else {
            tracker.invalidateLegacyTexture2dUnit(unit);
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
        clearTextureTarget(texture);
        tracker.onLegacyDeleteTexture2d(texture);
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
    }

    private void markNon2dTexture(final int texture) {
        if (texture <= 0) {
            return;
        }
        if (texture < FAST_TEXTURE_ID_LIMIT) {
            final int idx = texture >>> 6;
            final long bit = 1L << texture;
            knownTex2dWords[idx] &= ~bit;
            knownNon2dTexWords[idx] |= bit;
            knownNon2dTexWordsDirty = true;
            return;
        }
        if (overflowKnownTex2dIds != null) {
            overflowKnownTex2dIds.remove(texture);
        }
        if (overflowKnownNon2dTexIds == null) {
            overflowKnownNon2dTexIds = new IntOpenHashSet();
        }
        overflowKnownNon2dTexIds.add(texture);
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
            return;
        }
        if (overflowKnownTex2dIds != null) {
            overflowKnownTex2dIds.remove(texture);
        }
        if (overflowKnownNon2dTexIds != null) {
            overflowKnownNon2dTexIds.remove(texture);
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
        final BlendMode blend = tracker.legacyBlendMode();
        attribMasks[attribDepth] = mask;
        attribAlphaTest[attribDepth] = tracker.isLegacyAlphaTestEnabled();
        attribAlphaTestUnknown[attribDepth] = !tracker.isLegacyAlphaTestEnableKnown();
        attribAlphaFunc[attribDepth] = tracker.legacyAlphaFunc();
        attribAlphaRef[attribDepth] = tracker.legacyAlphaRef();
        attribAlphaFuncUnknown[attribDepth] = !tracker.isLegacyAlphaFuncKnown();
        attribBlendEnabled[attribDepth] = blend.enabled();
        attribBlendEnableUnknown[attribDepth] = !tracker.isLegacyBlendEnableKnown();
        attribBlendSrcRgb[attribDepth] = blend.srcRgb();
        attribBlendDstRgb[attribDepth] = blend.dstRgb();
        attribBlendSrcAlpha[attribDepth] = blend.srcAlpha();
        attribBlendDstAlpha[attribDepth] = blend.dstAlpha();
        attribBlendFuncUnknown[attribDepth] = !tracker.isLegacyBlendFuncKnown();
        attribBlendEqRgb[attribDepth] = blend.equationRgb();
        attribBlendEqAlpha[attribDepth] = blend.equationAlpha();
        attribBlendEquationUnknown[attribDepth] = !tracker.isLegacyBlendEquationKnown();
        attribStencilEnabled[attribDepth] = tracker.isLegacyStencilEnabled();
        attribStencilEnableUnknown[attribDepth] = !tracker.isLegacyStencilEnableKnown();
        attribScissorEnabled[attribDepth] = tracker.isLegacyScissorEnabled();
        attribScissorEnableUnknown[attribDepth] = !tracker.isLegacyScissorEnabledKnown();
        attribClearStencil[attribDepth] = tracker.legacyClearStencil();
        attribClearStencilUnknown[attribDepth] = !tracker.isLegacyClearStencilKnown();
        attribColorMaskRed[attribDepth] = tracker.legacyColorMaskRed();
        attribColorMaskGreen[attribDepth] = tracker.legacyColorMaskGreen();
        attribColorMaskBlue[attribDepth] = tracker.legacyColorMaskBlue();
        attribColorMaskAlpha[attribDepth] = tracker.legacyColorMaskAlpha();
        attribColorMaskUnknown[attribDepth] = !tracker.isLegacyColorMaskKnown();
        attribFog[attribDepth] = tracker.isLegacyFogEnabled();
        attribMatrixMode[attribDepth] = tracker.legacyMatrixMode();
        attribMatrixModeUnknown[attribDepth] = !tracker.isLegacyMatrixModeKnown();
        attribTexEnvNonDefaultMask[attribDepth] = tracker.legacyTexEnvNonDefaultMask();
        attribTexEnvKnownMask[attribDepth] = tracker.legacyTexEnvKnownMask();
        attribActiveTextureUnit[attribDepth] = tracker.legacyActiveTextureUnit();
        attribActiveTextureUnitUnknown[attribDepth] = !tracker.isLegacyActiveTextureUnitKnown();
        attribListBase[attribDepth] = displayLists.listBase();
        attribClipPlaneEnabledMask[attribDepth] = clipPlaneEnabledMask;
        attribClipPlaneKnownMask[attribDepth] = clipPlaneKnownMask;
        System.arraycopy(texGenEnabledMask, 0, attribTexGenEnabledMask[attribDepth], 0, GlCapRegistry.TEX_GEN_COUNT);
        System.arraycopy(texGenKnownMask, 0, attribTexGenKnownMask[attribDepth], 0, GlCapRegistry.TEX_GEN_COUNT);
        attribPolygonModeFront[attribDepth] = polygonModeFront;
        attribPolygonModeBack[attribDepth] = polygonModeBack;
        attribPolygonModeKnown[attribDepth] = polygonModeKnown;
        attribLightingEnabled[attribDepth] = lightingEnabled;
        attribLightingKnown[attribDepth] = lightingKnown;

        int boundKnownMask = 0;
        int tex2dEnabledMask = 0;
        int tex2dEnableKnownMask = 0;
        final int[] savedBoundTex = attribBoundTex2d[attribDepth];
        for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
            final int bit = 1 << unit;
            savedBoundTex[unit] = tracker.legacyBoundTexture2d(unit);
            if (tracker.isLegacyTexture2dKnown(unit)) {
                boundKnownMask |= bit;
            }
            if (tracker.isLegacyTexture2dEnabled(unit)) {
                tex2dEnabledMask |= bit;
            }
            if (tracker.isLegacyTexture2dEnableKnown(unit)) {
                tex2dEnableKnownMask |= bit;
            }
        }
        attribBoundTex2dKnownMask[attribDepth] = boundKnownMask;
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
            if (attribAlphaTestUnknown[idx]) {
                if (attribAlphaTest[idx]) {
                    tracker.onLegacyEnable(GL11.GL_ALPHA_TEST);
                } else {
                    tracker.onLegacyDisable(GL11.GL_ALPHA_TEST);
                }
                tracker.invalidateLegacyCapability(GL11.GL_ALPHA_TEST);
            } else if (attribAlphaTest[idx]) {
                tracker.onLegacyEnable(GL11.GL_ALPHA_TEST);
            } else {
                tracker.onLegacyDisable(GL11.GL_ALPHA_TEST);
            }
            if (attribBlendEnableUnknown[idx]) {
                tracker.invalidateLegacyCapability(GL11.GL_BLEND);
            } else if (attribBlendEnabled[idx]) {
                tracker.onLegacyEnable(GL11.GL_BLEND);
            } else {
                tracker.onLegacyDisable(GL11.GL_BLEND);
            }
        }
        if ((mask & GL11.GL_COLOR_BUFFER_BIT) != 0) {
            if (attribAlphaFuncUnknown[idx]) {
                tracker.invalidateLegacyAlphaFunc();
            } else {
                tracker.onLegacyAlphaFunc(attribAlphaFunc[idx], attribAlphaRef[idx]);
            }
            if (attribBlendFuncUnknown[idx]) {
                tracker.invalidateLegacyBlendFunc();
            } else {
                tracker.onLegacyBlendFuncSeparate(
                        attribBlendSrcRgb[idx], attribBlendDstRgb[idx],
                        attribBlendSrcAlpha[idx], attribBlendDstAlpha[idx]);
            }
            if (attribBlendEquationUnknown[idx]) {
                tracker.invalidateLegacyBlendEquation();
            } else {
                tracker.onLegacyBlendEquationSeparate(attribBlendEqRgb[idx], attribBlendEqAlpha[idx]);
            }
            if (attribColorMaskUnknown[idx]) {
                tracker.invalidateLegacyColorMask();
            } else {
                tracker.onLegacyColorMask(
                        attribColorMaskRed[idx], attribColorMaskGreen[idx],
                        attribColorMaskBlue[idx], attribColorMaskAlpha[idx]);
            }
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT)) != 0) {
            if (attribStencilEnableUnknown[idx]) {
                tracker.invalidateLegacyCapability(GL11.GL_STENCIL_TEST);
            } else if (attribStencilEnabled[idx]) {
                tracker.onLegacyEnable(GL11.GL_STENCIL_TEST);
            } else {
                tracker.onLegacyDisable(GL11.GL_STENCIL_TEST);
            }
        }
        if ((mask & GL11.GL_STENCIL_BUFFER_BIT) != 0) {
            tracker.invalidateLegacyStencilParams();
            if (attribClearStencilUnknown[idx]) {
                tracker.invalidateLegacyClearStencil();
            } else {
                tracker.onLegacyClearStencil(attribClearStencil[idx]);
            }
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_SCISSOR_BIT)) != 0) {
            if (attribScissorEnableUnknown[idx]) {
                tracker.invalidateLegacyScissorEnabled();
            } else {
                tracker.onLegacyScissorEnabled(attribScissorEnabled[idx]);
            }
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_LIGHTING_BIT)) != 0) {
            lightingEnabled = attribLightingEnabled[idx];
            lightingKnown = attribLightingKnown[idx];
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_FOG_BIT)) != 0) {
            if (attribFog[idx]) {
                tracker.onLegacyEnable(GL11.GL_FOG);
            } else {
                tracker.onLegacyDisable(GL11.GL_FOG);
            }
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_TRANSFORM_BIT)) != 0) {
            clipPlaneEnabledMask = attribClipPlaneEnabledMask[idx];
            clipPlaneKnownMask = attribClipPlaneKnownMask[idx];
        }
        if ((mask & GL11.GL_TRANSFORM_BIT) != 0) {
            if (attribMatrixModeUnknown[idx]) {
                tracker.invalidateLegacyMatrixMode();
            } else {
                tracker.onLegacyMatrixMode(attribMatrixMode[idx]);
            }
        }
        if ((mask & GL11.GL_POLYGON_BIT) != 0) {
            polygonModeFront = attribPolygonModeFront[idx];
            polygonModeBack = attribPolygonModeBack[idx];
            polygonModeKnown = attribPolygonModeKnown[idx];
        }
        if ((mask & GL11.GL_LIST_BIT) != 0) {
            displayLists.restoreListBase(attribListBase[idx]);
        }
        if ((mask & (GL11.GL_ENABLE_BIT | GL11.GL_TEXTURE_BIT)) != 0) {
            final int enabledMask = attribTex2dEnabledMask[idx];
            final int knownMask = attribTex2dEnableKnownMask[idx];
            for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                final int bit = 1 << unit;
                if ((knownMask & bit) != 0) {
                    tracker.onLegacyTexture2dEnabled(unit, (enabledMask & bit) != 0);
                } else {
                    tracker.invalidateLegacyTexture2dEnable(unit);
                }
            }
            System.arraycopy(attribTexGenEnabledMask[idx], 0, texGenEnabledMask, 0, GlCapRegistry.TEX_GEN_COUNT);
            System.arraycopy(attribTexGenKnownMask[idx], 0, texGenKnownMask, 0, GlCapRegistry.TEX_GEN_COUNT);
        }
        if ((mask & GL11.GL_TEXTURE_BIT) != 0) {
            tracker.restoreLegacyTexEnvState(attribTexEnvNonDefaultMask[idx], attribTexEnvKnownMask[idx]);
            if (attribActiveTextureUnitUnknown[idx]) {
                tracker.invalidateLegacyActiveTextureUnit();
            } else {
                tracker.onLegacyActiveTexture(attribActiveTextureUnit[idx]);
            }
            final int boundKnownMask = attribBoundTex2dKnownMask[idx];
            final int[] savedBoundTex = attribBoundTex2d[idx];
            for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
                if ((boundKnownMask & (1 << unit)) != 0) {
                    tracker.onLegacyBindTexture2dUnit(unit, savedBoundTex[unit]);
                } else {
                    tracker.invalidateLegacyTexture2dUnit(unit);
                }
            }
        }
    }

    public void onUnknownExternalState() {
        Arrays.fill(textureMatrixIdentity, false);
        clipPlaneKnownMask = 0;
        Arrays.fill(texGenKnownMask, 0);
        polygonModeKnown = false;
        lightingKnown = false;
        tracker.invalidateLegacyUnknown();
    }

    public void onContextRecreated() {
        programPipeline = 0;
        Arrays.fill(textureMatrixIdentity, true);
        Arrays.fill(textureMatrixStackMask, 0L);
        Arrays.fill(textureMatrixDepth, 0);
        maxTexturePushes = DEFAULT_MAX_TEXTURE_STACK_DEPTH - 1;
        clipPlaneEnabledMask = 0;
        clipPlaneKnownMask = ALL_CLIP_PLANES_MASK;
        Arrays.fill(texGenEnabledMask, 0);
        Arrays.fill(texGenKnownMask, ALL_TEX_UNITS_MASK);
        polygonModeFront = GL11.GL_FILL;
        polygonModeBack = GL11.GL_FILL;
        polygonModeKnown = true;
        lightingEnabled = false;
        lightingKnown = true;
        clearTextureTargets();
        attribDepth = 0;
        maxAttribStackDepth = DEFAULT_MAX_ATTRIB_STACK;
        displayLists.reset(DEFAULT_MAX_ATTRIB_STACK);
        resetCompileExtras();
        tracker.onContextRecreated();
    }

}
