package github.kasuminova.flare2d;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.Standard2DProfile;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.CompareFunc;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.state.StencilOp;
import github.kasuminova.flare2d.state.StencilState;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PremultAndDynamicStencilBatchingTest {
    private static final int VERTEX_STRIDE = 24;
    private static final int TEX_SLOT_OFFSET = 20;

    private static final VertexLayout SLOT_VERTEX_LAYOUT = VertexLayout.builder(VERTEX_STRIDE)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .ubyteNormalizedAttribute(2, 4, 16, 0)
            .floatAttribute(3, 1, TEX_SLOT_OFFSET, 0)
            .build();

    private static final ShaderSource DUMMY_SHADER = ShaderSource.of(
            "dummy_std2d",
            "#version 330 compatibility\nvoid main(){}",
            "#version 330 compatibility\nvoid main(){}"
    );

    private static RenderPipelineDescriptor premultQuadDescriptor(final String name,
                                                                  final PrimitiveTopology topology) {
        return RenderPipelineDescriptor.builder(name)
                .shader(DUMMY_SHADER)
                .vertexLayout(SLOT_VERTEX_LAYOUT)
                .primitiveTopology(topology)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .standard2dProfile(Standard2DProfile.TEXTURED_COLOR)
                .textureSlotCount(4)
                .texSlotAttributeByteOffset(TEX_SLOT_OFFSET)
                .premultipliedAlphaAddBatching(true)
                .build();
    }

    private static RenderPipelineDescriptor dynamicStencilWriteDescriptor(final String name) {
        return RenderPipelineDescriptor.builder(name)
                .shader(DUMMY_SHADER)
                .vertexLayout(SLOT_VERTEX_LAYOUT)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilState(StencilState.enabled(CompareFunc.ALWAYS, 1, 0xFF, 0xFF,
                        StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE))
                .dynamicStencilRef(true)
                .alphaTestMode(AlphaTestMode.NOT_EQUAL_ZERO)
                .standard2dProfile(Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD)
                .textureSlotCount(4)
                .texSlotAttributeByteOffset(TEX_SLOT_OFFSET)
                .build();
    }

    private static RenderPipelineDescriptor dynamicStencilEqualDescriptor(final String name) {
        return RenderPipelineDescriptor.builder(name)
                .shader(DUMMY_SHADER)
                .vertexLayout(SLOT_VERTEX_LAYOUT)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilState(StencilState.enabled(CompareFunc.EQUAL, 1, 0xFF, 0xFF,
                        StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP))
                .dynamicStencilRef(true)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .standard2dProfile(Standard2DProfile.TEXTURED_COLOR)
                .textureSlotCount(4)
                .texSlotAttributeByteOffset(TEX_SLOT_OFFSET)
                .premultipliedAlphaAddBatching(true)
                .build();
    }

    private static void writeQuadSlot0(final ByteBuffer dst, final int off, final float x) {
        for (int v = 0; v < 4; v++) {
            final int p = off + v * VERTEX_STRIDE;
            dst.putFloat(p, x + v);
            dst.putFloat(p + 4, 0.0f);
            dst.putFloat(p + 8, 0.0f);
            dst.putFloat(p + 12, 0.0f);
            dst.putInt(p + 16, 0xFFFFFFFF);
            dst.putFloat(p + TEX_SLOT_OFFSET, 0.0f);
        }
    }

    private static void writeVerticesWithSlot(final ByteBuffer dst, final int off, final int count, final float slot) {
        for (int v = 0; v < count; v++) {
            final int p = off + v * VERTEX_STRIDE;
            dst.putFloat(p, v);
            dst.putFloat(p + 4, 0.0f);
            dst.putFloat(p + 8, 0.0f);
            dst.putFloat(p + 12, 0.0f);
            dst.putInt(p + 16, 0xFFFFFFFF);
            dst.putFloat(p + TEX_SLOT_OFFSET, slot);
        }
    }

    @Test
    void validatesDescriptorPreconditionsForPremultAndDynamicStencil() {
        assertThrows(IllegalArgumentException.class, () -> RenderPipelineDescriptor.builder("bad_premult")
                .shader(DUMMY_SHADER)
                .vertexLayout(SLOT_VERTEX_LAYOUT)
                .textureSlotCount(1)
                .premultipliedAlphaAddBatching(true)
                .build());

        assertThrows(IllegalArgumentException.class, () -> RenderPipelineDescriptor.builder("bad_stencil_ref")
                .shader(DUMMY_SHADER)
                .vertexLayout(SLOT_VERTEX_LAYOUT)
                .stencilState(StencilState.INHERIT)
                .dynamicStencilRef(true)
                .build());
    }

    @Test
    void mergesAlphaAndAddIntoPremultipliedBatchAndPreservesPassthroughOnPersistentTier1() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 16 * 1024, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(
                    premultQuadDescriptor("std2d_premult_quads", PrimitiveTopology.TRIANGLES));

            final CommandEncoder enc = host.createEncoder();
            enc.drawQuads(pipeline, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 1f));
            enc.drawQuads(pipeline, BlendMode.ADDITIVE, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, 2f));
            enc.drawQuads(pipeline, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 3f));
            enc.drawQuads(pipeline, BlendMode.ADDITIVE, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 4f));
            enc.drawQuads(pipeline, BlendMode.DISABLED, 12, 1, (dst, off) -> writeQuadSlot0(dst, off, 5f));
            host.execute(enc.seal());

            // 前 4 条 ALPHA/ADD 合并为 1 个预乘批次，第 5 条 DISABLED 单独成批。
            assertEquals(2, backend.drawCalls.size());
            assertEquals(24, backend.drawCalls.get(0).count());
            assertTrue(backend.drawStates.get(0).blendEnabled());
            assertEquals(GL11.GL_ONE, backend.drawStates.get(0).blendSrcRgb());
            assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, backend.drawStates.get(0).blendDstRgb());
            assertEquals(10, backend.drawCalls.get(0).boundTextures()[0]);
            assertEquals(11, backend.drawCalls.get(0).boundTextures()[1]);

            assertEquals(6, backend.drawCalls.get(1).count());
            assertFalse(backend.drawStates.get(1).blendEnabled());

            final ByteBuffer vbo = backend.buffers.get(host.streamingBuffer().bufferId());
            // Quad 0: slot 0 + ALPHA(0) = 0
            assertEquals(0.0f, vbo.getFloat(0 * 4 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            // Quad 1: slot 1 + ADD(16) = 17
            assertEquals(17.0f, vbo.getFloat(1 * 4 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            // Quad 2: slot 0 + ALPHA(0) = 0
            assertEquals(0.0f, vbo.getFloat(2 * 4 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            // Quad 3: slot 0 + ADD(16) = 16
            assertEquals(16.0f, vbo.getFloat(3 * 4 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            // Quad 4 (次批次首顶点): slot 0 + PASSTHROUGH(32) = 32
            final int batch1Base = backend.drawCalls.get(1).first() * VERTEX_STRIDE;
            assertEquals(32.0f, vbo.getFloat(batch1Base + TEX_SLOT_OFFSET));
        }
    }

    @Test
    void premultBatchingCoversNonPersistentDeferredArraysAndDirectSingleSlice() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities().withoutBufferStorage());
        try (FlareGlHost host = FlareGlHost.create(backend, 32 * 1024, 4)) {
            final RenderPipeline triPipeline = host.registerPipeline(
                    premultQuadDescriptor("std2d_premult_arrays", PrimitiveTopology.TRIANGLES));
            final RenderPipeline stripPipeline = host.registerPipeline(
                    premultQuadDescriptor("std2d_premult_strip", PrimitiveTopology.TRIANGLE_STRIP));

            final CommandEncoder enc = host.createEncoder();
            enc.drawArrays(triPipeline, BlendMode.ALPHA, 20, 3, (dst, off) -> writeVerticesWithSlot(dst, off, 3, 0.0f));
            enc.drawArrays(triPipeline, BlendMode.ADDITIVE, 21, 3, (dst, off) -> writeVerticesWithSlot(dst, off, 3, 0.0f));
            // 非合批单切片（TRIANGLE_STRIP）同样需要编码 ADD(16) 与 PREMULTIPLIED_ALPHA。
            enc.drawArrays(stripPipeline, BlendMode.ADDITIVE, 22, 4, (dst, off) -> writeVerticesWithSlot(dst, off, 4, 0.0f));
            // 显式多纹理：保留顶点中已有槽位 2 并叠加 ADD(16) -> 18。
            enc.drawQuads(triPipeline, BlendMode.ADDITIVE, new int[]{30, 31, 32}, 3, 1,
                    (dst, off) -> writeVerticesWithSlot(dst, off, 4, 2.0f));
            host.execute(enc.seal());

            assertEquals(3, backend.drawCalls.size());
            // Batch 0: 两条 TRIANGLES 合并为 6 顶点
            assertEquals(6, backend.drawCalls.get(0).count());
            assertEquals(GL11.GL_ONE, backend.drawStates.get(0).blendSrcRgb());
            assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, backend.drawStates.get(0).blendDstRgb());
            // Batch 1: TRIANGLE_STRIP 4 顶点
            assertEquals(4, backend.drawCalls.get(1).count());
            assertEquals(GL11.GL_ONE, backend.drawStates.get(1).blendSrcRgb());
            // Batch 2: 显式多纹理 Quad
            assertEquals(6, backend.drawCalls.get(2).count());

            final ByteBuffer vbo = backend.buffers.get(host.streamingBuffer().bufferId());
            // TRIANGLES: 前 3 顶点 slot=0，后 3 顶点 slot=17 (1 + 16)
            assertEquals(0.0f, vbo.getFloat(0 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            assertEquals(17.0f, vbo.getFloat(3 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            // TRIANGLE_STRIP 紧跟在 6 顶点之后，slot=16 (0 + 16)
            assertEquals(16.0f, vbo.getFloat(6 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            // 显式多纹理 Quad 紧跟在 10 顶点之后，原槽位 2 + ADD(16) = 18
            assertEquals(18.0f, vbo.getFloat(10 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
        }
    }

    @Test
    void tier2FallbackKeepsOriginalDynamicBlendModesWithoutPremultPatching() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 16 * 1024, 4)) {
            host.setLegacyFallbackEnabled(true);
            final RenderPipeline pipeline = host.registerPipeline(
                    premultQuadDescriptor("std2d_tier2_blend", PrimitiveTopology.TRIANGLES));

            final CommandEncoder enc = host.createEncoder();
            enc.drawQuads(pipeline, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 1f));
            enc.drawQuads(pipeline, BlendMode.ADDITIVE, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 2f));
            host.execute(enc.seal());

            assertEquals(2, backend.drawCalls.size());
            assertEquals(GL11.GL_SRC_ALPHA, backend.drawStates.get(0).blendSrcRgb());
            assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, backend.drawStates.get(0).blendDstRgb());
            assertEquals(GL11.GL_SRC_ALPHA, backend.drawStates.get(1).blendSrcRgb());
            assertEquals(GL11.GL_ONE, backend.drawStates.get(1).blendDstRgb());

            final ByteBuffer vbo = backend.buffers.get(host.streamingBuffer().bufferId());
            assertEquals(0.0f, vbo.getFloat(0 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
            assertEquals(0.0f, vbo.getFloat(4 * VERTEX_STRIDE + TEX_SLOT_OFFSET));
        }
    }

    @Test
    void dynamicStencilRefIncrementsWrapsProtectsScissorAndRestoresLegacyState() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.stencilBits = 2; // maxRef = 3，用于直接验证回绕与清屏时机
        backend.scissorTestEnabled = true;
        backend.clearStencilValue = 7;
        backend.stencilEnabled = false;
        backend.stencilFunc = GL11.GL_NOTEQUAL;
        backend.stencilRef = 42;
        backend.stencilValueMask = 0x0F;
        backend.stencilWriteMask = 0x33;

        try (FlareGlHost host = FlareGlHost.create(backend, 16 * 1024, 4)) {
            final RenderPipeline writePipe = host.registerPipeline(dynamicStencilWriteDescriptor("st_write"));
            final RenderPipeline eqPipe = host.registerPipeline(dynamicStencilEqualDescriptor("st_eq"));
            // 模拟宿主创建前驱动已存在非默认 scissor/clearStencil 状态，首次清屏须各回读一次。
            host.stateTracker().invalidateLegacyScissorEnabled();
            host.stateTracker().invalidateLegacyClearStencil();

            final CommandEncoder enc = host.createEncoder();
            // 4 个连续模板作用域：1, 2, 3（共用一次初始清屏），第 4 个回绕为 1（触发第二次清屏）。
            for (int i = 0; i < 4; i++) {
                enc.nextStencilRef();
                final float x = i;
                enc.drawQuads(writePipe, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, x));
                enc.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, x));
                enc.drawQuads(eqPipe, BlendMode.ADDITIVE, 12, 1, (dst, off) -> writeQuadSlot0(dst, off, x));
            }
            host.execute(enc.seal());

            // 每个作用域 2 批（write 1 批 + eq ALPHA/ADD 合为 1 批），共 8 批。
            assertEquals(8, backend.drawCalls.size());
            assertEquals(1, backend.drawStates.get(0).stencilRef());
            assertEquals(1, backend.drawStates.get(1).stencilRef());
            assertEquals(2, backend.drawStates.get(2).stencilRef());
            assertEquals(2, backend.drawStates.get(3).stencilRef());
            assertEquals(3, backend.drawStates.get(4).stencilRef());
            assertEquals(3, backend.drawStates.get(5).stencilRef());
            assertEquals(1, backend.drawStates.get(6).stencilRef());
            assertEquals(1, backend.drawStates.get(7).stencilRef());

            final long stencilClearCount = backend.calls.stream()
                    .filter(c -> c.equals("clear:" + GL11.GL_STENCIL_BUFFER_BIT))
                    .count();
            assertEquals(2L, stencilClearCount);
            // 动态模板清屏必须走跟踪缓存：只在首次未知时各查询一次，后续清屏零查询。
            assertEquals(1L, backend.calls.stream()
                    .filter(c -> c.equals("isEnabled:" + GL11.GL_SCISSOR_TEST)).count());
            assertEquals(1L, backend.calls.stream()
                    .filter(c -> c.equals("getInteger:" + GL11.GL_STENCIL_CLEAR_VALUE)).count());

            // 验证清屏保护与兼容域完整还原。
            assertTrue(backend.scissorTestEnabled);
            assertEquals(7, backend.clearStencilValue);
            assertFalse(backend.stencilEnabled);
            assertEquals(GL11.GL_NOTEQUAL, backend.stencilFunc);
            assertEquals(42, backend.stencilRef);
            assertEquals(0x0F, backend.stencilValueMask);
            assertEquals(0x33, backend.stencilWriteMask);
        }
    }

    @Test
    void dynamicStencilClearReusesTrackedScissorAndClearStencilUntilInvalidated() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.stencilBits = 2;
        backend.scissorTestEnabled = true;
        backend.clearStencilValue = 7;

        try (FlareGlHost host = FlareGlHost.create(backend, 16 * 1024, 4)) {
            final RenderPipeline writePipe = host.registerPipeline(dynamicStencilWriteDescriptor("st_write_tracked"));
            final RenderPipeline eqPipe = host.registerPipeline(dynamicStencilEqualDescriptor("st_eq_tracked"));

            // 显式通知一次，使两项在干净上下文下即为已知。
            host.stateTracker().onLegacyScissorEnabled(true);
            host.stateTracker().onLegacyClearStencil(7);
            backend.clearCallLog();

            final CommandEncoder enc = host.createEncoder();
            for (int i = 0; i < 4; i++) {
                enc.nextStencilRef();
                final float x = i;
                enc.drawQuads(writePipe, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, x));
                enc.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, x));
            }
            host.execute(enc.seal());

            assertEquals(0L, backend.calls.stream()
                    .filter(c -> c.equals("isEnabled:" + GL11.GL_SCISSOR_TEST)).count());
            assertEquals(0L, backend.calls.stream()
                    .filter(c -> c.equals("getInteger:" + GL11.GL_STENCIL_CLEAR_VALUE)).count());
            assertTrue(backend.scissorTestEnabled);
            assertEquals(7, backend.clearStencilValue);

            // 失效后下一次清屏必须各回读一次，并缓存结果供后续清屏复用。
            backend.clearCallLog();
            backend.scissorTestEnabled = false;
            backend.clearStencilValue = 5;
            host.stateTracker().invalidateLegacyScissorEnabled();
            host.stateTracker().invalidateLegacyClearStencil();
            final CommandEncoder enc2 = host.createEncoder();
            // 当前 ref=1，再推进两次到 3，第三次回绕才会触发清屏。
            enc2.nextStencilRef();
            enc2.nextStencilRef();
            enc2.nextStencilRef();
            enc2.drawQuads(writePipe, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 0f));
            enc2.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, 0f));
            host.execute(enc2.seal());

            assertEquals(1L, backend.calls.stream()
                    .filter(c -> c.equals("isEnabled:" + GL11.GL_SCISSOR_TEST)).count());
            assertEquals(1L, backend.calls.stream()
                    .filter(c -> c.equals("getInteger:" + GL11.GL_STENCIL_CLEAR_VALUE)).count());
            assertFalse(backend.scissorTestEnabled);
            assertEquals(5, backend.clearStencilValue);
        }
    }

    @Test
    void dynamicStencilRefResetsOnlyWhenLegacyTouchesStencilOrFboAndWorksInDeferredTier2() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities().withoutBufferStorage());
        try (FlareGlHost host = FlareGlHost.create(backend, 16 * 1024, 4)) {
            host.setLegacyFallbackEnabled(true);
            final RenderPipeline writePipe = host.registerPipeline(dynamicStencilWriteDescriptor("st_write_t2"));
            final RenderPipeline eqPipe = host.registerPipeline(dynamicStencilEqualDescriptor("st_eq_t2"));
            final ReplaySession session = host.replaySession();

            final CommandEncoder enc = host.createEncoder();
            enc.nextStencilRef();
            enc.drawQuads(writePipe, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 1f));
            enc.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, 1f));
            // 同一段内推进到 ref=2，验证非持久延迟队列各自保留独立 stencilRef。
            enc.nextStencilRef();
            enc.drawQuads(writePipe, BlendMode.ALPHA, 10, 1, (dst, off) -> writeQuadSlot0(dst, off, 2f));
            enc.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, 2f));
            // 普通兼容域绘制（不动模板与 FBO），之后应继续递增为 ref=3 而不再清屏。
            enc.recordLegacy(() -> { });
            enc.nextStencilRef();
            enc.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, 3f));
            // 兼容域开启模板或切换 FBO 后，下次 nextStencilRef 必须重新清屏并从 1 开始。
            enc.recordLegacy(() -> host.stateTracker().onLegacyBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 5));
            enc.nextStencilRef();
            enc.drawQuads(eqPipe, BlendMode.ALPHA, 11, 1, (dst, off) -> writeQuadSlot0(dst, off, 4f));

            session.executeSegment(enc.seal());
            session.ensureLegacy();

            assertEquals(6, backend.drawCalls.size());
            assertEquals(1, backend.drawStates.get(0).stencilRef());
            assertEquals(1, backend.drawStates.get(1).stencilRef());
            assertEquals(2, backend.drawStates.get(2).stencilRef());
            assertEquals(2, backend.drawStates.get(3).stencilRef());
            assertEquals(3, backend.drawStates.get(4).stencilRef());
            assertEquals(1, backend.drawStates.get(5).stencilRef());

            final long stencilClearCount = backend.calls.stream()
                    .filter(c -> c.equals("clear:" + GL11.GL_STENCIL_BUFFER_BIT))
                    .count();
            assertEquals(2L, stencilClearCount);
        }
    }
}
