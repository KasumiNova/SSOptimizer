package github.kasuminova.ssoptimizer.bridge.state;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/** 仅在渲染线程采集状态；实例作为一次性传输载体使用。 */
final class GlStateSnapshot {
    private static final int SCRATCH_ELEMENTS = 16;
    private static final ThreadLocal<ScratchBuffers> SCRATCH = ThreadLocal.withInitial(ScratchBuffers::new);

    private static final class ScratchBuffers {
        final ByteBuffer bytes;
        final IntBuffer ints;
        final FloatBuffer floats;

        ScratchBuffers() {
            this.bytes = ByteBuffer.allocateDirect(SCRATCH_ELEMENTS * Integer.BYTES)
                    .order(ByteOrder.nativeOrder());
            this.ints = this.bytes.asIntBuffer();
            this.floats = this.bytes.asFloatBuffer();
        }
    }

    int currentProgram;
    int activeTexture;
    int drawBuffer;
    final int[] viewport = new int[4];
    final int[] scissorBox = new int[4];
    int matrixMode;
    final int[] texture2dBinding = new int[SimulatedGlState.MAX_TEXTURE_UNITS];
    int tex2dEnabledMask;
    final float[] modelviewTop = new float[16];
    final float[] projectionTop = new float[16];
    final float[] textureMatrixTop = new float[16];
    final boolean[] capEnabled = new boolean[SimulatedGlState.TRACKED_CAPS.length];
    int blendSrcRgb;
    int blendDstRgb;
    int blendSrcAlpha;
    int blendDstAlpha;
    int blendEquationRgb;
    int blendEquationAlpha;
    int alphaFunc;
    float alphaRef;
    int colorMaskBits;
    boolean depthMask;
    int depthFunc;
    int stencilFunc;
    int stencilRef;
    int stencilValueMask;
    int stencilWriteMask;
    int stencilFail;
    int stencilPassDepthFail;
    int stencilPassDepthPass;
    int cullFaceMode;
    int frontFace;
    int arrayBufferBinding;
    int elementArrayBufferBinding;
    int vertexArrayBinding;
    boolean vertexArrayBindingValid;
    int drawFramebufferBinding;
    boolean drawFramebufferBindingValid;
    int readFramebufferBinding;
    boolean readFramebufferBindingValid;

    static GlStateSnapshot capture() {
        final GlStateSnapshot s = new GlStateSnapshot();
        s.currentProgram = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM);
        s.activeTexture = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL13.GL_ACTIVE_TEXTURE);
        s.drawBuffer = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DRAW_BUFFER);
        // LWJGL2 要求该缓冲至少剩余 16 个元素，视口与裁剪盒实际只写入 4 个。
        final ScratchBuffers scratch = SCRATCH.get();
        final IntBuffer intBuf = scratch.ints;
        intBuf.clear();
        org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_VIEWPORT, intBuf);
        intBuf.get(0, s.viewport, 0, s.viewport.length);
        intBuf.clear();
        org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_SCISSOR_BOX, intBuf);
        intBuf.get(0, s.scissorBox, 0, s.scissorBox.length);
        s.matrixMode = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_MATRIX_MODE);
        for (int unit = 0; unit < SimulatedGlState.MAX_TEXTURE_UNITS; unit++) {
            org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + unit);
            s.texture2dBinding[unit] =
                    org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
            if (org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_TEXTURE_2D)) {
                s.tex2dEnabledMask |= (1 << unit);
            }
        }
        org.lwjgl.opengl.GL13.glActiveTexture(s.activeTexture);
        // GL 无法查询矩阵栈深，采入侧将深度视为 1。
        final FloatBuffer matrixBuf = scratch.floats;
        readMatrixTop(org.lwjgl.opengl.GL11.GL_MODELVIEW, org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX,
                s.modelviewTop, matrixBuf);
        readMatrixTop(org.lwjgl.opengl.GL11.GL_PROJECTION, org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX,
                s.projectionTop, matrixBuf);
        readMatrixTop(org.lwjgl.opengl.GL11.GL_TEXTURE, org.lwjgl.opengl.GL11.GL_TEXTURE_MATRIX,
                s.textureMatrixTop, matrixBuf);
        org.lwjgl.opengl.GL11.glMatrixMode(s.matrixMode);
        final int activeUnit = s.activeTexture - org.lwjgl.opengl.GL13.GL_TEXTURE0;
        if (activeUnit >= 0 && activeUnit < SimulatedGlState.MAX_TEXTURE_UNITS) {
            s.capEnabled[0] = (s.tex2dEnabledMask & (1 << activeUnit)) != 0;
        }
        for (int slot = 1; slot < SimulatedGlState.TRACKED_CAPS.length; slot++) {
            s.capEnabled[slot] = org.lwjgl.opengl.GL11.glIsEnabled(SimulatedGlState.TRACKED_CAPS[slot]);
        }
        s.blendSrcRgb = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_SRC_RGB);
        s.blendDstRgb = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_DST_RGB);
        s.blendSrcAlpha = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_SRC_ALPHA);
        s.blendDstAlpha = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL14.GL_BLEND_DST_ALPHA);
        s.blendEquationRgb = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_RGB);
        s.blendEquationAlpha = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_BLEND_EQUATION_ALPHA);
        s.alphaFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_FUNC);
        s.alphaRef = org.lwjgl.opengl.GL11.glGetFloat(org.lwjgl.opengl.GL11.GL_ALPHA_TEST_REF);
        final ByteBuffer byteBuf = scratch.bytes;
        byteBuf.clear();
        org.lwjgl.opengl.GL11.glGetBoolean(org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK, byteBuf);
        s.colorMaskBits = (byteBuf.get(0) != 0 ? 1 : 0)
                | (byteBuf.get(1) != 0 ? 2 : 0)
                | (byteBuf.get(2) != 0 ? 4 : 0)
                | (byteBuf.get(3) != 0 ? 8 : 0);
        s.depthMask = org.lwjgl.opengl.GL11.glGetBoolean(org.lwjgl.opengl.GL11.GL_DEPTH_WRITEMASK);
        s.depthFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_DEPTH_FUNC);
        s.stencilFunc = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_FUNC);
        s.stencilRef = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_REF);
        s.stencilValueMask = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_VALUE_MASK);
        s.stencilWriteMask = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_WRITEMASK);
        s.stencilFail = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_FAIL);
        s.stencilPassDepthFail = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_PASS_DEPTH_FAIL);
        s.stencilPassDepthPass = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_PASS_DEPTH_PASS);
        s.cullFaceMode = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_CULL_FACE_MODE);
        s.frontFace = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_FRONT_FACE);
        s.arrayBufferBinding = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER_BINDING);
        s.elementArrayBufferBinding =
                org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        final org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
        if (caps.OpenGL30 || caps.GL_ARB_vertex_array_object) {
            s.vertexArrayBinding = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30.GL_VERTEX_ARRAY_BINDING);
            s.vertexArrayBindingValid = true;
        }
        if (caps.OpenGL30 || caps.GL_ARB_framebuffer_object || caps.GL_EXT_framebuffer_object) {
            s.drawFramebufferBinding = org.lwjgl.opengl.GL11.glGetInteger(
                    org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            s.drawFramebufferBindingValid = true;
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

    private static void readMatrixTop(final int mode, final int pname, final float[] out,
                                      final FloatBuffer buf) {
        org.lwjgl.opengl.GL11.glMatrixMode(mode);
        buf.clear();
        org.lwjgl.opengl.GL11.glGetFloat(pname, buf);
        buf.get(0, out, 0, out.length);
    }
}
