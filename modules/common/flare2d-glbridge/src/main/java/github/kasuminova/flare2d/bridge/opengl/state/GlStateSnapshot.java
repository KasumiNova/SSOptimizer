package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * 仅在渲染线程采集状态；实例作为一次性传输载体使用。
 */
final class GlStateSnapshot {

    private static final int SCRATCH_ELEMENTS = 16;

    private static final ThreadLocal<ScratchBuffers> SCRATCH = ThreadLocal.withInitial(ScratchBuffers::new);

    private static final class ScratchBuffers {

        final ByteBuffer   bytes;
        final IntBuffer    ints;
        final FloatBuffer  floats;
        final DoubleBuffer doubles;

        ScratchBuffers() {
            this.bytes = DirectBufferPool.allocatePermanent(SCRATCH_ELEMENTS * Double.BYTES);
            this.ints = this.bytes.asIntBuffer();
            this.floats = this.bytes.asFloatBuffer();
            this.doubles = this.bytes.asDoubleBuffer();
        }

    }

    int           currentProgram;
    int           programPipelineBinding;
    boolean       programPipelineBindingValid;
    int           activeTexture;
    int           drawBuffer;
    final int[]   viewport          = new int[4];
    double        depthRangeNear;
    double        depthRangeFar;
    final int[]   scissorBox        = new int[4];
    int           matrixMode;
    final int[]   texture2dBinding  = new int[SimulatedGlState.MAX_TEXTURE_UNITS];
    int           tex2dEnabledMask;
    final int[]   texGenEnabledMask = new int[GlCapRegistry.TEX_GEN_COUNT];
    int           texEnvNonDefaultMask;
    final float[] modelviewTop      = new float[16];
    final float[] projectionTop     = new float[16];
    final float[] textureMatrixTop  = new float[16];

    float @Nullable [] @Nullable [] textureMatrixTops;

    boolean       allTextureMatricesCaptured;
    long          capEnabledBits;
    long          capValidBits;
    int           blendSrcRgb;
    int           blendDstRgb;
    int           blendSrcAlpha;
    int           blendDstAlpha;
    int           blendEquationRgb;
    int           blendEquationAlpha;
    int           alphaFunc;
    float         alphaRef;
    int           colorMaskBits;
    int           logicOpMode;
    final float[] blendColor       = new float[4];
    final float[] clearColor       = new float[4];
    boolean       depthMask;
    int           depthFunc;
    double        clearDepth;
    int           stencilFunc;
    int           stencilRef;
    int           stencilValueMask;
    int           stencilBackFunc;
    int           stencilBackRef;
    int           stencilBackValueMask;
    int           stencilWriteMask;
    int           stencilBackWriteMask;
    int           stencilFail;
    int           stencilPassDepthFail;
    int           stencilPassDepthPass;
    int           stencilBackFail;
    int           stencilBackPassDepthFail;
    int           stencilBackPassDepthPass;
    int           clearStencil;
    int           cullFaceMode;
    int           frontFace;
    int           polygonModeFront = org.lwjgl.opengl.GL11.GL_FILL;
    int           polygonModeBack  = org.lwjgl.opengl.GL11.GL_FILL;
    float         polygonOffsetFactor;
    float         polygonOffsetUnits;
    float         lineWidth;
    float         pointSize;
    int           shadeModel;
    int           arrayBufferBinding;
    int           elementArrayBufferBinding;
    int           vertexArrayBinding;
    boolean       vertexArrayBindingValid;
    int           drawFramebufferBinding;
    boolean       drawFramebufferBindingValid;
    int           readFramebufferBinding;
    boolean       readFramebufferBindingValid;
    int           renderbufferBinding;
    boolean       renderbufferBindingValid;

    static GlStateSnapshot capture() {
        final GlStateSnapshot s = new GlStateSnapshot();
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        final int glVer = detectGlVersion(caps);

        s.currentProgram = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM);
        if (caps.OpenGL41 || caps.GL_ARB_separate_shader_objects) {
            s.programPipelineBinding = org.lwjgl.opengl.GL11.glGetInteger(
                    org.lwjgl.opengl.GL41.GL_PROGRAM_PIPELINE_BINDING);
        } else {
            s.programPipelineBinding = 0;
        }
        s.programPipelineBindingValid = true;
        s.activeTexture = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE);
        s.drawBuffer = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DRAW_BUFFER);

        final ScratchBuffers scratch = SCRATCH.get();
        final IntBuffer intBuf = scratch.ints;
        final FloatBuffer floatBuf = scratch.floats;
        final DoubleBuffer doubleBuf = scratch.doubles;
        final ByteBuffer byteBuf = scratch.bytes;

        intBuf.clear();
        org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_VIEWPORT, intBuf);
        intBuf.get(0, s.viewport, 0, s.viewport.length);

        doubleBuf.clear();
        org.lwjgl.opengl.GL11.glGetDouble(org.lwjgl.opengl.GL11.GL_DEPTH_RANGE, doubleBuf);
        s.depthRangeNear = doubleBuf.get(0);
        s.depthRangeFar = doubleBuf.get(1);

        intBuf.clear();
        org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_SCISSOR_BOX, intBuf);
        intBuf.get(0, s.scissorBox, 0, s.scissorBox.length);

        s.matrixMode = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_MATRIX_MODE);
        final int maxFixedUnits = Math.min(
                SimulatedGlState.MAX_TEXTURE_UNITS,
                Math.max(1, org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL13.GL_MAX_TEXTURE_UNITS)));
        final float[][] texTops = new float[SimulatedGlState.MAX_TEXTURE_UNITS][16];
        s.textureMatrixTops = texTops;
        s.allTextureMatricesCaptured = true;
        for (int unit = 0; unit < SimulatedGlState.MAX_TEXTURE_UNITS; unit++) {
            org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + unit);
            s.texture2dBinding[unit] = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
            final int bit = 1 << unit;
            if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_2D)) {
                s.tex2dEnabledMask |= bit;
            }
            if (unit < maxFixedUnits) {
                if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_GEN_S)) {
                    s.texGenEnabledMask[0] |= bit;
                }
                if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_GEN_T)) {
                    s.texGenEnabledMask[1] |= bit;
                }
                if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_GEN_R)) {
                    s.texGenEnabledMask[2] |= bit;
                }
                if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_GEN_Q)) {
                    s.texGenEnabledMask[3] |= bit;
                }
                if (org.lwjgl.opengl.GL11.glGetTexEnvi(
                        org.lwjgl.opengl.GL11.GL_TEXTURE_ENV,
                        org.lwjgl.opengl.GL11.GL_TEXTURE_ENV_MODE) != org.lwjgl.opengl.GL11.GL_MODULATE) {
                    s.texEnvNonDefaultMask |= bit;
                }
                readMatrixTop(org.lwjgl.opengl.GL11.GL_TEXTURE, org.lwjgl.opengl.GL11.GL_TEXTURE_MATRIX,
                        texTops[unit], floatBuf);
            } else {
                texTops[unit][0] = 1.0f;
                texTops[unit][5] = 1.0f;
                texTops[unit][10] = 1.0f;
                texTops[unit][15] = 1.0f;
            }
        }
        org.lwjgl.opengl.GL13.glActiveTexture(s.activeTexture);

        readMatrixTop(org.lwjgl.opengl.GL11.GL_MODELVIEW, org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX,
                s.modelviewTop, floatBuf);
        readMatrixTop(org.lwjgl.opengl.GL11.GL_PROJECTION, org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX,
                s.projectionTop, floatBuf);
        final int activeIdx = s.activeTexture - org.lwjgl.opengl.GL13.GL_TEXTURE0;
        if (activeIdx >= 0 && activeIdx < SimulatedGlState.MAX_TEXTURE_UNITS) {
            System.arraycopy(texTops[activeIdx], 0, s.textureMatrixTop, 0, 16);
        } else {
            readMatrixTop(org.lwjgl.opengl.GL11.GL_TEXTURE, org.lwjgl.opengl.GL11.GL_TEXTURE_MATRIX,
                    s.textureMatrixTop, floatBuf);
        }
        org.lwjgl.opengl.GL11.glMatrixMode(s.matrixMode);

        long enabledBits = 0L;
        long validBits = 0L;
        for (final GlCapRegistry.Entry entry : GlCapRegistry.ENTRIES) {
            if (glVer >= entry.minGlVersion) {
                final long bit = 1L << entry.bit;
                validBits |= bit;
                if (org.lwjgl.opengl.GL11.glIsEnabled(entry.glEnum)) {
                    enabledBits |= bit;
                }
            }
        }
        s.capEnabledBits = enabledBits;
        s.capValidBits = validBits;

        s.blendSrcRgb = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_SRC_RGB);
        s.blendDstRgb = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_DST_RGB);
        s.blendSrcAlpha = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_SRC_ALPHA);
        s.blendDstAlpha = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_DST_ALPHA);
        s.blendEquationRgb = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_RGB);
        s.blendEquationAlpha = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_ALPHA);
        s.alphaFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC);
        s.alphaRef = org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF);

        byteBuf.clear();
        org.lwjgl.opengl.GL11.glGetBoolean(org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK, byteBuf);
        s.colorMaskBits = (byteBuf.get(0) != 0 ? 1 : 0)
                | (byteBuf.get(1) != 0 ? 2 : 0)
                | (byteBuf.get(2) != 0 ? 4 : 0)
                | (byteBuf.get(3) != 0 ? 8 : 0);
        s.logicOpMode = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_LOGIC_OP_MODE);

        floatBuf.clear();
        org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL14.GL_BLEND_COLOR, floatBuf);
        floatBuf.get(0, s.blendColor, 0, 4);

        floatBuf.clear();
        org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_COLOR_CLEAR_VALUE, floatBuf);
        floatBuf.get(0, s.clearColor, 0, 4);

        s.depthMask = org.lwjgl.opengl.GL11.glGetBoolean(org.lwjgl.opengl.GL11.GL_DEPTH_WRITEMASK);
        s.depthFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC);
        s.clearDepth = org.lwjgl.opengl.GL11.glGetDouble(org.lwjgl.opengl.GL11.GL_DEPTH_CLEAR_VALUE);

        s.stencilFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_FUNC);
        s.stencilRef = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_REF);
        s.stencilValueMask = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_VALUE_MASK);
        s.stencilBackFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_FUNC);
        s.stencilBackRef = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_REF);
        s.stencilBackValueMask = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_VALUE_MASK);
        s.stencilWriteMask = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_WRITEMASK);
        s.stencilBackWriteMask = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_WRITEMASK);
        s.stencilFail = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_FAIL);
        s.stencilPassDepthFail = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_PASS_DEPTH_FAIL);
        s.stencilPassDepthPass = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_PASS_DEPTH_PASS);
        s.stencilBackFail = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_FAIL);
        s.stencilBackPassDepthFail = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL);
        s.stencilBackPassDepthPass = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS);
        s.clearStencil = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_CLEAR_VALUE);

        s.cullFaceMode = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_CULL_FACE_MODE);
        s.frontFace = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_FRONT_FACE);
        intBuf.clear();
        org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_POLYGON_MODE, intBuf);
        s.polygonModeFront = intBuf.get(0);
        s.polygonModeBack = intBuf.get(1);
        s.polygonOffsetFactor = org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FACTOR);
        s.polygonOffsetUnits = org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_UNITS);
        s.lineWidth = org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_LINE_WIDTH);
        s.pointSize = org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_POINT_SIZE);
        s.shadeModel = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_SHADE_MODEL);

        s.arrayBufferBinding = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER_BINDING);
        s.elementArrayBufferBinding = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        if (caps.OpenGL30 || caps.GL_ARB_vertex_array_object) {
            s.vertexArrayBinding = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_VERTEX_ARRAY_BINDING);
            s.vertexArrayBindingValid = true;
        }
        if (caps.OpenGL30 || caps.GL_ARB_framebuffer_object || caps.GL_EXT_framebuffer_object) {
            s.drawFramebufferBinding = org.lwjgl.opengl.GL11.glGetInteger(
                    org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            s.drawFramebufferBindingValid = true;
            s.renderbufferBinding = org.lwjgl.opengl.GL11.glGetInteger(
                    org.lwjgl.opengl.GL30.GL_RENDERBUFFER_BINDING);
            s.renderbufferBindingValid = true;
        }
        if (caps.OpenGL30 || caps.GL_ARB_framebuffer_object || caps.GL_EXT_framebuffer_blit) {
            s.readFramebufferBinding = org.lwjgl.opengl.GL11.glGetInteger(
                    org.lwjgl.opengl.GL30.GL_READ_FRAMEBUFFER_BINDING);
            s.readFramebufferBindingValid = true;
        } else if (s.drawFramebufferBindingValid) {
            s.readFramebufferBinding = s.drawFramebufferBinding;
            s.readFramebufferBindingValid = true;
        }
        return s;
    }

    private static int detectGlVersion(final org.lwjgl.opengl.ContextCapabilities caps) {
        if (caps.OpenGL43) {
            return 43;
        }
        if (caps.OpenGL40) {
            return 40;
        }
        if (caps.OpenGL32) {
            return 32;
        }
        if (caps.OpenGL31) {
            return 31;
        }
        if (caps.OpenGL30) {
            return 30;
        }
        if (caps.OpenGL20) {
            return 20;
        }
        if (caps.OpenGL13) {
            return 13;
        }
        if (caps.OpenGL12) {
            return 12;
        }
        return 11;
    }

    private static void readMatrixTop(final int mode, final int pname, final float[] out,
                                      final FloatBuffer buf) {
        org.lwjgl.opengl.GL11.glMatrixMode(mode);
        buf.clear();
        org.lwjgl.opengl.GL11.glGetFloat(pname, buf);
        buf.get(0, out, 0, out.length);
    }

}
