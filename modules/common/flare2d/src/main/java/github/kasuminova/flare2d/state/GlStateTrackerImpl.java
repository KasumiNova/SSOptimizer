package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.backend.GlBackend;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

import java.util.Arrays;
import java.util.Objects;

final class GlStateTrackerImpl implements GlStateTracker {

    private static final int ALL_UNITS_KNOWN_MASK = (1 << MAX_TRACKED_TEX_UNITS) - 1;
    private static final int NON_ZERO_UNITS_MASK  = ALL_UNITS_KNOWN_MASK & ~1;

    /**
     * 兼容域模板参数按组跟踪的已知位：front/back 的 func+ref+readMask、op、writeMask。
     */
    private static final int STENCIL_FUNC_KNOWN       = 1;
    private static final int STENCIL_FUNC_BACK_KNOWN  = 1 << 1;
    private static final int STENCIL_OP_KNOWN         = 1 << 2;
    private static final int STENCIL_OP_BACK_KNOWN    = 1 << 3;
    private static final int STENCIL_MASK_KNOWN       = 1 << 4;
    private static final int STENCIL_MASK_BACK_KNOWN  = 1 << 5;
    private static final int STENCIL_PARAMS_ALL_KNOWN = (1 << 6) - 1;

    // sso-audit:ignore-field-alignment
    private static final int DIRTY_PROGRAM                   = 1;
    private static final int DIRTY_VAO                       = 1 << 1;
    private static final int DIRTY_ARRAY_BUFFER              = 1 << 2;
    private static final int DIRTY_ACTIVE_TEX_UNIT           = 1 << 3;
    private static final int DIRTY_BLEND_ENABLE              = 1 << 4;
    private static final int DIRTY_BLEND_FUNC                = 1 << 5;
    private static final int DIRTY_BLEND_EQUATION            = 1 << 6;
    private static final int DIRTY_STENCIL_ENABLE            = 1 << 7;
    private static final int DIRTY_ALPHA_TEST_ENABLE         = 1 << 8;
    private static final int DIRTY_ALPHA_TEST_FUNC           = 1 << 9;
    private static final int DIRTY_COLOR_MASK                = 1 << 10;
    private static final int DIRTY_VAO0_ELEMENT_ARRAY_BUFFER = 1 << 11;
    private static final int DIRTY_STENCIL_PARAMS            = 1 << 12;
    private static final int DIRTY_CLIENT_ACTIVE_TEX_UNIT    = 1 << 13;

    private final GlBackend backend;

    private GlExecutionDomain domain = GlExecutionDomain.LEGACY;

    private int     legacyProgram;
    private boolean legacyProgramUnknown;
    private int     legacyVao;
    private boolean legacyVaoUnknown;
    private int     legacyArrayBuffer;
    private boolean legacyArrayBufferUnknown;
    private int     legacyVao0ElementArrayBuffer;
    private boolean legacyVao0ElementArrayBufferUnknown;
    private int     legacyDrawFramebuffer;
    private boolean legacyDrawFramebufferUnknown;
    private int     legacyReadFramebuffer;
    private boolean legacyReadFramebufferUnknown;
    private int     legacyUniformBuffer;
    private boolean legacyUniformBufferUnknown;
    private int     legacyShaderStorageBuffer;
    private boolean legacyShaderStorageBufferUnknown;
    private int     legacyActiveTextureUnit = GL13.GL_TEXTURE0;
    private boolean legacyActiveTextureUnitUnknown;

    // 初始标记为未知，首次进入现代域前最多回读一次驱动真实值建立基线，兼顾外部在初始化前修改客户端纹理单元的场景。
    private int     legacyClientActiveTextureUnit        = GL13.GL_TEXTURE0;
    private boolean legacyClientActiveTextureUnitUnknown = true;

    private final int[] legacyBoundTex2d           = new int[MAX_TRACKED_TEX_UNITS];
    private int         legacyBoundTex2dKnownMask  = ALL_UNITS_KNOWN_MASK;
    private int         legacyTex2dEnabledMask;
    private int         legacyTex2dEnableKnownMask = ALL_UNITS_KNOWN_MASK;

    private boolean legacyBlendEnabled;
    private boolean legacyBlendEnableUnknown;
    private int     legacyBlendSrcRgb   = GL11.GL_ONE;
    private int     legacyBlendDstRgb   = GL11.GL_ZERO;
    private int     legacyBlendSrcAlpha = GL11.GL_ONE;
    private int     legacyBlendDstAlpha = GL11.GL_ZERO;
    private boolean legacyBlendFuncUnknown;
    private int     legacyBlendEqRgb    = GL14.GL_FUNC_ADD;
    private int     legacyBlendEqAlpha  = GL14.GL_FUNC_ADD;
    private boolean legacyBlendEquationUnknown;

    private boolean legacyAlphaTestEnabled;
    private boolean legacyAlphaTestEnableUnknown;
    private int     legacyAlphaFunc = GL11.GL_ALWAYS;
    private float   legacyAlphaRef;
    private boolean legacyAlphaFuncUnknown;

    private boolean legacyStencilEnabled;
    private boolean legacyStencilEnableUnknown;
    private boolean legacyScissorEnabled;
    private boolean legacyScissorEnabledUnknown = true;
    private int     legacyClearStencil;
    private boolean legacyClearStencilUnknown   = true;
    private int     legacyStencilFunc           = GL11.GL_ALWAYS;
    private int     legacyStencilRef;
    private int     legacyStencilReadMask       = 0xFF;
    private int     legacyStencilWriteMask      = 0xFF;
    private int     legacyStencilFail           = GL11.GL_KEEP;
    private int     legacyStencilDepthFail      = GL11.GL_KEEP;
    private int     legacyStencilDepthPass      = GL11.GL_KEEP;
    private int     legacyStencilBackFunc       = GL11.GL_ALWAYS;
    private int     legacyStencilBackRef;
    private int     legacyStencilBackReadMask   = 0xFF;
    private int     legacyStencilBackWriteMask  = 0xFF;
    private int     legacyStencilBackFail       = GL11.GL_KEEP;
    private int     legacyStencilBackDepthFail  = GL11.GL_KEEP;
    private int     legacyStencilBackDepthPass  = GL11.GL_KEEP;
    private int     legacyStencilParamsKnownMask;

    private boolean legacyColorMaskRed   = true;
    private boolean legacyColorMaskGreen = true;
    private boolean legacyColorMaskBlue  = true;
    private boolean legacyColorMaskAlpha = true;
    private boolean legacyColorMaskUnknown;

    private boolean legacyFogEnabled;
    private int     legacyTexEnvNonDefaultMask;
    private int     legacyTexEnvKnownMask = ALL_UNITS_KNOWN_MASK;
    private int     legacyMatrixMode      = GL11.GL_MODELVIEW;
    private boolean legacyMatrixModeUnknown;

    private int     modernProgram;
    private boolean modernProgramKnown;
    private int     modernVao;
    private boolean modernVaoKnown;
    private int     modernArrayBuffer;
    private boolean modernArrayBufferKnown;
    private int     modernVao0ElementArrayBuffer;
    private boolean modernVao0ElementArrayBufferKnown;
    private int     modernActiveTextureUnit       = GL13.GL_TEXTURE0;
    private boolean modernActiveTextureUnitKnown;
    private int     modernClientActiveTextureUnit = GL13.GL_TEXTURE0;
    private boolean modernClientActiveTextureUnitKnown;

    private final int[] modernBoundTex2d = new int[MAX_TRACKED_TEX_UNITS];
    private int         modernBoundTex2dKnownMask;
    private int         modernTex2dEnabledMask;
    private int         modernTex2dEnableKnownMask;

    private boolean modernBlendEnabled;
    private boolean modernBlendEnableKnown;
    private int     modernBlendSrcRgb;
    private int     modernBlendDstRgb;
    private int     modernBlendSrcAlpha;
    private int     modernBlendDstAlpha;
    private boolean modernBlendFuncKnown;
    private int     modernBlendEqRgb;
    private int     modernBlendEqAlpha;
    private boolean modernBlendEquationKnown;

    private boolean modernAlphaTestEnabled;
    private boolean modernAlphaTestEnableKnown;
    private int     modernAlphaFunc;
    private float   modernAlphaRef;
    private boolean modernAlphaFuncKnown;

    private boolean modernStencilEnabled;
    private boolean modernStencilEnableKnown;
    private int     modernStencilFunc;
    private int     modernStencilRef;
    private int     modernStencilReadMask;
    private int     modernStencilWriteMask;
    private int     modernStencilFail;
    private int     modernStencilDepthFail;
    private int     modernStencilDepthPass;
    private int     modernStencilBackFunc;
    private int     modernStencilBackRef;
    private int     modernStencilBackReadMask;
    private int     modernStencilBackWriteMask;
    private int     modernStencilBackFail;
    private int     modernStencilBackDepthFail;
    private int     modernStencilBackDepthPass;
    private boolean modernStencilParamsKnown;

    private boolean modernColorMaskRed;
    private boolean modernColorMaskGreen;
    private boolean modernColorMaskBlue;
    private boolean modernColorMaskAlpha;
    private boolean modernColorMaskKnown;

    private final boolean[] colorMaskScratch = new boolean[4];

    private int  dirtyMask;
    private int  dirtyTexUnitMask;
    private int  dirtyTex2dEnableMask;
    private long legacyStencilTouchedEpoch = 1L;

    GlStateTrackerImpl(final GlBackend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    @Override
    public GlExecutionDomain domain() {
        return domain;
    }

    @Override
    public int availableTextureSlots(final int maxHardwareSlots) {
        final int limit = Math.min(MAX_TRACKED_TEX_UNITS, Math.max(1, maxHardwareSlots));
        for (int unit = 1; unit < limit; unit++) {
            if ((legacyBoundTex2dKnownMask & (1 << unit)) == 0) {
                return unit;
            }
        }
        return limit;
    }

    @Override
    public void enterModern(final int program,
                            final int vao,
                            final @Nullable BlendMode blend,
                            final @Nullable StencilMode stencil,
                            final @Nullable AlphaTestMode alphaTest,
                            final int @Nullable [] textures,
                            final int textureCount) {
        enterModern(
                program,
                vao,
                blend,
                stencil == null ? StencilState.INHERIT : StencilState.fromMode(stencil),
                null,
                alphaTest,
                textures,
                textureCount
        );
    }

    @Override
    public void enterModern(final int program,
                            final int vao,
                            final @Nullable BlendMode blend,
                            final @Nullable StencilState stencil,
                            final @Nullable ColorMask colorMask,
                            final @Nullable AlphaTestMode alphaTest,
                            final int @Nullable [] textures,
                            final int textureCount) {
        enterModern(program, vao, blend, stencil, -1, colorMask, alphaTest, textures, textureCount);
    }

    @Override
    public void enterModern(final int program,
                            final int vao,
                            final @Nullable BlendMode blend,
                            final @Nullable StencilState stencil,
                            final int stencilRefOverride,
                            final @Nullable ColorMask colorMask,
                            final @Nullable AlphaTestMode alphaTest,
                            final int @Nullable [] textures,
                            final int textureCount) {
        if (textureCount < 0 || textureCount > MAX_TRACKED_TEX_UNITS) {
            throw new IllegalArgumentException("textureCount 超出范围 [0, " + MAX_TRACKED_TEX_UNITS + "]: " + textureCount);
        }
        if (textureCount > 0) {
            Objects.requireNonNull(textures, "textures");
            if (textures.length < textureCount) {
                throw new IllegalArgumentException("textures 长度不足: " + textures.length + " < " + textureCount);
            }
        }

        transitionToModernIfNeeded();

        captureLegacyProgramIfUnknown();
        if (!modernProgramKnown || modernProgram != program) {
            backend.useProgram(program);
            modernProgram = program;
            modernProgramKnown = true;
            dirtyMask |= DIRTY_PROGRAM;
        }

        captureLegacyVaoIfUnknown();
        if (!modernVaoKnown || modernVao != vao) {
            backend.bindVertexArray(vao);
            modernVao = vao;
            modernVaoKnown = true;
            dirtyMask |= DIRTY_VAO;
        }

        if (blend != null) {
            applyModernBlend(blend);
        }

        applyModernStencil(stencil == null ? StencilState.INHERIT : stencil, stencilRefOverride);
        applyModernColorMask(colorMask);
        applyModernAlphaTest(alphaTest == null ? AlphaTestMode.INHERIT : alphaTest);

        if (textureCount > 0) {
            final int[] nonNullTextures = Objects.requireNonNull(textures);
            for (int unit = 0; unit < textureCount; unit++) {
                final int targetTexture = nonNullTextures[unit];
                final int bit = 1 << unit;
                captureLegacyTexture2dIfUnknown(unit);
                final boolean known = (modernBoundTex2dKnownMask & bit) != 0;
                if (!known || modernBoundTex2d[unit] != targetTexture) {
                    switchModernActiveTextureUnit(GL13.GL_TEXTURE0 + unit);
                    backend.bindTexture2d(targetTexture);
                    modernBoundTex2d[unit] = targetTexture;
                    modernBoundTex2dKnownMask |= bit;
                    dirtyTexUnitMask |= bit;
                }
            }
        }
    }

    private void switchModernActiveTextureUnit(final int glUnit) {
        captureLegacyActiveTextureUnitIfUnknown();
        if (!modernActiveTextureUnitKnown || modernActiveTextureUnit != glUnit) {
            backend.activeTexture(glUnit);
            modernActiveTextureUnit = glUnit;
            modernActiveTextureUnitKnown = true;
            dirtyMask |= DIRTY_ACTIVE_TEX_UNIT;
        }
    }

    private void applyModernBlend(final BlendMode blend) {
        captureLegacyBlendEnableIfUnknown();
        if (!modernBlendEnableKnown || modernBlendEnabled != blend.enabled()) {
            if (blend.enabled()) {
                backend.enable(GL11.GL_BLEND);
            } else {
                backend.disable(GL11.GL_BLEND);
            }
            modernBlendEnabled = blend.enabled();
            modernBlendEnableKnown = true;
            dirtyMask |= DIRTY_BLEND_ENABLE;
        }
        if (!blend.enabled()) {
            return;
        }
        captureLegacyBlendFuncIfUnknown();
        if (!modernBlendFuncKnown
                || modernBlendSrcRgb != blend.srcRgb()
                || modernBlendDstRgb != blend.dstRgb()
                || modernBlendSrcAlpha != blend.srcAlpha()
                || modernBlendDstAlpha != blend.dstAlpha()) {
            backend.blendFuncSeparate(blend.srcRgb(), blend.dstRgb(), blend.srcAlpha(), blend.dstAlpha());
            modernBlendSrcRgb = blend.srcRgb();
            modernBlendDstRgb = blend.dstRgb();
            modernBlendSrcAlpha = blend.srcAlpha();
            modernBlendDstAlpha = blend.dstAlpha();
            modernBlendFuncKnown = true;
            dirtyMask |= DIRTY_BLEND_FUNC;
        }
        if (blend.equationRgb() != BlendMode.INHERIT_EQUATION
                && blend.equationAlpha() != BlendMode.INHERIT_EQUATION) {
            captureLegacyBlendEquationIfUnknown();
            if (!modernBlendEquationKnown
                    || modernBlendEqRgb != blend.equationRgb()
                    || modernBlendEqAlpha != blend.equationAlpha()) {
                backend.blendEquationSeparate(blend.equationRgb(), blend.equationAlpha());
                modernBlendEqRgb = blend.equationRgb();
                modernBlendEqAlpha = blend.equationAlpha();
                modernBlendEquationKnown = true;
                dirtyMask |= DIRTY_BLEND_EQUATION;
            }
        } else if ((dirtyMask & DIRTY_BLEND_EQUATION) != 0) {
            if (!legacyBlendEquationUnknown) {
                if (!modernBlendEquationKnown
                        || modernBlendEqRgb != legacyBlendEqRgb
                        || modernBlendEqAlpha != legacyBlendEqAlpha) {
                    backend.blendEquationSeparate(legacyBlendEqRgb, legacyBlendEqAlpha);
                    modernBlendEqRgb = legacyBlendEqRgb;
                    modernBlendEqAlpha = legacyBlendEqAlpha;
                    modernBlendEquationKnown = true;
                }
            }
            dirtyMask &= ~DIRTY_BLEND_EQUATION;
        }
    }

    private void applyModernStencil(final StencilState stencil, final int stencilRefOverride) {
        final StencilMode mode = stencil.mode();
        if (mode == StencilMode.DISABLED) {
            captureLegacyStencilEnableIfUnknown();
            if (!modernStencilEnableKnown || modernStencilEnabled) {
                backend.disable(GL11.GL_STENCIL_TEST);
                modernStencilEnabled = false;
                modernStencilEnableKnown = true;
                dirtyMask |= DIRTY_STENCIL_ENABLE;
            }
            return;
        }
        if (mode == StencilMode.ENABLED) {
            captureLegacyStencilEnableIfUnknown();
            if (!modernStencilEnableKnown || !modernStencilEnabled) {
                backend.enable(GL11.GL_STENCIL_TEST);
                modernStencilEnabled = true;
                modernStencilEnableKnown = true;
                dirtyMask |= DIRTY_STENCIL_ENABLE;
            }
            if (stencil.overrideParameters()) {
                captureLegacyStencilParamsIfUnknown();
                final int func = stencil.func().glFunc();
                final int ref = stencilRefOverride >= 0 ? stencilRefOverride : stencil.ref();
                final int readMask = stencil.readMask();
                final int writeMask = stencil.writeMask();
                final int sfail = stencil.stencilFail().glOp();
                final int dpfail = stencil.depthFail().glOp();
                final int dppass = stencil.depthPass().glOp();
                if (!modernStencilParamsKnown
                        || modernStencilFunc != func
                        || modernStencilRef != ref
                        || modernStencilReadMask != readMask
                        || modernStencilBackFunc != func
                        || modernStencilBackRef != ref
                        || modernStencilBackReadMask != readMask) {
                    backend.stencilFunc(func, ref, readMask);
                    modernStencilFunc = func;
                    modernStencilRef = ref;
                    modernStencilReadMask = readMask;
                    modernStencilBackFunc = func;
                    modernStencilBackRef = ref;
                    modernStencilBackReadMask = readMask;
                    dirtyMask |= DIRTY_STENCIL_PARAMS;
                }
                if (!modernStencilParamsKnown
                        || modernStencilWriteMask != writeMask
                        || modernStencilBackWriteMask != writeMask) {
                    backend.stencilMask(writeMask);
                    modernStencilWriteMask = writeMask;
                    modernStencilBackWriteMask = writeMask;
                    dirtyMask |= DIRTY_STENCIL_PARAMS;
                }
                if (!modernStencilParamsKnown
                        || modernStencilFail != sfail
                        || modernStencilDepthFail != dpfail
                        || modernStencilDepthPass != dppass
                        || modernStencilBackFail != sfail
                        || modernStencilBackDepthFail != dpfail
                        || modernStencilBackDepthPass != dppass) {
                    backend.stencilOp(sfail, dpfail, dppass);
                    modernStencilFail = sfail;
                    modernStencilDepthFail = dpfail;
                    modernStencilDepthPass = dppass;
                    modernStencilBackFail = sfail;
                    modernStencilBackDepthFail = dpfail;
                    modernStencilBackDepthPass = dppass;
                    dirtyMask |= DIRTY_STENCIL_PARAMS;
                }
                modernStencilParamsKnown = true;
            }
            return;
        }
        if ((dirtyMask & DIRTY_STENCIL_ENABLE) != 0) {
            if (!legacyStencilEnableUnknown) {
                final boolean targetStencil = legacyStencilEnabled;
                if (!modernStencilEnableKnown || modernStencilEnabled != targetStencil) {
                    if (targetStencil) {
                        backend.enable(GL11.GL_STENCIL_TEST);
                    } else {
                        backend.disable(GL11.GL_STENCIL_TEST);
                    }
                    modernStencilEnabled = targetStencil;
                    modernStencilEnableKnown = true;
                }
            }
            dirtyMask &= ~DIRTY_STENCIL_ENABLE;
        }
        if ((dirtyMask & DIRTY_STENCIL_PARAMS) != 0) {
            if (legacyStencilParamsKnownFully()) {
                restoreStencilParamsTo(
                        legacyStencilFunc, legacyStencilRef, legacyStencilReadMask, legacyStencilWriteMask,
                        legacyStencilFail, legacyStencilDepthFail, legacyStencilDepthPass,
                        legacyStencilBackFunc, legacyStencilBackRef, legacyStencilBackReadMask, legacyStencilBackWriteMask,
                        legacyStencilBackFail, legacyStencilBackDepthFail, legacyStencilBackDepthPass
                );
            }
            dirtyMask &= ~DIRTY_STENCIL_PARAMS;
        }
    }

    private void restoreStencilParamsTo(final int frontFunc, final int frontRef, final int frontReadMask,
                                        final int frontWriteMask, final int frontFail, final int frontDepthFail,
                                        final int frontDepthPass,
                                        final int backFunc, final int backRef, final int backReadMask,
                                        final int backWriteMask, final int backFail, final int backDepthFail,
                                        final int backDepthPass) {
        if (frontFunc == backFunc && frontRef == backRef && frontReadMask == backReadMask) {
            if (!modernStencilParamsKnown
                    || modernStencilFunc != frontFunc || modernStencilRef != frontRef
                    || modernStencilReadMask != frontReadMask
                    || modernStencilBackFunc != backFunc || modernStencilBackRef != backRef
                    || modernStencilBackReadMask != backReadMask) {
                backend.stencilFunc(frontFunc, frontRef, frontReadMask);
                modernStencilFunc = frontFunc;
                modernStencilRef = frontRef;
                modernStencilReadMask = frontReadMask;
                modernStencilBackFunc = backFunc;
                modernStencilBackRef = backRef;
                modernStencilBackReadMask = backReadMask;
            }
        } else {
            if (!modernStencilParamsKnown
                    || modernStencilFunc != frontFunc || modernStencilRef != frontRef
                    || modernStencilReadMask != frontReadMask) {
                backend.stencilFuncSeparate(GL11.GL_FRONT, frontFunc, frontRef, frontReadMask);
                modernStencilFunc = frontFunc;
                modernStencilRef = frontRef;
                modernStencilReadMask = frontReadMask;
            }
            if (!modernStencilParamsKnown
                    || modernStencilBackFunc != backFunc || modernStencilBackRef != backRef
                    || modernStencilBackReadMask != backReadMask) {
                backend.stencilFuncSeparate(GL11.GL_BACK, backFunc, backRef, backReadMask);
                modernStencilBackFunc = backFunc;
                modernStencilBackRef = backRef;
                modernStencilBackReadMask = backReadMask;
            }
        }

        if (frontWriteMask == backWriteMask) {
            if (!modernStencilParamsKnown
                    || modernStencilWriteMask != frontWriteMask
                    || modernStencilBackWriteMask != backWriteMask) {
                backend.stencilMask(frontWriteMask);
                modernStencilWriteMask = frontWriteMask;
                modernStencilBackWriteMask = backWriteMask;
            }
        } else {
            if (!modernStencilParamsKnown || modernStencilWriteMask != frontWriteMask) {
                backend.stencilMaskSeparate(GL11.GL_FRONT, frontWriteMask);
                modernStencilWriteMask = frontWriteMask;
            }
            if (!modernStencilParamsKnown || modernStencilBackWriteMask != backWriteMask) {
                backend.stencilMaskSeparate(GL11.GL_BACK, backWriteMask);
                modernStencilBackWriteMask = backWriteMask;
            }
        }

        if (frontFail == backFail && frontDepthFail == backDepthFail && frontDepthPass == backDepthPass) {
            if (!modernStencilParamsKnown
                    || modernStencilFail != frontFail || modernStencilDepthFail != frontDepthFail
                    || modernStencilDepthPass != frontDepthPass
                    || modernStencilBackFail != backFail || modernStencilBackDepthFail != backDepthFail
                    || modernStencilBackDepthPass != backDepthPass) {
                backend.stencilOp(frontFail, frontDepthFail, frontDepthPass);
                modernStencilFail = frontFail;
                modernStencilDepthFail = frontDepthFail;
                modernStencilDepthPass = frontDepthPass;
                modernStencilBackFail = backFail;
                modernStencilBackDepthFail = backDepthFail;
                modernStencilBackDepthPass = backDepthPass;
            }
        } else {
            if (!modernStencilParamsKnown
                    || modernStencilFail != frontFail || modernStencilDepthFail != frontDepthFail
                    || modernStencilDepthPass != frontDepthPass) {
                backend.stencilOpSeparate(GL11.GL_FRONT, frontFail, frontDepthFail, frontDepthPass);
                modernStencilFail = frontFail;
                modernStencilDepthFail = frontDepthFail;
                modernStencilDepthPass = frontDepthPass;
            }
            if (!modernStencilParamsKnown
                    || modernStencilBackFail != backFail || modernStencilBackDepthFail != backDepthFail
                    || modernStencilBackDepthPass != backDepthPass) {
                backend.stencilOpSeparate(GL11.GL_BACK, backFail, backDepthFail, backDepthPass);
                modernStencilBackFail = backFail;
                modernStencilBackDepthFail = backDepthFail;
                modernStencilBackDepthPass = backDepthPass;
            }
        }
        modernStencilParamsKnown = true;
    }

    private boolean legacyStencilParamsKnownFully() {
        return legacyStencilParamsKnownMask == STENCIL_PARAMS_ALL_KNOWN;
    }

    private void captureLegacyStencilParamsIfUnknown() {
        if (legacyStencilParamsKnownFully()) {
            return;
        }
        if ((legacyStencilParamsKnownMask & STENCIL_FUNC_KNOWN) == 0) {
            legacyStencilFunc = backend.getInteger(GL11.GL_STENCIL_FUNC);
            legacyStencilRef = backend.getInteger(GL11.GL_STENCIL_REF);
            legacyStencilReadMask = backend.getInteger(GL11.GL_STENCIL_VALUE_MASK);
            legacyStencilParamsKnownMask |= STENCIL_FUNC_KNOWN;
        }
        if ((legacyStencilParamsKnownMask & STENCIL_FUNC_BACK_KNOWN) == 0) {
            legacyStencilBackFunc = backend.getInteger(GL20.GL_STENCIL_BACK_FUNC);
            legacyStencilBackRef = backend.getInteger(GL20.GL_STENCIL_BACK_REF);
            legacyStencilBackReadMask = backend.getInteger(GL20.GL_STENCIL_BACK_VALUE_MASK);
            legacyStencilParamsKnownMask |= STENCIL_FUNC_BACK_KNOWN;
        }
        if ((legacyStencilParamsKnownMask & STENCIL_OP_KNOWN) == 0) {
            legacyStencilFail = backend.getInteger(GL11.GL_STENCIL_FAIL);
            legacyStencilDepthFail = backend.getInteger(GL11.GL_STENCIL_PASS_DEPTH_FAIL);
            legacyStencilDepthPass = backend.getInteger(GL11.GL_STENCIL_PASS_DEPTH_PASS);
            legacyStencilParamsKnownMask |= STENCIL_OP_KNOWN;
        }
        if ((legacyStencilParamsKnownMask & STENCIL_OP_BACK_KNOWN) == 0) {
            legacyStencilBackFail = backend.getInteger(GL20.GL_STENCIL_BACK_FAIL);
            legacyStencilBackDepthFail = backend.getInteger(GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL);
            legacyStencilBackDepthPass = backend.getInteger(GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS);
            legacyStencilParamsKnownMask |= STENCIL_OP_BACK_KNOWN;
        }
        if ((legacyStencilParamsKnownMask & STENCIL_MASK_KNOWN) == 0) {
            legacyStencilWriteMask = backend.getInteger(GL11.GL_STENCIL_WRITEMASK);
            legacyStencilParamsKnownMask |= STENCIL_MASK_KNOWN;
        }
        if ((legacyStencilParamsKnownMask & STENCIL_MASK_BACK_KNOWN) == 0) {
            legacyStencilBackWriteMask = backend.getInteger(GL20.GL_STENCIL_BACK_WRITEMASK);
            legacyStencilParamsKnownMask |= STENCIL_MASK_BACK_KNOWN;
        }
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_STENCIL_PARAMS) == 0) {
            modernStencilFunc = legacyStencilFunc;
            modernStencilRef = legacyStencilRef;
            modernStencilReadMask = legacyStencilReadMask;
            modernStencilWriteMask = legacyStencilWriteMask;
            modernStencilFail = legacyStencilFail;
            modernStencilDepthFail = legacyStencilDepthFail;
            modernStencilDepthPass = legacyStencilDepthPass;
            modernStencilBackFunc = legacyStencilBackFunc;
            modernStencilBackRef = legacyStencilBackRef;
            modernStencilBackReadMask = legacyStencilBackReadMask;
            modernStencilBackWriteMask = legacyStencilBackWriteMask;
            modernStencilBackFail = legacyStencilBackFail;
            modernStencilBackDepthFail = legacyStencilBackDepthFail;
            modernStencilBackDepthPass = legacyStencilBackDepthPass;
            modernStencilParamsKnown = true;
        }
    }

    private void applyModernColorMask(final @Nullable ColorMask mask) {
        if (mask == null) {
            if ((dirtyMask & DIRTY_COLOR_MASK) != 0) {
                if (!legacyColorMaskUnknown) {
                    if (!modernColorMaskKnown
                            || modernColorMaskRed != legacyColorMaskRed
                            || modernColorMaskGreen != legacyColorMaskGreen
                            || modernColorMaskBlue != legacyColorMaskBlue
                            || modernColorMaskAlpha != legacyColorMaskAlpha) {
                        backend.colorMask(legacyColorMaskRed, legacyColorMaskGreen, legacyColorMaskBlue, legacyColorMaskAlpha);
                        modernColorMaskRed = legacyColorMaskRed;
                        modernColorMaskGreen = legacyColorMaskGreen;
                        modernColorMaskBlue = legacyColorMaskBlue;
                        modernColorMaskAlpha = legacyColorMaskAlpha;
                        modernColorMaskKnown = true;
                    }
                }
                dirtyMask &= ~DIRTY_COLOR_MASK;
            }
            return;
        }
        captureLegacyColorMaskIfUnknown();
        if (!modernColorMaskKnown
                || modernColorMaskRed != mask.red()
                || modernColorMaskGreen != mask.green()
                || modernColorMaskBlue != mask.blue()
                || modernColorMaskAlpha != mask.alpha()) {
            backend.colorMask(mask.red(), mask.green(), mask.blue(), mask.alpha());
            modernColorMaskRed = mask.red();
            modernColorMaskGreen = mask.green();
            modernColorMaskBlue = mask.blue();
            modernColorMaskAlpha = mask.alpha();
            modernColorMaskKnown = true;
            dirtyMask |= DIRTY_COLOR_MASK;
        }
    }

    private void applyModernAlphaTest(final AlphaTestMode alphaTest) {
        switch (alphaTest) {
            case DISABLED -> {
                captureLegacyAlphaTestEnableIfUnknown();
                if (!modernAlphaTestEnableKnown || modernAlphaTestEnabled) {
                    backend.disable(GL11.GL_ALPHA_TEST);
                    modernAlphaTestEnabled = false;
                    modernAlphaTestEnableKnown = true;
                    dirtyMask |= DIRTY_ALPHA_TEST_ENABLE;
                }
            }
            case NOT_EQUAL_ZERO -> {
                captureLegacyAlphaTestEnableIfUnknown();
                if (!modernAlphaTestEnableKnown || !modernAlphaTestEnabled) {
                    backend.enable(GL11.GL_ALPHA_TEST);
                    modernAlphaTestEnabled = true;
                    modernAlphaTestEnableKnown = true;
                    dirtyMask |= DIRTY_ALPHA_TEST_ENABLE;
                }
                captureLegacyAlphaFuncIfUnknown();
                if (!modernAlphaFuncKnown || modernAlphaFunc != GL11.GL_NOTEQUAL || modernAlphaRef != 0.0f) {
                    backend.alphaFunc(GL11.GL_NOTEQUAL, 0.0f);
                    modernAlphaFunc = GL11.GL_NOTEQUAL;
                    modernAlphaRef = 0.0f;
                    modernAlphaFuncKnown = true;
                    dirtyMask |= DIRTY_ALPHA_TEST_FUNC;
                }
            }
            case INHERIT -> {
                if ((dirtyMask & DIRTY_ALPHA_TEST_ENABLE) != 0) {
                    if (!legacyAlphaTestEnableUnknown) {
                        final boolean targetEnable = legacyAlphaTestEnabled;
                        if (!modernAlphaTestEnableKnown || modernAlphaTestEnabled != targetEnable) {
                            if (targetEnable) {
                                backend.enable(GL11.GL_ALPHA_TEST);
                            } else {
                                backend.disable(GL11.GL_ALPHA_TEST);
                            }
                            modernAlphaTestEnabled = targetEnable;
                            modernAlphaTestEnableKnown = true;
                        }
                    }
                    dirtyMask &= ~DIRTY_ALPHA_TEST_ENABLE;
                }
                if ((dirtyMask & DIRTY_ALPHA_TEST_FUNC) != 0) {
                    if (!legacyAlphaFuncUnknown) {
                        final int targetFunc = legacyAlphaFunc;
                        final float targetRef = legacyAlphaRef;
                        if (!modernAlphaFuncKnown || modernAlphaFunc != targetFunc || modernAlphaRef != targetRef) {
                            backend.alphaFunc(targetFunc, targetRef);
                            modernAlphaFunc = targetFunc;
                            modernAlphaRef = targetRef;
                            modernAlphaFuncKnown = true;
                        }
                    }
                    dirtyMask &= ~DIRTY_ALPHA_TEST_FUNC;
                }
            }
        }
    }

    @Override
    public void ensureLegacy() {
        if (domain == GlExecutionDomain.LEGACY) {
            return;
        }

        int remainingTex2dEnableUnits = dirtyTex2dEnableMask;
        while (remainingTex2dEnableUnits != 0) {
            final int unit = Integer.numberOfTrailingZeros(remainingTex2dEnableUnits);
            remainingTex2dEnableUnits &= (remainingTex2dEnableUnits - 1);
            final int bit = 1 << unit;
            final boolean legacyKnown = (legacyTex2dEnableKnownMask & bit) != 0;
            final boolean restoreEnabled = legacyKnown && (legacyTex2dEnabledMask & bit) != 0;
            final boolean modernKnown = (modernTex2dEnableKnownMask & bit) != 0;
            final boolean modernEnabled = (modernTex2dEnabledMask & bit) != 0;
            if (!modernKnown || modernEnabled != restoreEnabled) {
                switchModernActiveTextureUnit(GL13.GL_TEXTURE0 + unit);
                if (restoreEnabled) {
                    backend.enable(GL11.GL_TEXTURE_2D);
                    modernTex2dEnabledMask |= bit;
                } else {
                    backend.disable(GL11.GL_TEXTURE_2D);
                    modernTex2dEnabledMask &= ~bit;
                }
                modernTex2dEnableKnownMask |= bit;
            }
            if (!legacyKnown) {
                if (restoreEnabled) {
                    legacyTex2dEnabledMask |= bit;
                } else {
                    legacyTex2dEnabledMask &= ~bit;
                }
                legacyTex2dEnableKnownMask |= bit;
            }
        }

        int remainingTexUnits = dirtyTexUnitMask;
        while (remainingTexUnits != 0) {
            final int unit = Integer.numberOfTrailingZeros(remainingTexUnits);
            remainingTexUnits &= (remainingTexUnits - 1);
            final int bit = 1 << unit;
            final boolean legacyKnown = (legacyBoundTex2dKnownMask & bit) != 0;
            final int restoreTex = legacyKnown ? legacyBoundTex2d[unit] : 0;
            if ((modernBoundTex2dKnownMask & bit) == 0 || modernBoundTex2d[unit] != restoreTex) {
                switchModernActiveTextureUnit(GL13.GL_TEXTURE0 + unit);
                backend.bindTexture2d(restoreTex);
                modernBoundTex2d[unit] = restoreTex;
                modernBoundTex2dKnownMask |= bit;
            }
            if (!legacyKnown) {
                legacyBoundTex2d[unit] = restoreTex;
                legacyBoundTex2dKnownMask |= bit;
            }
        }

        if ((dirtyMask & DIRTY_ACTIVE_TEX_UNIT) != 0) {
            final int restoreActiveUnit = legacyActiveTextureUnitUnknown ? GL13.GL_TEXTURE0 : legacyActiveTextureUnit;
            if (!modernActiveTextureUnitKnown || modernActiveTextureUnit != restoreActiveUnit) {
                backend.activeTexture(restoreActiveUnit);
                modernActiveTextureUnit = restoreActiveUnit;
                modernActiveTextureUnitKnown = true;
            }
            if (legacyActiveTextureUnitUnknown) {
                legacyActiveTextureUnit = restoreActiveUnit;
                legacyActiveTextureUnitUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_CLIENT_ACTIVE_TEX_UNIT) != 0) {
            final int restoreClientUnit = legacyClientActiveTextureUnitUnknown ? GL13.GL_TEXTURE0 : legacyClientActiveTextureUnit;
            if (!modernClientActiveTextureUnitKnown || modernClientActiveTextureUnit != restoreClientUnit) {
                backend.clientActiveTexture(restoreClientUnit);
                modernClientActiveTextureUnit = restoreClientUnit;
                modernClientActiveTextureUnitKnown = true;
            }
            if (legacyClientActiveTextureUnitUnknown) {
                legacyClientActiveTextureUnit = restoreClientUnit;
                legacyClientActiveTextureUnitUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_VAO0_ELEMENT_ARRAY_BUFFER) != 0) {
            final int restoreElementBuffer = legacyVao0ElementArrayBufferUnknown ? 0 : legacyVao0ElementArrayBuffer;
            if (!modernVao0ElementArrayBufferKnown || modernVao0ElementArrayBuffer != restoreElementBuffer) {
                captureLegacyVaoIfUnknown();
                if (!modernVaoKnown || modernVao != 0) {
                    backend.bindVertexArray(0);
                    modernVao = 0;
                    modernVaoKnown = true;
                    dirtyMask |= DIRTY_VAO;
                }
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, restoreElementBuffer);
                modernVao0ElementArrayBuffer = restoreElementBuffer;
                modernVao0ElementArrayBufferKnown = true;
            }
            if (legacyVao0ElementArrayBufferUnknown) {
                legacyVao0ElementArrayBuffer = restoreElementBuffer;
                legacyVao0ElementArrayBufferUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_VAO) != 0) {
            final int restoreVao = legacyVaoUnknown ? 0 : legacyVao;
            if (!modernVaoKnown || modernVao != restoreVao) {
                backend.bindVertexArray(restoreVao);
                modernVao = restoreVao;
                modernVaoKnown = true;
            }
            if (legacyVaoUnknown) {
                legacyVao = restoreVao;
                legacyVaoUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_ARRAY_BUFFER) != 0) {
            final int restoreArrayBuffer = legacyArrayBufferUnknown ? 0 : legacyArrayBuffer;
            if (!modernArrayBufferKnown || modernArrayBuffer != restoreArrayBuffer) {
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, restoreArrayBuffer);
                modernArrayBuffer = restoreArrayBuffer;
                modernArrayBufferKnown = true;
            }
            if (legacyArrayBufferUnknown) {
                legacyArrayBuffer = restoreArrayBuffer;
                legacyArrayBufferUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_PROGRAM) != 0) {
            final int restoreProgram = legacyProgramUnknown ? 0 : legacyProgram;
            if (!modernProgramKnown || modernProgram != restoreProgram) {
                backend.useProgram(restoreProgram);
                modernProgram = restoreProgram;
                modernProgramKnown = true;
            }
            if (legacyProgramUnknown) {
                legacyProgram = restoreProgram;
                legacyProgramUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_BLEND_ENABLE) != 0) {
            final boolean restoreBlendEnabled = !legacyBlendEnableUnknown && legacyBlendEnabled;
            if (!modernBlendEnableKnown || modernBlendEnabled != restoreBlendEnabled) {
                if (restoreBlendEnabled) {
                    backend.enable(GL11.GL_BLEND);
                } else {
                    backend.disable(GL11.GL_BLEND);
                }
                modernBlendEnabled = restoreBlendEnabled;
                modernBlendEnableKnown = true;
            }
            if (legacyBlendEnableUnknown) {
                legacyBlendEnabled = restoreBlendEnabled;
                legacyBlendEnableUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_BLEND_FUNC) != 0) {
            final int restoreSrcRgb = legacyBlendFuncUnknown ? GL11.GL_ONE : legacyBlendSrcRgb;
            final int restoreDstRgb = legacyBlendFuncUnknown ? GL11.GL_ZERO : legacyBlendDstRgb;
            final int restoreSrcAlpha = legacyBlendFuncUnknown ? GL11.GL_ONE : legacyBlendSrcAlpha;
            final int restoreDstAlpha = legacyBlendFuncUnknown ? GL11.GL_ZERO : legacyBlendDstAlpha;
            if (!modernBlendFuncKnown
                    || modernBlendSrcRgb != restoreSrcRgb
                    || modernBlendDstRgb != restoreDstRgb
                    || modernBlendSrcAlpha != restoreSrcAlpha
                    || modernBlendDstAlpha != restoreDstAlpha) {
                backend.blendFuncSeparate(restoreSrcRgb, restoreDstRgb, restoreSrcAlpha, restoreDstAlpha);
                modernBlendSrcRgb = restoreSrcRgb;
                modernBlendDstRgb = restoreDstRgb;
                modernBlendSrcAlpha = restoreSrcAlpha;
                modernBlendDstAlpha = restoreDstAlpha;
                modernBlendFuncKnown = true;
            }
            if (legacyBlendFuncUnknown) {
                legacyBlendSrcRgb = restoreSrcRgb;
                legacyBlendDstRgb = restoreDstRgb;
                legacyBlendSrcAlpha = restoreSrcAlpha;
                legacyBlendDstAlpha = restoreDstAlpha;
                legacyBlendFuncUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_BLEND_EQUATION) != 0) {
            final int restoreEqRgb = legacyBlendEquationUnknown ? GL14.GL_FUNC_ADD : legacyBlendEqRgb;
            final int restoreEqAlpha = legacyBlendEquationUnknown ? GL14.GL_FUNC_ADD : legacyBlendEqAlpha;
            if (!modernBlendEquationKnown
                    || modernBlendEqRgb != restoreEqRgb
                    || modernBlendEqAlpha != restoreEqAlpha) {
                backend.blendEquationSeparate(restoreEqRgb, restoreEqAlpha);
                modernBlendEqRgb = restoreEqRgb;
                modernBlendEqAlpha = restoreEqAlpha;
                modernBlendEquationKnown = true;
            }
            if (legacyBlendEquationUnknown) {
                legacyBlendEqRgb = restoreEqRgb;
                legacyBlendEqAlpha = restoreEqAlpha;
                legacyBlendEquationUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_STENCIL_PARAMS) != 0) {
            final boolean funcKnown = (legacyStencilParamsKnownMask & STENCIL_FUNC_KNOWN) != 0;
            final boolean backFuncKnown = (legacyStencilParamsKnownMask & STENCIL_FUNC_BACK_KNOWN) != 0;
            final boolean opKnown = (legacyStencilParamsKnownMask & STENCIL_OP_KNOWN) != 0;
            final boolean backOpKnown = (legacyStencilParamsKnownMask & STENCIL_OP_BACK_KNOWN) != 0;
            final boolean maskKnown = (legacyStencilParamsKnownMask & STENCIL_MASK_KNOWN) != 0;
            final boolean backMaskKnown = (legacyStencilParamsKnownMask & STENCIL_MASK_BACK_KNOWN) != 0;
            final int restoreFunc = funcKnown ? legacyStencilFunc : GL11.GL_ALWAYS;
            final int restoreRef = funcKnown ? legacyStencilRef : 0;
            final int restoreReadMask = funcKnown ? legacyStencilReadMask : 0xFF;
            final int restoreWriteMask = maskKnown ? legacyStencilWriteMask : 0xFF;
            final int restoreFail = opKnown ? legacyStencilFail : GL11.GL_KEEP;
            final int restoreDepthFail = opKnown ? legacyStencilDepthFail : GL11.GL_KEEP;
            final int restoreDepthPass = opKnown ? legacyStencilDepthPass : GL11.GL_KEEP;
            final int restoreBackFunc = backFuncKnown ? legacyStencilBackFunc : GL11.GL_ALWAYS;
            final int restoreBackRef = backFuncKnown ? legacyStencilBackRef : 0;
            final int restoreBackReadMask = backFuncKnown ? legacyStencilBackReadMask : 0xFF;
            final int restoreBackWriteMask = backMaskKnown ? legacyStencilBackWriteMask : 0xFF;
            final int restoreBackFail = backOpKnown ? legacyStencilBackFail : GL11.GL_KEEP;
            final int restoreBackDepthFail = backOpKnown ? legacyStencilBackDepthFail : GL11.GL_KEEP;
            final int restoreBackDepthPass = backOpKnown ? legacyStencilBackDepthPass : GL11.GL_KEEP;
            restoreStencilParamsTo(
                    restoreFunc, restoreRef, restoreReadMask, restoreWriteMask,
                    restoreFail, restoreDepthFail, restoreDepthPass,
                    restoreBackFunc, restoreBackRef, restoreBackReadMask, restoreBackWriteMask,
                    restoreBackFail, restoreBackDepthFail, restoreBackDepthPass
            );
            legacyStencilFunc = restoreFunc;
            legacyStencilRef = restoreRef;
            legacyStencilReadMask = restoreReadMask;
            legacyStencilWriteMask = restoreWriteMask;
            legacyStencilFail = restoreFail;
            legacyStencilDepthFail = restoreDepthFail;
            legacyStencilDepthPass = restoreDepthPass;
            legacyStencilBackFunc = restoreBackFunc;
            legacyStencilBackRef = restoreBackRef;
            legacyStencilBackReadMask = restoreBackReadMask;
            legacyStencilBackWriteMask = restoreBackWriteMask;
            legacyStencilBackFail = restoreBackFail;
            legacyStencilBackDepthFail = restoreBackDepthFail;
            legacyStencilBackDepthPass = restoreBackDepthPass;
            legacyStencilParamsKnownMask = STENCIL_PARAMS_ALL_KNOWN;
        }

        if ((dirtyMask & DIRTY_STENCIL_ENABLE) != 0) {
            final boolean restoreStencil = !legacyStencilEnableUnknown && legacyStencilEnabled;
            if (!modernStencilEnableKnown || modernStencilEnabled != restoreStencil) {
                if (restoreStencil) {
                    backend.enable(GL11.GL_STENCIL_TEST);
                } else {
                    backend.disable(GL11.GL_STENCIL_TEST);
                }
                modernStencilEnabled = restoreStencil;
                modernStencilEnableKnown = true;
            }
            if (legacyStencilEnableUnknown) {
                legacyStencilEnabled = restoreStencil;
                legacyStencilEnableUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_ALPHA_TEST_ENABLE) != 0) {
            final boolean restoreAlphaTest = !legacyAlphaTestEnableUnknown && legacyAlphaTestEnabled;
            if (!modernAlphaTestEnableKnown || modernAlphaTestEnabled != restoreAlphaTest) {
                if (restoreAlphaTest) {
                    backend.enable(GL11.GL_ALPHA_TEST);
                } else {
                    backend.disable(GL11.GL_ALPHA_TEST);
                }
                modernAlphaTestEnabled = restoreAlphaTest;
                modernAlphaTestEnableKnown = true;
            }
            if (legacyAlphaTestEnableUnknown) {
                legacyAlphaTestEnabled = restoreAlphaTest;
                legacyAlphaTestEnableUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_ALPHA_TEST_FUNC) != 0) {
            final int restoreAlphaFunc = legacyAlphaFuncUnknown ? GL11.GL_ALWAYS : legacyAlphaFunc;
            final float restoreAlphaRef = legacyAlphaFuncUnknown ? 0.0f : legacyAlphaRef;
            if (!modernAlphaFuncKnown || modernAlphaFunc != restoreAlphaFunc || modernAlphaRef != restoreAlphaRef) {
                backend.alphaFunc(restoreAlphaFunc, restoreAlphaRef);
                modernAlphaFunc = restoreAlphaFunc;
                modernAlphaRef = restoreAlphaRef;
                modernAlphaFuncKnown = true;
            }
            if (legacyAlphaFuncUnknown) {
                legacyAlphaFunc = restoreAlphaFunc;
                legacyAlphaRef = restoreAlphaRef;
                legacyAlphaFuncUnknown = false;
            }
        }

        if ((dirtyMask & DIRTY_COLOR_MASK) != 0) {
            final boolean restoreRed = legacyColorMaskUnknown || legacyColorMaskRed;
            final boolean restoreGreen = legacyColorMaskUnknown || legacyColorMaskGreen;
            final boolean restoreBlue = legacyColorMaskUnknown || legacyColorMaskBlue;
            final boolean restoreAlpha = legacyColorMaskUnknown || legacyColorMaskAlpha;
            if (!modernColorMaskKnown
                    || modernColorMaskRed != restoreRed
                    || modernColorMaskGreen != restoreGreen
                    || modernColorMaskBlue != restoreBlue
                    || modernColorMaskAlpha != restoreAlpha) {
                backend.colorMask(restoreRed, restoreGreen, restoreBlue, restoreAlpha);
                modernColorMaskRed = restoreRed;
                modernColorMaskGreen = restoreGreen;
                modernColorMaskBlue = restoreBlue;
                modernColorMaskAlpha = restoreAlpha;
                modernColorMaskKnown = true;
            }
            if (legacyColorMaskUnknown) {
                legacyColorMaskRed = restoreRed;
                legacyColorMaskGreen = restoreGreen;
                legacyColorMaskBlue = restoreBlue;
                legacyColorMaskAlpha = restoreAlpha;
                legacyColorMaskUnknown = false;
            }
        }

        if (legacyStencilEnabled || legacyStencilEnableUnknown) {
            legacyStencilTouchedEpoch++;
        }
        dirtyMask = 0;
        dirtyTexUnitMask = 0;
        dirtyTex2dEnableMask = 0;
        domain = GlExecutionDomain.LEGACY;
    }

    @Override
    public void prepareModernStencilClear() {
        transitionToModernIfNeeded();
        captureLegacyStencilParamsIfUnknown();
        if (!modernStencilParamsKnown
                || modernStencilWriteMask != 0xFF
                || modernStencilBackWriteMask != 0xFF) {
            backend.stencilMask(0xFF);
            modernStencilWriteMask = 0xFF;
            modernStencilBackWriteMask = 0xFF;
            dirtyMask |= DIRTY_STENCIL_PARAMS;
        }
    }

    @Override
    public long legacyStencilTouchedEpoch() {
        return legacyStencilTouchedEpoch;
    }

    @Override
    public void onLegacyClearStencilBuffer() {
        legacyStencilTouchedEpoch++;
    }

    private void transitionToModernIfNeeded() {
        if (domain == GlExecutionDomain.MODERN) {
            return;
        }
        modernProgram = legacyProgram;
        modernProgramKnown = !legacyProgramUnknown;
        modernVao = legacyVao;
        modernVaoKnown = !legacyVaoUnknown;
        modernArrayBuffer = legacyArrayBuffer;
        modernArrayBufferKnown = !legacyArrayBufferUnknown;
        modernVao0ElementArrayBuffer = legacyVao0ElementArrayBuffer;
        modernVao0ElementArrayBufferKnown = !legacyVao0ElementArrayBufferUnknown;
        modernActiveTextureUnit = legacyActiveTextureUnit;
        modernActiveTextureUnitKnown = !legacyActiveTextureUnitUnknown;
        modernClientActiveTextureUnit = legacyClientActiveTextureUnit;
        modernClientActiveTextureUnitKnown = !legacyClientActiveTextureUnitUnknown;
        System.arraycopy(legacyBoundTex2d, 0, modernBoundTex2d, 0, MAX_TRACKED_TEX_UNITS);
        modernBoundTex2dKnownMask = legacyBoundTex2dKnownMask;
        modernTex2dEnabledMask = legacyTex2dEnabledMask;
        modernTex2dEnableKnownMask = legacyTex2dEnableKnownMask;

        modernBlendEnabled = legacyBlendEnabled;
        modernBlendEnableKnown = !legacyBlendEnableUnknown;
        modernBlendSrcRgb = legacyBlendSrcRgb;
        modernBlendDstRgb = legacyBlendDstRgb;
        modernBlendSrcAlpha = legacyBlendSrcAlpha;
        modernBlendDstAlpha = legacyBlendDstAlpha;
        modernBlendFuncKnown = !legacyBlendFuncUnknown;
        modernBlendEqRgb = legacyBlendEqRgb;
        modernBlendEqAlpha = legacyBlendEqAlpha;
        modernBlendEquationKnown = !legacyBlendEquationUnknown;

        modernAlphaTestEnabled = legacyAlphaTestEnabled;
        modernAlphaTestEnableKnown = !legacyAlphaTestEnableUnknown;
        modernAlphaFunc = legacyAlphaFunc;
        modernAlphaRef = legacyAlphaRef;
        modernAlphaFuncKnown = !legacyAlphaFuncUnknown;

        modernStencilEnabled = legacyStencilEnabled;
        modernStencilEnableKnown = !legacyStencilEnableUnknown;
        modernStencilFunc = legacyStencilFunc;
        modernStencilRef = legacyStencilRef;
        modernStencilReadMask = legacyStencilReadMask;
        modernStencilWriteMask = legacyStencilWriteMask;
        modernStencilFail = legacyStencilFail;
        modernStencilDepthFail = legacyStencilDepthFail;
        modernStencilDepthPass = legacyStencilDepthPass;
        modernStencilBackFunc = legacyStencilBackFunc;
        modernStencilBackRef = legacyStencilBackRef;
        modernStencilBackReadMask = legacyStencilBackReadMask;
        modernStencilBackWriteMask = legacyStencilBackWriteMask;
        modernStencilBackFail = legacyStencilBackFail;
        modernStencilBackDepthFail = legacyStencilBackDepthFail;
        modernStencilBackDepthPass = legacyStencilBackDepthPass;
        modernStencilParamsKnown = legacyStencilParamsKnownFully();

        modernColorMaskRed = legacyColorMaskRed;
        modernColorMaskGreen = legacyColorMaskGreen;
        modernColorMaskBlue = legacyColorMaskBlue;
        modernColorMaskAlpha = legacyColorMaskAlpha;
        modernColorMaskKnown = !legacyColorMaskUnknown;

        dirtyMask = 0;
        dirtyTexUnitMask = 0;
        dirtyTex2dEnableMask = 0;
        domain = GlExecutionDomain.MODERN;
    }

    @Override
    public void onModernProgramBound(final int program) {
        transitionToModernIfNeeded();
        modernProgram = program;
        modernProgramKnown = true;
        dirtyMask |= DIRTY_PROGRAM;
    }

    @Override
    public void onModernVaoBound(final int vao) {
        transitionToModernIfNeeded();
        modernVao = vao;
        modernVaoKnown = true;
        dirtyMask |= DIRTY_VAO;
    }

    @Override
    public void onModernArrayBufferBound(final int buffer) {
        transitionToModernIfNeeded();
        modernArrayBuffer = buffer;
        modernArrayBufferKnown = true;
        dirtyMask |= DIRTY_ARRAY_BUFFER;
    }

    @Override
    public void onModernVao0ElementArrayBufferBound(final int buffer) {
        transitionToModernIfNeeded();
        modernVao0ElementArrayBuffer = buffer;
        modernVao0ElementArrayBufferKnown = true;
        dirtyMask |= DIRTY_VAO0_ELEMENT_ARRAY_BUFFER;
    }

    @Override
    public void setModernVao(final int vao) {
        transitionToModernIfNeeded();
        captureLegacyVaoIfUnknown();
        if (!modernVaoKnown || modernVao != vao) {
            backend.bindVertexArray(vao);
            modernVao = vao;
            modernVaoKnown = true;
            dirtyMask |= DIRTY_VAO;
        }
    }

    @Override
    public void setModernActiveTextureUnit(final int textureUnit) {
        transitionToModernIfNeeded();
        switchModernActiveTextureUnit(textureUnit);
    }

    @Override
    public void setModernClientActiveTextureUnit(final int textureUnit) {
        transitionToModernIfNeeded();
        captureLegacyClientActiveTextureUnitIfUnknown();
        if (!modernClientActiveTextureUnitKnown || modernClientActiveTextureUnit != textureUnit) {
            backend.clientActiveTexture(textureUnit);
            modernClientActiveTextureUnit = textureUnit;
            modernClientActiveTextureUnitKnown = true;
            dirtyMask |= DIRTY_CLIENT_ACTIVE_TEX_UNIT;
        }
    }

    @Override
    public void setModernTexture2dEnabled(final int unit, final boolean enabled) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            throw new IndexOutOfBoundsException("纹理单元越界: " + unit);
        }
        transitionToModernIfNeeded();
        captureLegacyTexture2dEnableIfUnknown(unit);
        final int bit = 1 << unit;
        final boolean known = (modernTex2dEnableKnownMask & bit) != 0;
        final boolean current = (modernTex2dEnabledMask & bit) != 0;
        if (!known || current != enabled) {
            switchModernActiveTextureUnit(GL13.GL_TEXTURE0 + unit);
            if (enabled) {
                backend.enable(GL11.GL_TEXTURE_2D);
                modernTex2dEnabledMask |= bit;
            } else {
                backend.disable(GL11.GL_TEXTURE_2D);
                modernTex2dEnabledMask &= ~bit;
            }
            modernTex2dEnableKnownMask |= bit;
            dirtyTex2dEnableMask |= bit;
        }
    }

    @Override
    public void setModernBlend(final BlendMode blend) {
        Objects.requireNonNull(blend, "blend");
        transitionToModernIfNeeded();
        applyModernBlend(blend);
    }

    @Override
    public void onModernTexture2dBound(final int unit, final int textureId) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            throw new IndexOutOfBoundsException("纹理单元越界: " + unit);
        }
        transitionToModernIfNeeded();
        final int bit = 1 << unit;
        modernBoundTex2d[unit] = textureId;
        modernBoundTex2dKnownMask |= bit;
        dirtyTexUnitMask |= bit;
    }

    @Override
    public void invalidateModernTexture2d(final int unit) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            throw new IndexOutOfBoundsException("纹理单元越界: " + unit);
        }
        transitionToModernIfNeeded();
        final int bit = 1 << unit;
        modernBoundTex2dKnownMask &= ~bit;
        dirtyTexUnitMask |= bit;
    }

    @Override
    public void invalidateModernVao0Buffers() {
        transitionToModernIfNeeded();
        modernArrayBufferKnown = false;
        modernVao0ElementArrayBufferKnown = false;
        dirtyMask |= DIRTY_ARRAY_BUFFER | DIRTY_VAO0_ELEMENT_ARRAY_BUFFER;
    }

    @Override
    public void invalidateModernBindings() {
        transitionToModernIfNeeded();
        modernProgramKnown = false;
        modernVaoKnown = false;
        modernArrayBufferKnown = false;
        dirtyMask |= DIRTY_PROGRAM | DIRTY_VAO | DIRTY_ARRAY_BUFFER;
    }

    @Override
    public void onModernColorMaskChanged(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        transitionToModernIfNeeded();
        modernColorMaskRed = red;
        modernColorMaskGreen = green;
        modernColorMaskBlue = blue;
        modernColorMaskAlpha = alpha;
        modernColorMaskKnown = true;
        dirtyMask |= DIRTY_COLOR_MASK;
    }

    @Override
    public void captureLegacyProgramIfUnknown() {
        if (!legacyProgramUnknown) {
            return;
        }
        final int actual = backend.getInteger(org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM);
        legacyProgram = actual;
        legacyProgramUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_PROGRAM) == 0) {
            modernProgram = actual;
            modernProgramKnown = true;
        }
    }

    @Override
    public void captureLegacyVaoIfUnknown() {
        if (!legacyVaoUnknown) {
            return;
        }
        final int actual = backend.getInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        legacyVao = actual;
        legacyVaoUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_VAO) == 0) {
            modernVao = actual;
            modernVaoKnown = true;
        }
    }

    @Override
    public void captureLegacyArrayBufferIfUnknown() {
        if (!legacyArrayBufferUnknown) {
            return;
        }
        final int actual = backend.getInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        legacyArrayBuffer = actual;
        legacyArrayBufferUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_ARRAY_BUFFER) == 0) {
            modernArrayBuffer = actual;
            modernArrayBufferKnown = true;
        }
    }

    @Override
    public void captureLegacyVao0ElementArrayBufferIfUnknown() {
        if (!legacyVao0ElementArrayBufferUnknown) {
            return;
        }
        captureLegacyVaoIfUnknown();
        final int currentVao = (domain == GlExecutionDomain.MODERN && modernVaoKnown)
                ? modernVao
                : legacyVao;
        final boolean switchedVao = currentVao != 0;
        if (switchedVao) {
            backend.bindVertexArray(0);
        }
        final int actual;
        try {
            actual = backend.getInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        } finally {
            if (switchedVao) {
                backend.bindVertexArray(currentVao);
            }
        }
        legacyVao0ElementArrayBuffer = actual;
        legacyVao0ElementArrayBufferUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_VAO0_ELEMENT_ARRAY_BUFFER) == 0) {
            modernVao0ElementArrayBuffer = actual;
            modernVao0ElementArrayBufferKnown = true;
        }
    }

    @Override
    public void captureLegacyTexture2dIfUnknown(final int unit) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            throw new IndexOutOfBoundsException("纹理单元越界: " + unit);
        }
        final int bit = 1 << unit;
        if ((legacyBoundTex2dKnownMask & bit) != 0) {
            return;
        }
        captureLegacyActiveTextureUnitIfUnknown();
        final int currentUnit = (domain == GlExecutionDomain.MODERN && modernActiveTextureUnitKnown)
                ? modernActiveTextureUnit
                : legacyActiveTextureUnit;
        final int targetUnit = GL13.GL_TEXTURE0 + unit;
        final boolean switchedUnit = currentUnit != targetUnit;
        if (switchedUnit) {
            backend.activeTexture(targetUnit);
        }
        final int actual;
        try {
            actual = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        } finally {
            if (switchedUnit) {
                backend.activeTexture(currentUnit);
            }
        }
        legacyBoundTex2d[unit] = actual;
        legacyBoundTex2dKnownMask |= bit;
        if (domain == GlExecutionDomain.MODERN && (dirtyTexUnitMask & bit) == 0) {
            modernBoundTex2d[unit] = actual;
            modernBoundTex2dKnownMask |= bit;
        }
    }

    @Override
    public void captureLegacyColorMaskIfUnknown() {
        if (!legacyColorMaskUnknown) {
            return;
        }
        backend.getBooleanv(GL11.GL_COLOR_WRITEMASK, colorMaskScratch);
        legacyColorMaskRed = colorMaskScratch[0];
        legacyColorMaskGreen = colorMaskScratch[1];
        legacyColorMaskBlue = colorMaskScratch[2];
        legacyColorMaskAlpha = colorMaskScratch[3];
        legacyColorMaskUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_COLOR_MASK) == 0) {
            modernColorMaskRed = legacyColorMaskRed;
            modernColorMaskGreen = legacyColorMaskGreen;
            modernColorMaskBlue = legacyColorMaskBlue;
            modernColorMaskAlpha = legacyColorMaskAlpha;
            modernColorMaskKnown = true;
        }
    }

    private void captureLegacyActiveTextureUnitIfUnknown() {
        if (!legacyActiveTextureUnitUnknown) {
            return;
        }
        final int actual = backend.getInteger(GL13.GL_ACTIVE_TEXTURE);
        legacyActiveTextureUnit = actual;
        legacyActiveTextureUnitUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_ACTIVE_TEX_UNIT) == 0) {
            modernActiveTextureUnit = actual;
            modernActiveTextureUnitKnown = true;
        }
    }

    private void captureLegacyClientActiveTextureUnitIfUnknown() {
        if (!legacyClientActiveTextureUnitUnknown) {
            return;
        }
        final int queried = backend.getInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        final int actual = queried != 0 ? queried : GL13.GL_TEXTURE0;
        legacyClientActiveTextureUnit = actual;
        legacyClientActiveTextureUnitUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_CLIENT_ACTIVE_TEX_UNIT) == 0) {
            modernClientActiveTextureUnit = actual;
            modernClientActiveTextureUnitKnown = true;
        }
    }

    private void captureLegacyTexture2dEnableIfUnknown(final int unit) {
        final int bit = 1 << unit;
        if ((legacyTex2dEnableKnownMask & bit) != 0) {
            return;
        }
        switchModernActiveTextureUnit(GL13.GL_TEXTURE0 + unit);
        final boolean actual = backend.isEnabled(GL11.GL_TEXTURE_2D);
        if (actual) {
            legacyTex2dEnabledMask |= bit;
        } else {
            legacyTex2dEnabledMask &= ~bit;
        }
        legacyTex2dEnableKnownMask |= bit;
        if ((dirtyTex2dEnableMask & bit) == 0) {
            if (actual) {
                modernTex2dEnabledMask |= bit;
            } else {
                modernTex2dEnabledMask &= ~bit;
            }
            modernTex2dEnableKnownMask |= bit;
        }
    }

    private void captureLegacyBlendEnableIfUnknown() {
        if (!legacyBlendEnableUnknown) {
            return;
        }
        final boolean actual = backend.isEnabled(GL11.GL_BLEND);
        legacyBlendEnabled = actual;
        legacyBlendEnableUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_BLEND_ENABLE) == 0) {
            modernBlendEnabled = actual;
            modernBlendEnableKnown = true;
        }
    }

    private void captureLegacyBlendFuncIfUnknown() {
        if (!legacyBlendFuncUnknown) {
            return;
        }
        legacyBlendSrcRgb = backend.getInteger(GL14.GL_BLEND_SRC_RGB);
        legacyBlendDstRgb = backend.getInteger(GL14.GL_BLEND_DST_RGB);
        legacyBlendSrcAlpha = backend.getInteger(GL14.GL_BLEND_SRC_ALPHA);
        legacyBlendDstAlpha = backend.getInteger(GL14.GL_BLEND_DST_ALPHA);
        legacyBlendFuncUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_BLEND_FUNC) == 0) {
            modernBlendSrcRgb = legacyBlendSrcRgb;
            modernBlendDstRgb = legacyBlendDstRgb;
            modernBlendSrcAlpha = legacyBlendSrcAlpha;
            modernBlendDstAlpha = legacyBlendDstAlpha;
            modernBlendFuncKnown = true;
        }
    }

    private void captureLegacyBlendEquationIfUnknown() {
        if (!legacyBlendEquationUnknown) {
            return;
        }
        legacyBlendEqRgb = backend.getInteger(org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_RGB);
        legacyBlendEqAlpha = backend.getInteger(org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_ALPHA);
        legacyBlendEquationUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_BLEND_EQUATION) == 0) {
            modernBlendEqRgb = legacyBlendEqRgb;
            modernBlendEqAlpha = legacyBlendEqAlpha;
            modernBlendEquationKnown = true;
        }
    }

    private void captureLegacyStencilEnableIfUnknown() {
        if (!legacyStencilEnableUnknown) {
            return;
        }
        final boolean actual = backend.isEnabled(GL11.GL_STENCIL_TEST);
        legacyStencilEnabled = actual;
        legacyStencilEnableUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_STENCIL_ENABLE) == 0) {
            modernStencilEnabled = actual;
            modernStencilEnableKnown = true;
        }
    }

    private void captureLegacyAlphaTestEnableIfUnknown() {
        if (!legacyAlphaTestEnableUnknown) {
            return;
        }
        final boolean actual = backend.isEnabled(GL11.GL_ALPHA_TEST);
        legacyAlphaTestEnabled = actual;
        legacyAlphaTestEnableUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_ALPHA_TEST_ENABLE) == 0) {
            modernAlphaTestEnabled = actual;
            modernAlphaTestEnableKnown = true;
        }
    }

    private void captureLegacyAlphaFuncIfUnknown() {
        if (!legacyAlphaFuncUnknown) {
            return;
        }
        legacyAlphaFunc = backend.getInteger(GL11.GL_ALPHA_TEST_FUNC);
        legacyAlphaRef = backend.getFloat(GL11.GL_ALPHA_TEST_REF);
        legacyAlphaFuncUnknown = false;
        if (domain == GlExecutionDomain.MODERN && (dirtyMask & DIRTY_ALPHA_TEST_FUNC) == 0) {
            modernAlphaFunc = legacyAlphaFunc;
            modernAlphaRef = legacyAlphaRef;
            modernAlphaFuncKnown = true;
        }
    }

    @Override
    public boolean hasDirtyModernState() {
        return dirtyMask != 0 || dirtyTexUnitMask != 0 || dirtyTex2dEnableMask != 0;
    }

    @Override
    public void onLegacyUseProgram(final int program) {
        legacyProgram = program;
        legacyProgramUnknown = false;
    }

    @Override
    public void onLegacyBindVao(final int vao) {
        legacyVao = vao;
        legacyVaoUnknown = false;
    }

    @Override
    public void onLegacyDeleteVao(final int vao) {
        if (vao != 0 && !legacyVaoUnknown && legacyVao == vao) {
            legacyVao = 0;
        }
    }

    @Override
    public void onLegacyBindBuffer(final int target, final int buffer) {
        if (target == GL15.GL_ARRAY_BUFFER) {
            legacyArrayBuffer = buffer;
            legacyArrayBufferUnknown = false;
        } else if (target == GL15.GL_ELEMENT_ARRAY_BUFFER && !legacyVaoUnknown && legacyVao == 0) {
            legacyVao0ElementArrayBuffer = buffer;
            legacyVao0ElementArrayBufferUnknown = false;
        } else if (target == GL31.GL_UNIFORM_BUFFER) {
            legacyUniformBuffer = buffer;
            legacyUniformBufferUnknown = false;
        } else if (target == GL43.GL_SHADER_STORAGE_BUFFER) {
            legacyShaderStorageBuffer = buffer;
            legacyShaderStorageBufferUnknown = false;
        }
    }

    @Override
    public void onLegacyDeleteBuffer(final int buffer) {
        if (buffer == 0) {
            return;
        }
        if (!legacyArrayBufferUnknown && legacyArrayBuffer == buffer) {
            legacyArrayBuffer = 0;
        }
        if (!legacyVao0ElementArrayBufferUnknown && legacyVao0ElementArrayBuffer == buffer) {
            legacyVao0ElementArrayBuffer = 0;
        }
        if (!legacyUniformBufferUnknown && legacyUniformBuffer == buffer) {
            legacyUniformBuffer = 0;
        }
        if (!legacyShaderStorageBufferUnknown && legacyShaderStorageBuffer == buffer) {
            legacyShaderStorageBuffer = 0;
        }
    }

    @Override
    public void onLegacyBindFramebuffer(final int target, final int framebuffer) {
        if (target == GL30.GL_FRAMEBUFFER) {
            legacyDrawFramebuffer = framebuffer;
            legacyDrawFramebufferUnknown = false;
            legacyReadFramebuffer = framebuffer;
            legacyReadFramebufferUnknown = false;
            legacyStencilTouchedEpoch++;
        } else if (target == GL30.GL_DRAW_FRAMEBUFFER) {
            legacyDrawFramebuffer = framebuffer;
            legacyDrawFramebufferUnknown = false;
            legacyStencilTouchedEpoch++;
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            legacyReadFramebuffer = framebuffer;
            legacyReadFramebufferUnknown = false;
        }
    }

    @Override
    public void onLegacyDeleteFramebuffer(final int framebuffer) {
        if (framebuffer == 0) {
            return;
        }
        if (!legacyDrawFramebufferUnknown && legacyDrawFramebuffer == framebuffer) {
            legacyDrawFramebuffer = 0;
        }
        if (!legacyReadFramebufferUnknown && legacyReadFramebuffer == framebuffer) {
            legacyReadFramebuffer = 0;
        }
    }

    @Override
    public void onLegacyActiveTexture(final int textureUnit) {
        legacyActiveTextureUnit = textureUnit;
        legacyActiveTextureUnitUnknown = false;
    }

    @Override
    public void onLegacyClientActiveTexture(final int textureUnit) {
        legacyClientActiveTextureUnit = textureUnit;
        legacyClientActiveTextureUnitUnknown = false;
        if (domain == GlExecutionDomain.MODERN
                && (!modernClientActiveTextureUnitKnown || modernClientActiveTextureUnit != textureUnit)) {
            dirtyMask |= DIRTY_CLIENT_ACTIVE_TEX_UNIT;
        }
    }

    @Override
    public void onLegacyBindTexture2d(final int textureId) {
        if (legacyActiveTextureUnitUnknown) {
            legacyBoundTex2dKnownMask = 0;
            return;
        }
        final int unit = legacyActiveTextureUnit - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            onLegacyBindTexture2dUnit(unit, textureId);
        }
    }

    @Override
    public void onLegacyBindTexture2dUnit(final int unit, final int textureId) {
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            final int bit = 1 << unit;
            legacyBoundTex2d[unit] = textureId;
            legacyBoundTex2dKnownMask |= bit;
            if (domain == GlExecutionDomain.MODERN
                    && ((modernBoundTex2dKnownMask & bit) == 0 || modernBoundTex2d[unit] != textureId)) {
                dirtyTexUnitMask |= bit;
            }
        }
    }

    @Override
    public void onLegacyDeleteTexture2d(final int textureId) {
        if (textureId <= 0) {
            return;
        }
        for (int unit = 0; unit < MAX_TRACKED_TEX_UNITS; unit++) {
            final int bit = 1 << unit;
            if ((legacyBoundTex2dKnownMask & bit) != 0 && legacyBoundTex2d[unit] == textureId) {
                legacyBoundTex2d[unit] = 0;
            }
            if (domain == GlExecutionDomain.MODERN
                    && (modernBoundTex2dKnownMask & bit) != 0
                    && modernBoundTex2d[unit] == textureId) {
                modernBoundTex2d[unit] = 0;
            }
        }
    }

    @Override
    public void onLegacyBlendFunc(final int sfactor, final int dfactor) {
        onLegacyBlendFuncSeparate(sfactor, dfactor, sfactor, dfactor);
    }

    @Override
    public void onLegacyBlendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        legacyBlendSrcRgb = srcRgb;
        legacyBlendDstRgb = dstRgb;
        legacyBlendSrcAlpha = srcAlpha;
        legacyBlendDstAlpha = dstAlpha;
        legacyBlendFuncUnknown = false;
        if (domain == GlExecutionDomain.MODERN
                && (!modernBlendFuncKnown
                        || modernBlendSrcRgb != srcRgb
                        || modernBlendDstRgb != dstRgb
                        || modernBlendSrcAlpha != srcAlpha
                        || modernBlendDstAlpha != dstAlpha)) {
            dirtyMask |= DIRTY_BLEND_FUNC;
        }
    }

    @Override
    public void onLegacyBlendEquation(final int mode) {
        onLegacyBlendEquationSeparate(mode, mode);
    }

    @Override
    public void onLegacyBlendEquationSeparate(final int modeRgb, final int modeAlpha) {
        legacyBlendEqRgb = modeRgb;
        legacyBlendEqAlpha = modeAlpha;
        legacyBlendEquationUnknown = false;
        if (domain == GlExecutionDomain.MODERN
                && (!modernBlendEquationKnown
                        || modernBlendEqRgb != modeRgb
                        || modernBlendEqAlpha != modeAlpha)) {
            dirtyMask |= DIRTY_BLEND_EQUATION;
        }
    }

    @Override
    public void onLegacyEnable(final int capability) {
        if (capability == GL11.GL_BLEND) {
            legacyBlendEnabled = true;
            legacyBlendEnableUnknown = false;
            if (domain == GlExecutionDomain.MODERN && (!modernBlendEnableKnown || !modernBlendEnabled)) {
                dirtyMask |= DIRTY_BLEND_ENABLE;
            }
        } else if (capability == GL11.GL_ALPHA_TEST) {
            legacyAlphaTestEnabled = true;
            legacyAlphaTestEnableUnknown = false;
            if (domain == GlExecutionDomain.MODERN && (!modernAlphaTestEnableKnown || !modernAlphaTestEnabled)) {
                dirtyMask |= DIRTY_ALPHA_TEST_ENABLE;
            }
        } else if (capability == GL11.GL_STENCIL_TEST) {
            legacyStencilEnabled = true;
            legacyStencilEnableUnknown = false;
            legacyStencilTouchedEpoch++;
            if (domain == GlExecutionDomain.MODERN && (!modernStencilEnableKnown || !modernStencilEnabled)) {
                dirtyMask |= DIRTY_STENCIL_ENABLE;
            }
        } else if (capability == GL11.GL_SCISSOR_TEST) {
            legacyScissorEnabled = true;
            legacyScissorEnabledUnknown = false;
        } else if (capability == GL11.GL_FOG) {
            legacyFogEnabled = true;
        } else if (capability == GL11.GL_TEXTURE_2D) {
            if (legacyActiveTextureUnitUnknown) {
                legacyTex2dEnableKnownMask = 0;
                return;
            }
            final int unit = legacyActiveTextureUnit - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                onLegacyTexture2dEnabled(unit, true);
            } else {
                legacyTex2dEnableKnownMask &= 1;
            }
        }
    }

    @Override
    public void onLegacyDisable(final int capability) {
        if (capability == GL11.GL_BLEND) {
            legacyBlendEnabled = false;
            legacyBlendEnableUnknown = false;
            if (domain == GlExecutionDomain.MODERN && (!modernBlendEnableKnown || modernBlendEnabled)) {
                dirtyMask |= DIRTY_BLEND_ENABLE;
            }
        } else if (capability == GL11.GL_ALPHA_TEST) {
            legacyAlphaTestEnabled = false;
            legacyAlphaTestEnableUnknown = false;
            if (domain == GlExecutionDomain.MODERN && (!modernAlphaTestEnableKnown || modernAlphaTestEnabled)) {
                dirtyMask |= DIRTY_ALPHA_TEST_ENABLE;
            }
        } else if (capability == GL11.GL_STENCIL_TEST) {
            legacyStencilEnabled = false;
            legacyStencilEnableUnknown = false;
            if (domain == GlExecutionDomain.MODERN && (!modernStencilEnableKnown || modernStencilEnabled)) {
                dirtyMask |= DIRTY_STENCIL_ENABLE;
            }
        } else if (capability == GL11.GL_SCISSOR_TEST) {
            legacyScissorEnabled = false;
            legacyScissorEnabledUnknown = false;
        } else if (capability == GL11.GL_FOG) {
            legacyFogEnabled = false;
        } else if (capability == GL11.GL_TEXTURE_2D) {
            if (legacyActiveTextureUnitUnknown) {
                legacyTex2dEnableKnownMask = 0;
                return;
            }
            final int unit = legacyActiveTextureUnit - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                onLegacyTexture2dEnabled(unit, false);
            } else {
                legacyTex2dEnableKnownMask &= 1;
            }
        }
    }

    @Override
    public void onLegacyTexture2dEnabled(final int unit, final boolean enabled) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            return;
        }
        final int bit = 1 << unit;
        if (enabled) {
            legacyTex2dEnabledMask |= bit;
        } else {
            legacyTex2dEnabledMask &= ~bit;
        }
        legacyTex2dEnableKnownMask |= bit;
        if (domain == GlExecutionDomain.MODERN
                && ((modernTex2dEnableKnownMask & bit) == 0
                        || ((modernTex2dEnabledMask & bit) != 0) != enabled)) {
            dirtyTex2dEnableMask |= bit;
        }
    }

    @Override
    public void invalidateLegacyTexture2dEnable(final int unit) {
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            legacyTex2dEnableKnownMask &= ~(1 << unit);
        }
    }

    @Override
    public void onLegacyAlphaFunc(final int func, final float ref) {
        legacyAlphaFunc = func;
        legacyAlphaRef = ref;
        legacyAlphaFuncUnknown = false;
        if (domain == GlExecutionDomain.MODERN) {
            if (!modernAlphaFuncKnown || modernAlphaFunc != func || Float.compare(modernAlphaRef, ref) != 0) {
                dirtyMask |= DIRTY_ALPHA_TEST_FUNC;
            }
            modernAlphaFuncKnown = false;
        }
    }

    @Override
    public void onLegacyColorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        legacyColorMaskRed = red;
        legacyColorMaskGreen = green;
        legacyColorMaskBlue = blue;
        legacyColorMaskAlpha = alpha;
        legacyColorMaskUnknown = false;
        if (domain == GlExecutionDomain.MODERN) {
            if (!modernColorMaskKnown
                    || modernColorMaskRed != red
                    || modernColorMaskGreen != green
                    || modernColorMaskBlue != blue
                    || modernColorMaskAlpha != alpha) {
                dirtyMask |= DIRTY_COLOR_MASK;
            }
            modernColorMaskKnown = false;
        }
    }

    @Override
    public void onLegacyTexEnv(final int target, final int pname, final int param) {
        if (target != GL11.GL_TEXTURE_ENV) {
            return;
        }
        if (legacyActiveTextureUnitUnknown) {
            legacyTexEnvKnownMask = 0;
            return;
        }
        final int unit = legacyActiveTextureUnit - GL13.GL_TEXTURE0;
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            legacyTexEnvKnownMask = 0;
            return;
        }
        final int bit = 1 << unit;
        legacyTexEnvKnownMask |= bit;
        if (pname == GL11.GL_TEXTURE_ENV_MODE && param == GL11.GL_MODULATE) {
            legacyTexEnvNonDefaultMask &= ~bit;
        } else {
            legacyTexEnvNonDefaultMask |= bit;
        }
    }

    @Override
    public void onLegacyMatrixMode(final int mode) {
        legacyMatrixMode = mode;
        legacyMatrixModeUnknown = false;
    }

    @Override
    public void invalidateLegacyTexture2dUnit(final int unit) {
        if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
            legacyBoundTex2dKnownMask &= ~(1 << unit);
        }
    }

    @Override
    public void invalidateLegacyNonZeroTexture2dUnits() {
        legacyBoundTex2dKnownMask &= 1;
    }

    @Override
    public void invalidateLegacyProgram() {
        legacyProgramUnknown = true;
    }

    @Override
    public void invalidateLegacyActiveTextureUnit() {
        legacyActiveTextureUnitUnknown = true;
    }

    @Override
    public void invalidateLegacyClientActiveTextureUnit() {
        legacyClientActiveTextureUnitUnknown = true;
    }

    @Override
    public void invalidateLegacyBlendFunc() {
        legacyBlendFuncUnknown = true;
    }

    @Override
    public void invalidateLegacyBlendEquation() {
        legacyBlendEquationUnknown = true;
    }

    @Override
    public void invalidateLegacyColorMask() {
        legacyColorMaskUnknown = true;
        if (domain == GlExecutionDomain.MODERN) {
            modernColorMaskKnown = false;
            dirtyMask &= ~DIRTY_COLOR_MASK;
        }
    }

    @Override
    public void invalidateLegacyCapability(final int capability) {
        if (capability == GL11.GL_BLEND) {
            legacyBlendEnableUnknown = true;
        } else if (capability == GL11.GL_ALPHA_TEST) {
            legacyAlphaTestEnableUnknown = true;
        } else if (capability == GL11.GL_STENCIL_TEST) {
            legacyStencilEnableUnknown = true;
            legacyStencilTouchedEpoch++;
        } else if (capability == GL11.GL_SCISSOR_TEST) {
            legacyScissorEnabledUnknown = true;
        } else if (capability == GL11.GL_TEXTURE_2D) {
            if (legacyActiveTextureUnitUnknown) {
                legacyTex2dEnableKnownMask = 0;
            } else {
                final int unit = legacyActiveTextureUnit - GL13.GL_TEXTURE0;
                if (unit >= 0 && unit < MAX_TRACKED_TEX_UNITS) {
                    legacyTex2dEnableKnownMask &= ~(1 << unit);
                }
            }
        }
    }

    @Override
    public void invalidateLegacyAlphaFunc() {
        legacyAlphaFuncUnknown = true;
        if (domain == GlExecutionDomain.MODERN) {
            modernAlphaFuncKnown = false;
        }
    }

    @Override
    public void onLegacyStencilFunc(final int func, final int ref, final int readMask) {
        legacyStencilFunc = func;
        legacyStencilRef = ref;
        legacyStencilReadMask = readMask;
        legacyStencilBackFunc = func;
        legacyStencilBackRef = ref;
        legacyStencilBackReadMask = readMask;
        legacyStencilParamsKnownMask |= STENCIL_FUNC_KNOWN | STENCIL_FUNC_BACK_KNOWN;
        if (domain == GlExecutionDomain.MODERN) {
            modernStencilParamsKnown = false;
        }
    }

    @Override
    public void onLegacyStencilOp(final int fail, final int depthFail, final int depthPass) {
        legacyStencilFail = fail;
        legacyStencilDepthFail = depthFail;
        legacyStencilDepthPass = depthPass;
        legacyStencilBackFail = fail;
        legacyStencilBackDepthFail = depthFail;
        legacyStencilBackDepthPass = depthPass;
        legacyStencilParamsKnownMask |= STENCIL_OP_KNOWN | STENCIL_OP_BACK_KNOWN;
        if (domain == GlExecutionDomain.MODERN) {
            modernStencilParamsKnown = false;
        }
    }

    @Override
    public void onLegacyStencilMask(final int writeMask) {
        legacyStencilWriteMask = writeMask;
        legacyStencilBackWriteMask = writeMask;
        legacyStencilParamsKnownMask |= STENCIL_MASK_KNOWN | STENCIL_MASK_BACK_KNOWN;
        if (domain == GlExecutionDomain.MODERN) {
            modernStencilParamsKnown = false;
        }
    }

    @Override
    public void onLegacyStencilFuncSeparate(final int face, final int func, final int ref, final int readMask) {
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            legacyStencilFunc = func;
            legacyStencilRef = ref;
            legacyStencilReadMask = readMask;
            legacyStencilParamsKnownMask |= STENCIL_FUNC_KNOWN;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            legacyStencilBackFunc = func;
            legacyStencilBackRef = ref;
            legacyStencilBackReadMask = readMask;
            legacyStencilParamsKnownMask |= STENCIL_FUNC_BACK_KNOWN;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            if (domain == GlExecutionDomain.MODERN) {
                modernStencilParamsKnown = false;
            }
        } else {
            invalidateLegacyStencilParams();
        }
    }

    @Override
    public void onLegacyStencilOpSeparate(final int face, final int fail, final int depthFail, final int depthPass) {
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            legacyStencilFail = fail;
            legacyStencilDepthFail = depthFail;
            legacyStencilDepthPass = depthPass;
            legacyStencilParamsKnownMask |= STENCIL_OP_KNOWN;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            legacyStencilBackFail = fail;
            legacyStencilBackDepthFail = depthFail;
            legacyStencilBackDepthPass = depthPass;
            legacyStencilParamsKnownMask |= STENCIL_OP_BACK_KNOWN;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            if (domain == GlExecutionDomain.MODERN) {
                modernStencilParamsKnown = false;
            }
        } else {
            invalidateLegacyStencilParams();
        }
    }

    @Override
    public void onLegacyStencilMaskSeparate(final int face, final int writeMask) {
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            legacyStencilWriteMask = writeMask;
            legacyStencilParamsKnownMask |= STENCIL_MASK_KNOWN;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            legacyStencilBackWriteMask = writeMask;
            legacyStencilParamsKnownMask |= STENCIL_MASK_BACK_KNOWN;
        }
        if (face == GL11.GL_FRONT || face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            if (domain == GlExecutionDomain.MODERN) {
                modernStencilParamsKnown = false;
            }
        } else {
            invalidateLegacyStencilParams();
        }
    }

    @Override
    public void invalidateLegacyStencilParams() {
        legacyStencilParamsKnownMask = 0;
        legacyStencilTouchedEpoch++;
        if (domain == GlExecutionDomain.MODERN) {
            modernStencilParamsKnown = false;
        }
    }

    @Override
    public void onLegacyScissorEnabled(final boolean enabled) {
        legacyScissorEnabled = enabled;
        legacyScissorEnabledUnknown = false;
    }

    @Override
    public void invalidateLegacyScissorEnabled() {
        legacyScissorEnabledUnknown = true;
    }

    @Override
    public void onLegacyClearStencil(final int value) {
        legacyClearStencil = value;
        legacyClearStencilUnknown = false;
    }

    @Override
    public void invalidateLegacyClearStencil() {
        legacyClearStencilUnknown = true;
    }

    @Override
    public void invalidateLegacyTexEnv() {
        legacyTexEnvKnownMask = 0;
    }

    @Override
    public void restoreLegacyTexEnvState(final int nonDefaultMask, final int knownMask) {
        legacyTexEnvNonDefaultMask = nonDefaultMask;
        legacyTexEnvKnownMask = knownMask;
    }

    @Override
    public void invalidateLegacyMatrixMode() {
        legacyMatrixModeUnknown = true;
    }

    @Override
    public void captureLegacyMatrixModeIfUnknown() {
        if (!legacyMatrixModeUnknown) {
            return;
        }
        final int queried = backend.getInteger(GL11.GL_MATRIX_MODE);
        legacyMatrixMode = queried != 0 ? queried : GL11.GL_MODELVIEW;
        legacyMatrixModeUnknown = false;
    }

    @Override
    public void invalidateLegacyUnknown() {
        legacyProgramUnknown = true;
        legacyVaoUnknown = true;
        legacyArrayBufferUnknown = true;
        legacyVao0ElementArrayBufferUnknown = true;
        legacyDrawFramebufferUnknown = true;
        legacyReadFramebufferUnknown = true;
        legacyUniformBufferUnknown = true;
        legacyShaderStorageBufferUnknown = true;
        legacyActiveTextureUnitUnknown = true;
        legacyClientActiveTextureUnitUnknown = true;
        legacyBoundTex2dKnownMask = 0;
        legacyTex2dEnableKnownMask = 0;
        legacyBlendEnableUnknown = true;
        legacyBlendFuncUnknown = true;
        legacyBlendEquationUnknown = true;
        legacyAlphaTestEnableUnknown = true;
        legacyAlphaFuncUnknown = true;
        legacyStencilEnableUnknown = true;
        legacyStencilParamsKnownMask = 0;
        legacyStencilTouchedEpoch++;
        legacyScissorEnabledUnknown = true;
        legacyClearStencilUnknown = true;
        legacyColorMaskUnknown = true;
        legacyFogEnabled = false;
        legacyTexEnvNonDefaultMask = 0;
        legacyTexEnvKnownMask = 0;
        legacyMatrixMode = GL11.GL_MODELVIEW;
        legacyMatrixModeUnknown = true;
        if (domain == GlExecutionDomain.MODERN) {
            modernProgramKnown = false;
            modernVaoKnown = false;
            modernArrayBufferKnown = false;
            modernVao0ElementArrayBufferKnown = false;
            modernActiveTextureUnitKnown = false;
            modernClientActiveTextureUnitKnown = false;
            modernBoundTex2dKnownMask = 0;
            modernTex2dEnableKnownMask = 0;
            modernBlendEnableKnown = false;
            modernBlendFuncKnown = false;
            modernBlendEquationKnown = false;
            modernAlphaTestEnableKnown = false;
            modernAlphaFuncKnown = false;
            modernStencilEnableKnown = false;
            modernStencilParamsKnown = false;
            modernColorMaskKnown = false;
        }
    }

    @Override
    public void onContextRecreated() {
        domain = GlExecutionDomain.LEGACY;
        legacyProgram = 0;
        legacyProgramUnknown = false;
        legacyVao = 0;
        legacyVaoUnknown = false;
        legacyArrayBuffer = 0;
        legacyArrayBufferUnknown = false;
        legacyVao0ElementArrayBuffer = 0;
        legacyVao0ElementArrayBufferUnknown = false;
        legacyDrawFramebuffer = 0;
        legacyDrawFramebufferUnknown = false;
        legacyReadFramebuffer = 0;
        legacyReadFramebufferUnknown = false;
        legacyUniformBuffer = 0;
        legacyUniformBufferUnknown = false;
        legacyShaderStorageBuffer = 0;
        legacyShaderStorageBufferUnknown = false;
        legacyActiveTextureUnit = GL13.GL_TEXTURE0;
        legacyActiveTextureUnitUnknown = false;
        legacyClientActiveTextureUnit = GL13.GL_TEXTURE0;
        legacyClientActiveTextureUnitUnknown = false;
        Arrays.fill(legacyBoundTex2d, 0);
        legacyBoundTex2dKnownMask = ALL_UNITS_KNOWN_MASK;
        legacyTex2dEnabledMask = 0;
        legacyTex2dEnableKnownMask = ALL_UNITS_KNOWN_MASK;

        legacyBlendEnabled = false;
        legacyBlendEnableUnknown = false;
        legacyBlendSrcRgb = GL11.GL_ONE;
        legacyBlendDstRgb = GL11.GL_ZERO;
        legacyBlendSrcAlpha = GL11.GL_ONE;
        legacyBlendDstAlpha = GL11.GL_ZERO;
        legacyBlendFuncUnknown = false;
        legacyBlendEqRgb = GL14.GL_FUNC_ADD;
        legacyBlendEqAlpha = GL14.GL_FUNC_ADD;
        legacyBlendEquationUnknown = false;

        legacyAlphaTestEnabled = false;
        legacyAlphaTestEnableUnknown = false;
        legacyAlphaFunc = GL11.GL_ALWAYS;
        legacyAlphaRef = 0.0f;
        legacyAlphaFuncUnknown = false;

        legacyStencilEnabled = false;
        legacyStencilEnableUnknown = false;
        legacyScissorEnabled = false;
        legacyScissorEnabledUnknown = false;
        legacyClearStencil = 0;
        legacyClearStencilUnknown = false;
        legacyStencilFunc = GL11.GL_ALWAYS;
        legacyStencilRef = 0;
        legacyStencilReadMask = 0xFF;
        legacyStencilWriteMask = 0xFF;
        legacyStencilFail = GL11.GL_KEEP;
        legacyStencilDepthFail = GL11.GL_KEEP;
        legacyStencilDepthPass = GL11.GL_KEEP;
        legacyStencilBackFunc = GL11.GL_ALWAYS;
        legacyStencilBackRef = 0;
        legacyStencilBackReadMask = 0xFF;
        legacyStencilBackWriteMask = 0xFF;
        legacyStencilBackFail = GL11.GL_KEEP;
        legacyStencilBackDepthFail = GL11.GL_KEEP;
        legacyStencilBackDepthPass = GL11.GL_KEEP;
        // 新上下文驱动模板参数为初始值，但仍标记为未知以强制下次采样建立权威基线。
        legacyStencilParamsKnownMask = 0;

        legacyColorMaskRed = true;
        legacyColorMaskGreen = true;
        legacyColorMaskBlue = true;
        legacyColorMaskAlpha = true;
        legacyColorMaskUnknown = false;

        legacyFogEnabled = false;
        legacyTexEnvNonDefaultMask = 0;
        legacyTexEnvKnownMask = ALL_UNITS_KNOWN_MASK;
        legacyMatrixMode = GL11.GL_MODELVIEW;
        legacyMatrixModeUnknown = false;

        modernProgram = 0;
        modernProgramKnown = false;
        modernVao = 0;
        modernVaoKnown = false;
        modernArrayBuffer = 0;
        modernArrayBufferKnown = false;
        modernVao0ElementArrayBuffer = 0;
        modernVao0ElementArrayBufferKnown = false;
        modernActiveTextureUnit = GL13.GL_TEXTURE0;
        modernActiveTextureUnitKnown = false;
        modernClientActiveTextureUnit = GL13.GL_TEXTURE0;
        modernClientActiveTextureUnitKnown = false;
        Arrays.fill(modernBoundTex2d, 0);
        modernBoundTex2dKnownMask = 0;
        modernTex2dEnabledMask = 0;
        modernTex2dEnableKnownMask = 0;
        modernBlendEnabled = false;
        modernBlendEnableKnown = false;
        modernBlendSrcRgb = GL11.GL_ONE;
        modernBlendDstRgb = GL11.GL_ZERO;
        modernBlendSrcAlpha = GL11.GL_ONE;
        modernBlendDstAlpha = GL11.GL_ZERO;
        modernBlendFuncKnown = false;
        modernBlendEqRgb = GL14.GL_FUNC_ADD;
        modernBlendEqAlpha = GL14.GL_FUNC_ADD;
        modernBlendEquationKnown = false;
        modernAlphaTestEnabled = false;
        modernAlphaTestEnableKnown = false;
        modernAlphaFunc = GL11.GL_ALWAYS;
        modernAlphaRef = 0.0f;
        modernAlphaFuncKnown = false;
        modernStencilEnabled = false;
        modernStencilEnableKnown = false;
        modernStencilParamsKnown = false;
        modernColorMaskRed = true;
        modernColorMaskGreen = true;
        modernColorMaskBlue = true;
        modernColorMaskAlpha = true;
        modernColorMaskKnown = false;
        dirtyMask = 0;
        dirtyTexUnitMask = 0;
        dirtyTex2dEnableMask = 0;
        legacyStencilTouchedEpoch++;
    }

    @Override
    public int legacyProgram() {
        return legacyProgram;
    }

    @Override
    public boolean isLegacyProgramKnown() {
        return !legacyProgramUnknown;
    }

    @Override
    public int legacyVao() {
        return legacyVao;
    }

    @Override
    public int legacyVao0ArrayBuffer() {
        return legacyArrayBuffer;
    }

    @Override
    public int legacyVao0ElementArrayBuffer() {
        return legacyVao0ElementArrayBuffer;
    }

    @Override
    public int legacyDrawFramebuffer() {
        return legacyDrawFramebuffer;
    }

    @Override
    public boolean isLegacyDrawFramebufferKnown() {
        return !legacyDrawFramebufferUnknown;
    }

    @Override
    public int legacyReadFramebuffer() {
        return legacyReadFramebuffer;
    }

    @Override
    public boolean isLegacyReadFramebufferKnown() {
        return !legacyReadFramebufferUnknown;
    }

    @Override
    public int legacyUniformBuffer() {
        return legacyUniformBuffer;
    }

    @Override
    public boolean isLegacyUniformBufferKnown() {
        return !legacyUniformBufferUnknown;
    }

    @Override
    public int legacyShaderStorageBuffer() {
        return legacyShaderStorageBuffer;
    }

    @Override
    public boolean isLegacyShaderStorageBufferKnown() {
        return !legacyShaderStorageBufferUnknown;
    }

    @Override
    public int legacyActiveTextureUnit() {
        return legacyActiveTextureUnit;
    }

    @Override
    public boolean isLegacyActiveTextureUnitKnown() {
        return !legacyActiveTextureUnitUnknown;
    }

    @Override
    public int legacyClientActiveTextureUnit() {
        return legacyClientActiveTextureUnit;
    }

    @Override
    public boolean isLegacyClientActiveTextureUnitKnown() {
        return !legacyClientActiveTextureUnitUnknown;
    }

    @Override
    public int legacyBoundTexture2d(final int unit) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            throw new IndexOutOfBoundsException("纹理单元越界: " + unit);
        }
        return legacyBoundTex2d[unit];
    }

    @Override
    public boolean isLegacyTexture2dKnown(final int unit) {
        return unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && (legacyBoundTex2dKnownMask & (1 << unit)) != 0;
    }

    @Override
    public boolean isLegacyTexture2dEnabled(final int unit) {
        if (unit < 0 || unit >= MAX_TRACKED_TEX_UNITS) {
            throw new IndexOutOfBoundsException("纹理单元越界: " + unit);
        }
        return (legacyTex2dEnabledMask & (1 << unit)) != 0;
    }

    @Override
    public boolean isLegacyTexture2dEnableKnown(final int unit) {
        return unit >= 0 && unit < MAX_TRACKED_TEX_UNITS && (legacyTex2dEnableKnownMask & (1 << unit)) != 0;
    }

    @Override
    public boolean hasLegacyNonZeroTexture2dEnabledOrUnknown() {
        return (legacyTex2dEnableKnownMask & NON_ZERO_UNITS_MASK) != NON_ZERO_UNITS_MASK
                || (legacyTex2dEnabledMask & NON_ZERO_UNITS_MASK) != 0;
    }

    @Override
    public BlendMode legacyBlendMode() {
        return new BlendMode(
                legacyBlendEnabled,
                legacyBlendSrcRgb,
                legacyBlendDstRgb,
                legacyBlendSrcAlpha,
                legacyBlendDstAlpha,
                legacyBlendEqRgb,
                legacyBlendEqAlpha
        );
    }

    @Override
    public boolean isLegacyBlendEnableKnown() {
        return !legacyBlendEnableUnknown;
    }

    @Override
    public boolean isLegacyBlendFuncKnown() {
        return !legacyBlendFuncUnknown;
    }

    @Override
    public boolean isLegacyBlendEquationKnown() {
        return !legacyBlendEquationUnknown;
    }

    @Override
    public boolean isLegacyAlphaTestEnabled() {
        return legacyAlphaTestEnabled;
    }

    @Override
    public boolean isLegacyAlphaTestEnableKnown() {
        return !legacyAlphaTestEnableUnknown;
    }

    @Override
    public int legacyAlphaFunc() {
        return legacyAlphaFunc;
    }

    @Override
    public float legacyAlphaRef() {
        return legacyAlphaRef;
    }

    @Override
    public boolean isLegacyAlphaFuncKnown() {
        return !legacyAlphaFuncUnknown;
    }

    @Override
    public boolean isLegacyStencilEnabled() {
        return legacyStencilEnabled;
    }

    @Override
    public boolean isLegacyStencilEnableKnown() {
        return !legacyStencilEnableUnknown;
    }

    @Override
    public boolean isLegacyScissorEnabled() {
        return legacyScissorEnabled;
    }

    @Override
    public boolean isLegacyScissorEnabledKnown() {
        return !legacyScissorEnabledUnknown;
    }

    @Override
    public int legacyClearStencil() {
        return legacyClearStencil;
    }

    @Override
    public boolean isLegacyClearStencilKnown() {
        return !legacyClearStencilUnknown;
    }

    @Override
    public boolean isLegacyColorMaskKnown() {
        return !legacyColorMaskUnknown;
    }

    @Override
    public boolean legacyColorMaskRed() {
        return legacyColorMaskRed;
    }

    @Override
    public boolean legacyColorMaskGreen() {
        return legacyColorMaskGreen;
    }

    @Override
    public boolean legacyColorMaskBlue() {
        return legacyColorMaskBlue;
    }

    @Override
    public boolean legacyColorMaskAlpha() {
        return legacyColorMaskAlpha;
    }

    @Override
    public boolean isLegacyFogEnabled() {
        return legacyFogEnabled;
    }

    @Override
    public boolean isLegacyTexEnvDefault() {
        return legacyTexEnvKnownMask == ALL_UNITS_KNOWN_MASK && legacyTexEnvNonDefaultMask == 0;
    }

    @Override
    public int legacyTexEnvNonDefaultMask() {
        return legacyTexEnvNonDefaultMask;
    }

    @Override
    public int legacyTexEnvKnownMask() {
        return legacyTexEnvKnownMask;
    }

    @Override
    public int legacyMatrixMode() {
        return legacyMatrixMode;
    }

    @Override
    public boolean isLegacyMatrixModeKnown() {
        return !legacyMatrixModeUnknown;
    }

}
