package github.kasuminova.flare2d;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.pass.LoadOp;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderPassScope;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.StencilMode;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RenderPassStateMachineTest {

    private static RenderPipeline registerTestPipeline(final FlareGlHost host, final String name, final int slots) {
        final VertexLayout layout = VertexLayout.builder(16)
                .floatAttribute(0, 4, 0, 1)
                .build();
        final ShaderSource shader = new ShaderSource(
                name,
                "vert",
                "frag",
                List.of(),
                List.of("oMaterial", "oNormal", "oSurface")
        );
        return host.registerPipeline(RenderPipelineDescriptor.builder(name)
                .shader(shader)
                .vertexLayout(layout)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(4)
                .dynamicBlend(true)
                .textureSlotCount(slots)
                .texSlotAttributeByteOffset(-1)
                .build());
    }

    @Test
    void encoderRejectsNestedPassUnclosedSealAndLegacyInsidePass() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final FlareGlHost host = FlareGlHost.create(backend);
        final RenderTarget backbuffer = RenderTarget.defaultBackbuffer(1280, 720);
        final RenderPassDescriptor passDesc = RenderPassDescriptor.builder(backbuffer).build();
        final CommandEncoder encoder = host.createEncoder();

        assertThrows(IllegalStateException.class, encoder::endRenderPass);

        encoder.beginRenderPass(passDesc);
        assertTrue(encoder.isInRenderPass());
        assertThrows(IllegalStateException.class, () -> encoder.beginRenderPass(passDesc));
        assertThrows(IllegalStateException.class, () -> encoder.recordLegacy(() -> {}));
        assertThrows(IllegalStateException.class, encoder::seal);

        encoder.endRenderPass();
        assertFalse(encoder.isInRenderPass());
        final CommandSegment segment = encoder.seal();
        assertEquals(2, segment.entryCount());
    }

    @Test
    void loadOpClearClearsOnceWhileLoadAndDontCareNeverClear() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final FlareGlHost host = FlareGlHost.create(backend);
        final RenderTarget target = host.createRenderTarget(RenderTargetDescriptor.builder("mrt")
                .size(800, 600)
                .colorAttachments(11, 12, 13)
                .stencilAttachment(true)
                .build());
        final ReplaySession session = host.replaySession();

        backend.clearColor[0] = 0.25f;
        backend.clearColor[1] = 0.5f;
        backend.clearColor[2] = 0.75f;
        backend.clearColor[3] = 1.0f;

        final RenderPassDescriptor clearPass = RenderPassDescriptor.builder(target)
                .colorLoadOp(LoadOp.CLEAR)
                .clearColor(0.0f, 0.0f, 0.0f, 0.0f)
                .stencilLoadOp(LoadOp.CLEAR)
                .clearStencil(0)
                .build();
        try (RenderPassScope scope = session.beginRenderPass(clearPass)) {
            assertTrue(scope.isOpen());
            assertThrows(IllegalStateException.class, () -> session.beginRenderPass(clearPass));
        }
        assertEquals(1L, backend.calls.stream().filter(c -> c.equals("clear:" + GL11.GL_COLOR_BUFFER_BIT)).count());
        assertEquals(1L, backend.calls.stream().filter(c -> c.equals("clear:" + GL11.GL_STENCIL_BUFFER_BIT)).count());
        assertArrayEquals(new float[] {0.25f, 0.5f, 0.75f, 1.0f}, backend.clearColor);

        backend.clearCallLog();
        final RenderPassDescriptor loadPass = RenderPassDescriptor.builder(target)
                .colorLoadOp(LoadOp.LOAD)
                .stencilLoadOp(LoadOp.DONT_CARE)
                .build();
        try (RenderPassScope scope = session.beginRenderPass(loadPass)) {
            assertTrue(scope.isOpen());
        }
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("clear:")).count());
    }

    @Test
    void passScopeRestoresAllModifiedStatesIncludingHighTextureSlotsSsboStencilAndMasks() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.currentDrawFramebuffer = 7;
        backend.currentReadFramebuffer = 9;
        backend.viewport[0] = 10;
        backend.viewport[1] = 20;
        backend.viewport[2] = 640;
        backend.viewport[3] = 480;
        backend.depthTestEnabled = true;
        backend.scissorTestEnabled = true;
        backend.scissorBox[0] = 1;
        backend.scissorBox[1] = 2;
        backend.scissorBox[2] = 300;
        backend.scissorBox[3] = 200;
        backend.cullFaceEnabled = true;
        backend.currentGenericSsbo = 55;
        backend.stencilWriteMask = 0x7F;
        backend.stencilFunc = GL11.GL_NOTEQUAL;
        backend.stencilRef = 4;
        backend.stencilValueMask = 0x0F;
        backend.stencilFail = GL11.GL_INCR;
        backend.stencilDepthFail = GL11.GL_DECR;
        backend.stencilPass = GL11.GL_INVERT;
        backend.clearStencilValue = 3;
        backend.colorMaskR = true;
        backend.colorMaskG = false;
        backend.colorMaskB = true;
        backend.colorMaskA = true;
        backend.boundTex2d[0] = 42;
        backend.currentActiveTextureUnit = GL13.GL_TEXTURE2;

        final FlareGlHost host = FlareGlHost.create(backend);
        host.stateTracker().invalidateLegacyUnknown();
        final RenderTarget target = host.createRenderTarget(RenderTargetDescriptor.builder("mrt-restore")
                .size(1920, 1080)
                .colorAttachments(21, 22, 23)
                .stencilAttachment(true)
                .build());
        final RenderPipeline pipeline = registerTestPipeline(host, "mrt-32", 32);

        final int[] textures = new int[20];
        for (int i = 0; i < textures.length; i++) {
            textures[i] = 500 + i;
        }

        final RenderPassDescriptor passDesc = RenderPassDescriptor.builder(target)
                .viewport(0, 0, 1920, 1080)
                .disableScissor()
                .disableDepthTest(true)
                .disableCullFace(true)
                .colorLoadOp(LoadOp.CLEAR)
                .build();

        final RenderPassScope scope = host.replaySession().beginRenderPass(passDesc);
        try {
            scope.bindStorageBuffer(7, 888);
            scope.clearStencil(0);
            scope.setStencilState(0xFF, GL11.GL_ALWAYS, 1, 0xFF, GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);
            scope.setColorWriteMask(1, false, false, false, false);
            scope.setColorWriteMask(2, false, false, false, false);

            final RingSlice slice = host.streamingBuffer().write(16, 16, (dst, off) -> dst.putFloat(off, 1.0f));
            scope.drawInstanced(
                    pipeline,
                    slice,
                    BlendMode.ALPHA,
                    StencilMode.ENABLED,
                    AlphaTestMode.INHERIT,
                    textures,
                    textures.length,
                    1,
                    true
            );
            assertEquals(516, backend.boundTex2d[16]);
            assertEquals(519, backend.boundTex2d[19]);
            assertEquals(888, backend.ssboIndexedBindings.get(7));
        } finally {
            scope.close();
            // 验证重复 close 幂等
            scope.close();
        }

        assertFalse(scope.isOpen());
        assertFalse(host.replaySession().hasActiveRenderPass());
        assertThrows(IllegalStateException.class, () -> scope.clearStencil(0));

        assertEquals(7, backend.currentDrawFramebuffer);
        assertEquals(9, backend.currentReadFramebuffer);
        assertArrayEquals(new int[] {10, 20, 640, 480}, backend.viewport);
        assertTrue(backend.depthTestEnabled);
        assertTrue(backend.scissorTestEnabled);
        assertArrayEquals(new int[] {1, 2, 300, 200}, backend.scissorBox);
        assertTrue(backend.cullFaceEnabled);
        assertEquals(0, backend.ssboIndexedBindings.get(7));
        assertEquals(55, backend.currentGenericSsbo);
        assertEquals(0x7F, backend.stencilWriteMask);
        assertEquals(GL11.GL_NOTEQUAL, backend.stencilFunc);
        assertEquals(4, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(GL11.GL_INCR, backend.stencilFail);
        assertEquals(GL11.GL_DECR, backend.stencilDepthFail);
        assertEquals(GL11.GL_INVERT, backend.stencilPass);
        assertEquals(3, backend.clearStencilValue);
        assertTrue(backend.colorMaskR);
        assertFalse(backend.colorMaskG);
        assertTrue(backend.colorMaskB);
        assertTrue(backend.colorMaskA);
        assertEquals(42, backend.boundTex2d[0]);
        assertEquals(0, backend.boundTex2d[16]);
        assertEquals(0, backend.boundTex2d[19]);
        assertEquals(GL13.GL_TEXTURE2, backend.currentActiveTextureUnit);
    }

    @Test
    void incompleteOffscreenRenderTargetCleansUpAndRestoresPreviousFramebuffers() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.currentDrawFramebuffer = 14;
        backend.currentReadFramebuffer = 15;
        backend.framebufferStatus = GL30.GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT;

        final FlareGlHost host = FlareGlHost.create(backend);
        final RenderTarget target = host.createRenderTarget(RenderTargetDescriptor.builder("broken-fbo")
                .size(256, 256)
                .colorAttachments(31)
                .stencilAttachment(true)
                .build());

        assertThrows(IllegalStateException.class, () -> target.prepare(host.contextEpoch()));
        assertFalse(target.isReady());
        assertEquals(0, target.framebufferId());
        assertEquals(14, backend.currentDrawFramebuffer);
        assertEquals(15, backend.currentReadFramebuffer);
        assertTrue(backend.calls.stream().anyMatch(c -> c.startsWith("deleteFramebuffer:")));
        assertTrue(backend.calls.stream().anyMatch(c -> c.startsWith("deleteRenderbuffer:")));
    }

    @Test
    void encodedPassDrawCopyAndReadPixelsReplayInExactOrder() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final FlareGlHost host = FlareGlHost.create(backend);
        host.stateTracker().invalidateLegacyUnknown();
        final RenderTarget backbuffer = RenderTarget.defaultBackbuffer(640, 360);
        final RenderPipeline pipeline = registerTestPipeline(host, "geom", 1);

        final CommandEncoder encoder = host.createEncoder();
        final ByteBuffer readback = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        encoder.beginRenderPass(RenderPassDescriptor.builder(backbuffer).colorLoadOp(LoadOp.CLEAR).build());
        encoder.drawArrays(pipeline, BlendMode.ALPHA, 77, 3, (dst, off) -> {
            for (int i = 0; i < 12; i++) {
                dst.putFloat(off + i * Float.BYTES, i);
            }
        });
        encoder.drawIndexed(pipeline, BlendMode.ADDITIVE, 78, 900, 6, GL11.GL_UNSIGNED_SHORT, 0L, 4, (dst, off) -> {
            for (int i = 0; i < 16; i++) {
                dst.putFloat(off + i * Float.BYTES, i);
            }
        });
        encoder.copyBuffer(101, 0L, 102, 64L, 128L);
        encoder.readPixels(0, 0, 2, 2, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readback);
        encoder.endRenderPass();

        host.execute(encoder.seal());

        assertEquals(2, backend.drawCalls.size());
        assertEquals("drawArrays", backend.drawCalls.get(0).kind());
        assertEquals(3, backend.drawCalls.get(0).count());
        assertEquals("drawElementsBaseVertex", backend.drawCalls.get(1).kind());
        assertEquals(6, backend.drawCalls.get(1).count());
        assertTrue(backend.calls.contains("copyBufferSubData:36662:36663:0:64:128"));
        assertTrue(backend.calls.contains("readPixels:0:0:2x2"));
        assertFalse(host.replaySession().hasActiveRenderPass());
    }

    @Test
    void offscreenReadPixelsSwitchesAndRestoresReadFramebuffer() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.currentDrawFramebuffer = 5;
        backend.currentReadFramebuffer = 9;
        backend.currentRenderbuffer = 12;

        final FlareGlHost host = FlareGlHost.create(backend);
        host.stateTracker().invalidateLegacyUnknown();
        final RenderTarget target = host.createRenderTarget(RenderTargetDescriptor.builder("offscreen-read")
                .size(128, 128)
                .colorAttachments(41)
                .stencilAttachment(true)
                .build());
        final ByteBuffer dst = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());

        try (RenderPassScope scope = host.replaySession().beginRenderPass(RenderPassDescriptor.builder(target).build())) {
            assertEquals(12, backend.currentRenderbuffer);
            scope.readPixels(0, 0, 2, 2, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, dst);
            assertEquals(target.framebufferId(), backend.lastReadPixelsReadFbo);
            assertEquals(9, backend.currentReadFramebuffer);
        }
        assertEquals(5, backend.currentDrawFramebuffer);
        assertEquals(9, backend.currentReadFramebuffer);
    }

    @Test
    void passCloseStillRestoresStateWhenFlushOpenBatchFails() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.currentDrawFramebuffer = 6;
        backend.viewport[0] = 0;
        backend.viewport[1] = 0;
        backend.viewport[2] = 800;
        backend.viewport[3] = 600;
        backend.currentGenericSsbo = 33;

        final FlareGlHost host = FlareGlHost.create(backend);
        host.stateTracker().invalidateLegacyUnknown();
        final RenderTarget target = host.createRenderTarget(RenderTargetDescriptor.builder("fail-flush")
                .size(320, 240)
                .colorAttachments(51)
                .build());
        final RenderPipeline pipeline = registerTestPipeline(host, "failing-shader", 1);

        final CommandEncoder encoder = host.createEncoder();
        encoder.drawInstanced(pipeline, BlendMode.ALPHA, 10, 1, (dst, off) -> dst.putFloat(off, 1.0f));
        final CommandSegment segment = encoder.seal();

        final RenderPassScope scope = host.replaySession().beginRenderPass(
                RenderPassDescriptor.builder(target).viewport(0, 0, 320, 240).build());
        scope.bindStorageBuffer(3, 999);
        host.replaySession().executeSegment(segment);
        backend.failOnCompileShader = true;

        assertThrows(IllegalStateException.class, scope::close);
        assertFalse(scope.isOpen());
        assertFalse(host.replaySession().hasActiveRenderPass());
        assertEquals(6, backend.currentDrawFramebuffer);
        assertArrayEquals(new int[] {0, 0, 800, 600}, backend.viewport);
        assertEquals(0, backend.ssboIndexedBindings.get(3));
        assertEquals(33, backend.currentGenericSsbo);
    }

    @Test
    void preparePipelineCompileSyncsPassProgramAndUploadBufferPreservesVaoEboAndUbo() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.currentGenericUbo = 71;
        backend.currentGenericSsbo = 72;
        backend.currentVao0ElementArrayBuffer = 73;

        final FlareGlHost host = FlareGlHost.create(backend);
        host.stateTracker().invalidateLegacyUnknown();
        final RenderTarget backbuffer = RenderTarget.defaultBackbuffer(640, 360);
        final RenderPipeline pipelineA = registerTestPipeline(host, "pipe-a", 1);
        final RenderPipeline pipelineB = registerTestPipeline(host, "pipe-b", 1);

        final RingSlice slice = host.streamingBuffer().write(16, 16, (dst, off) -> dst.putFloat(off, 1.0f));
        try (RenderPassScope scope = host.replaySession().beginRenderPass(RenderPassDescriptor.builder(backbuffer).build())) {
            scope.drawIndexed(
                    pipelineA, slice, 600, 3, GL11.GL_UNSIGNED_SHORT, 0L, 0, true,
                    BlendMode.ALPHA, StencilMode.INHERIT, AlphaTestMode.INHERIT, new int[] {10}, 1);
            assertEquals(600, backend.vaoElementArrayBuffers.get(pipelineA.vaoId()));

            // 在活动通道内编译另一管线，随后向 pipelineA 设置 uniform 必须切回 pipelineA 的程序
            host.replaySession().preparePipeline(pipelineB, slice.bufferId(), 0L);
            assertEquals(pipelineB.programId(), backend.currentProgram);
            scope.setUniform4f(pipelineA, "uOrtho", 1f, 2f, 3f, 4f);
            assertEquals(pipelineA.programId(), backend.currentProgram);

            final CommandEncoder uploadEncoder = host.createEncoder();
            uploadEncoder.uploadBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 601, 0L, 4, (dst, off) -> dst.putInt(off, 1));
            uploadEncoder.uploadBuffer(GL31.GL_UNIFORM_BUFFER, 602, 0L, 4, (dst, off) -> dst.putInt(off, 2));
            uploadEncoder.uploadBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 603, 0L, 4, (dst, off) -> dst.putInt(off, 3));
            host.replaySession().executeSegment(uploadEncoder.seal());

            assertEquals(600, backend.vaoElementArrayBuffers.get(pipelineA.vaoId()));
            assertEquals(71, backend.currentGenericUbo);
            assertEquals(72, backend.currentGenericSsbo);
        }
        assertEquals(73, backend.currentVao0ElementArrayBuffer);
    }

    @Test
    void renderPassRestoresSeparateFrontAndBackStencilParameters() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.stencilMaskSeparate(GL11.GL_FRONT, 0x55);
        backend.stencilMaskSeparate(GL11.GL_BACK, 0xAA);
        backend.stencilFuncSeparate(GL11.GL_FRONT, GL11.GL_EQUAL, 2, 0x0F);
        backend.stencilFuncSeparate(GL11.GL_BACK, GL11.GL_LESS, 4, 0xF0);
        backend.stencilOpSeparate(GL11.GL_FRONT, GL11.GL_REPLACE, GL11.GL_KEEP, GL11.GL_INCR);
        backend.stencilOpSeparate(GL11.GL_BACK, GL11.GL_ZERO, GL11.GL_INVERT, GL11.GL_DECR);

        final FlareGlHost host = FlareGlHost.create(backend);
        final RenderTarget backbuffer = RenderTarget.defaultBackbuffer(640, 360);
        try (RenderPassScope scope = host.replaySession().beginRenderPass(
                RenderPassDescriptor.builder(backbuffer).clearStencil(0).build())) {
            scope.setStencilState(0xFF, GL11.GL_ALWAYS, 1, 0xFF, GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
            assertEquals(0xFF, backend.stencilWriteMask);
            assertEquals(0xFF, backend.stencilBackWriteMask);
        }

        assertEquals(0x55, backend.stencilWriteMask);
        assertEquals(0xAA, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(2, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(GL11.GL_LESS, backend.stencilBackFunc);
        assertEquals(4, backend.stencilBackRef);
        assertEquals(0xF0, backend.stencilBackValueMask);
        assertEquals(GL11.GL_REPLACE, backend.stencilFail);
        assertEquals(GL11.GL_KEEP, backend.stencilDepthFail);
        assertEquals(GL11.GL_INCR, backend.stencilPass);
        assertEquals(GL11.GL_ZERO, backend.stencilBackFail);
        assertEquals(GL11.GL_INVERT, backend.stencilBackDepthFail);
        assertEquals(GL11.GL_DECR, backend.stencilBackPass);
    }

}
