package github.kasuminova.flare2d;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlExecutionDomain;
import github.kasuminova.flare2d.state.StencilMode;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FlareDeviceBatchingTest {

    private static final int INSTANCE_STRIDE = 16;

    private static RenderPipelineDescriptor multiTexPipelineDescriptor(final int textureSlots) {
        final VertexLayout layout = VertexLayout.builder(INSTANCE_STRIDE)
                .floatAttribute(0, 2, 0, 1)
                .floatAttribute(1, 1, 8, 1)
                .floatAttribute(2, 1, 12, 1)
                .build();
        return RenderPipelineDescriptor.builder("sprite_multi_tex")
                .shader(ShaderSource.of("sprite", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                .vertexLayout(layout)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(4)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.DISABLED)
                .alphaTestMode(AlphaTestMode.DISABLED)
                .textureSlotCount(textureSlots)
                .texSlotAttributeByteOffset(12)
                .build();
    }

    private static void writeInstance(final ByteBuffer dst, final int off, final float x, final float y, final float scale) {
        dst.putFloat(off, x);
        dst.putFloat(off + 4, y);
        dst.putFloat(off + 8, scale);
        dst.putFloat(off + 12, -1.0f);
    }

    private static byte[] encodeInstance(final float x, final float y, final float scale) {
        final ByteBuffer buf = ByteBuffer.allocate(INSTANCE_STRIDE).order(ByteOrder.nativeOrder());
        writeInstance(buf, 0, x, y, scale);
        return buf.array();
    }

    @Test
    void submitIndexedAppliesVertexOffsetInSliceForBothBaseVertexAndFallbackPaths() {
        final VertexLayout layout = VertexLayout.builder(20)
                .floatAttribute(0, 2, 0, 0)
                .floatAttribute(1, 2, 8, 0)
                .build();
        final RenderPipelineDescriptor desc = RenderPipelineDescriptor.builder("indexed_test")
                .shader(ShaderSource.of("indexed", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                .vertexLayout(layout)
                .primitiveMode(GL11.GL_TRIANGLES)
                .textureSlotCount(1)
                .build();

        // 支持 drawElementsBaseVertex 时：VAO 偏移保持 0，下发 slice.baseElement() + vertexOffsetInSlice。
        final FakeGlBackend modernBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(modernBackend, 4096, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(desc);
            final var slice = new github.kasuminova.flare2d.memory.RingSlice(101, 200, 400, 10, true);
            host.replaySession().submitIndexed(
                    pipeline, slice, 55, 6, GL11.GL_UNSIGNED_SHORT, 0L, 4, true,
                    BlendMode.ALPHA, StencilMode.INHERIT, AlphaTestMode.INHERIT, new int[] {9}, 1);
            assertEquals("drawElementsBaseVertex", modernBackend.drawCalls.get(0).kind());
            assertEquals(14, modernBackend.drawCalls.get(0).first());
            assertEquals(0L, modernBackend.vaoAttribOffsets.get(0));
        }

        // 不支持 drawElementsBaseVertex 时：将 vertexOffsetInSlice 折叠为 VAO 字节偏移（200 + 4 * 20 = 280）。
        final FakeGlBackend fallbackBackend = new FakeGlBackend(new github.kasuminova.flare2d.backend.GlCapabilitiesProfile(
                true, false, false, false, false, false, 8, 16, 16, 10, "Fake", "NoBaseVertex"));
        try (FlareGlHost host = FlareGlHost.create(fallbackBackend, 4096, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(desc);
            final var slice = new github.kasuminova.flare2d.memory.RingSlice(101, 200, 400, 10, false);
            host.replaySession().submitIndexed(
                    pipeline, slice, 55, 6, GL11.GL_UNSIGNED_SHORT, 0L, 4, true,
                    BlendMode.ALPHA, StencilMode.INHERIT, AlphaTestMode.INHERIT, new int[] {9}, 1);
            assertEquals("drawElements", fallbackBackend.drawCalls.get(0).kind());
            assertEquals(280L, fallbackBackend.vaoAttribOffsets.get(0));
            assertThrows(IllegalArgumentException.class, () -> host.replaySession().submitIndexed(
                    pipeline, slice, 55, 6, GL11.GL_UNSIGNED_SHORT, 0L, -1, true,
                    BlendMode.ALPHA, StencilMode.INHERIT, AlphaTestMode.INHERIT, new int[] {9}, 1));
        }
    }

    @Test
    void mergesAdjacentDrawsAcrossSealedSegmentsWithInPlacePageWriteAndSessionContinuity() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            final FlareDevice device = host.publicDevice();
            final RenderPipeline pipeline = device.registerPipeline(multiTexPipelineDescriptor(4));

            final CommandEncoder encA = device.createEncoder();
            encA.drawInstanced(pipeline, null, 101, 1, (dst, off) -> writeInstance(dst, off, 1f, 2f, 1f));
            encA.drawInstanced(pipeline, null, 102, 1, (dst, off) -> writeInstance(dst, off, 3f, 4f, 1f));
            final CommandSegment segA = encA.seal();
            assertTrue(encA.isSealed());
            assertThrows(IllegalStateException.class,
                    () -> encA.drawInstanced(pipeline, null, 101, 1, (dst, off) -> writeInstance(dst, off, 0f, 0f, 1f)));

            final CommandEncoder encB = device.createEncoder();
            encB.drawInstanced(pipeline, BlendMode.ALPHA, 101, 1, (dst, off) -> writeInstance(dst, off, 5f, 6f, 1f));
            encB.drawInstanced(pipeline, null, 103, 1, (dst, off) -> writeInstance(dst, off, 7f, 8f, 1f));
            encB.drawInstanced(pipeline, null, 104, 1, (dst, off) -> writeInstance(dst, off, 9f, 10f, 1f));
            final CommandSegment segB = encB.seal();

            // 连续经 ReplaySession 执行两个段，不强制切回 LEGACY，统一合批一次写入 GPU 持久环缓冲。
            final ReplaySession session = host.replaySession();
            session.executeSegment(segA);
            assertTrue(backend.drawCalls.isEmpty());
            session.executeSegment(segB);
            session.flushOpenBatch();
            assertEquals(GlExecutionDomain.MODERN, host.stateTracker().domain());
            session.ensureLegacy();
            assertEquals(GlExecutionDomain.LEGACY, host.stateTracker().domain());

            assertEquals(1, backend.drawCalls.size());
            final FakeGlBackend.DrawCall draw = backend.drawCalls.get(0);
            assertEquals("drawArraysInstancedBaseInstance", draw.kind());
            assertEquals(5, draw.instanceCount());
            assertEquals(0, draw.baseInstance());
            assertEquals(101, draw.boundTextures()[0]);
            assertEquals(102, draw.boundTextures()[1]);
            assertEquals(103, draw.boundTextures()[2]);
            assertEquals(104, draw.boundTextures()[3]);

            final ByteBuffer uploaded = Objects.requireNonNull(backend.buffers.get(host.streamingBuffer().bufferId()));
            assertEquals(0.0f, uploaded.getFloat(0 * INSTANCE_STRIDE + 12));
            assertEquals(1.0f, uploaded.getFloat(1 * INSTANCE_STRIDE + 12));
            assertEquals(0.0f, uploaded.getFloat(2 * INSTANCE_STRIDE + 12));
            assertEquals(2.0f, uploaded.getFloat(3 * INSTANCE_STRIDE + 12));
            assertEquals(3.0f, uploaded.getFloat(4 * INSTANCE_STRIDE + 12));
            assertEquals(1.0f, uploaded.getFloat(0));
            assertEquals(9.0f, uploaded.getFloat(4 * INSTANCE_STRIDE));
        }
    }

    @Test
    void breaksBatchOnBlendChangeTextureOverflowAndLegacyBarrierWithStrictStateIsolation() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            host.stateTracker().onLegacyUseProgram(3);
            backend.currentProgram = 3;
            host.stateTracker().onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 55);
            backend.currentArrayBuffer = 55;
            host.stateTracker().onLegacyActiveTexture(GL13.GL_TEXTURE0);
            host.stateTracker().onLegacyBindTexture2d(888);
            backend.boundTex2d[0] = 888;
            host.stateTracker().onLegacyEnable(GL11.GL_STENCIL_TEST);
            backend.stencilEnabled = true;

            final RenderPipeline pipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final List<String> executionOrder = new ArrayList<>();

            final CommandEncoder enc1 = host.createEncoder();
            enc1.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            enc1.drawInstanced(pipeline, BlendMode.ALPHA, 11, encodeInstance(2f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            enc1.drawInstanced(pipeline, BlendMode.ALPHA, 12, encodeInstance(3f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            enc1.drawInstanced(pipeline, BlendMode.ADDITIVE, 12, encodeInstance(4f, 0f, 1f), 0, INSTANCE_STRIDE, 1);

            final CommandEncoder enc2 = host.createEncoder();
            enc2.recordLegacy(() -> {
                executionOrder.add("legacy_after_" + backend.drawCalls.size() + "_draws");
                assertEquals(GlExecutionDomain.LEGACY, host.stateTracker().domain());
                assertEquals(3, backend.currentProgram);
                assertEquals(0, backend.currentVao);
                assertEquals(55, backend.currentArrayBuffer);
                assertEquals(GL13.GL_TEXTURE0, backend.currentActiveTextureUnit);
                assertEquals(888, backend.boundTex2d[0]);
                assertEquals(0, backend.boundTex2d[1]);
                assertTrue(backend.stencilEnabled);
            });
            enc2.drawInstanced(pipeline, BlendMode.ALPHA, 20, encodeInstance(5f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            enc2.drawInstanced(pipeline, BlendMode.ALPHA, 21, encodeInstance(6f, 0f, 1f), 0, INSTANCE_STRIDE, 1);

            host.executeAll(new CommandSegment[] {enc1.seal(), enc2.seal()}, 2);

            assertEquals(List.of("legacy_after_3_draws"), executionOrder);
            assertEquals(4, backend.drawCalls.size());
            assertEquals(2, backend.drawCalls.get(0).instanceCount());
            assertEquals(1, backend.drawCalls.get(1).instanceCount());
            assertEquals(1, backend.drawCalls.get(2).instanceCount());
            assertEquals(2, backend.drawCalls.get(3).instanceCount());
            assertEquals(20, backend.drawCalls.get(3).boundTextures()[0]);
            assertEquals(21, backend.drawCalls.get(3).boundTextures()[1]);
        }
    }

    @Test
    void recompilesPipelineAfterContextRecreationAndSupportsGl33Fallback() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.gl33OnlyCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 2048, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandEncoder enc = host.createEncoder();
            enc.drawInstanced(pipeline, null, 7, encodeInstance(1f, 1f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment seg = enc.seal();

            host.execute(seg);
            assertTrue(pipeline.isReady());
            assertFalse(host.streamingBuffer().isPersistent());
            assertEquals(1, backend.programLinkCount);
            assertEquals("drawArraysInstanced", backend.drawCalls.get(0).kind());
            final int firstProgram = pipeline.programId();

            host.onContextRecreated();
            assertFalse(pipeline.isReady());
            assertEquals(2, host.contextEpoch());

            backend.setCapabilities(FakeGlBackend.fullModernCapabilities());
            host.execute(seg);
            assertTrue(pipeline.isReady());
            assertTrue(host.streamingBuffer().isPersistent());
            assertEquals(2, backend.programLinkCount);
            assertTrue(pipeline.programId() != firstProgram);
            assertEquals("drawArraysInstancedBaseInstance", backend.drawCalls.get(1).kind());
        }
    }

    @Test
    void handlesNonDivisibleSegmentStrideAcrossMultipleSegmentsWithoutOverflow() {
        final int stride = 48;
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            final VertexLayout layout = VertexLayout.builder(stride)
                    .floatAttribute(0, 4, 0, 1)
                    .floatAttribute(1, 4, 16, 1)
                    .floatAttribute(2, 4, 32, 1)
                    .build();
            final RenderPipeline pipeline = host.registerPipeline(
                    RenderPipelineDescriptor.builder("stride48")
                            .shader(ShaderSource.of("stride48", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                            .vertexLayout(layout)
                            .textureSlotCount(1)
                            .build()
            );

            final int totalInstances = 120;
            final byte[] batchBytes = new byte[totalInstances * stride];
            final CommandEncoder enc = host.createEncoder();
            enc.drawInstanced(pipeline, null, 77, batchBytes, 0, batchBytes.length, totalInstances);

            host.execute(enc.seal());

            final int renderedInstances = backend.drawCalls.stream()
                    .mapToInt(FakeGlBackend.DrawCall::instanceCount)
                    .sum();
            assertEquals(totalInstances, renderedInstances);
            assertTrue(backend.drawCalls.size() >= 6);
            assertFalse(backend.createdSyncs.isEmpty());
            assertFalse(backend.waitedSyncs.isEmpty());
        }

        try (FlareGlHost tinyHost = FlareGlHost.create(backend, 128, 2)) {
            final VertexLayout hugeLayout = VertexLayout.builder(48)
                    .floatAttribute(0, 4, 0, 1)
                    .build();
            final RenderPipeline pipeline = tinyHost.registerPipeline(
                    RenderPipelineDescriptor.builder("tiny_fail")
                            .shader(ShaderSource.of("tiny_fail", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                            .vertexLayout(hugeLayout)
                            .build()
            );
            final CommandEncoder enc = tinyHost.createEncoder();
            enc.drawInstanced(pipeline, null, 1, new byte[48], 0, 48, 1);
            assertThrows(IllegalArgumentException.class, () -> tinyHost.execute(enc.seal()));
        }
    }

    @Test
    void restoresLegacyDomainAfterModernOnlyExecuteAndOnCompileFailure() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            host.stateTracker().onLegacyUseProgram(9);
            backend.currentProgram = 9;
            host.stateTracker().onLegacyBindVao(4);
            backend.currentVao = 4;
            host.stateTracker().onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 66);
            backend.currentArrayBuffer = 66;
            host.stateTracker().onLegacyActiveTexture(GL13.GL_TEXTURE0);
            host.stateTracker().onLegacyBindTexture2d(512);
            backend.boundTex2d[0] = 512;
            host.stateTracker().onLegacyEnable(GL11.GL_STENCIL_TEST);
            backend.stencilEnabled = true;

            final RenderPipeline okPipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandEncoder modernOnly = host.createEncoder();
            modernOnly.drawInstanced(okPipeline, BlendMode.ADDITIVE, 300, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);

            host.execute(modernOnly.seal());
            assertEquals(GlExecutionDomain.LEGACY, host.stateTracker().domain());
            assertEquals(9, backend.currentProgram);
            assertEquals(4, backend.currentVao);
            assertEquals(66, backend.currentArrayBuffer);
            assertEquals(512, backend.boundTex2d[0]);
            assertTrue(backend.stencilEnabled);

            final RenderPipeline failingPipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandEncoder failingEnc = host.createEncoder();
            failingEnc.drawInstanced(failingPipeline, BlendMode.ALPHA, 301, encodeInstance(3f, 4f, 1f), 0, INSTANCE_STRIDE, 1);

            backend.failOnVertexAttribPointer = true;
            assertThrows(IllegalStateException.class, () -> host.execute(failingEnc.seal()));
            assertFalse(failingPipeline.isReady());
            assertEquals(GlExecutionDomain.LEGACY, host.stateTracker().domain());
            assertEquals(9, backend.currentProgram);
            assertEquals(4, backend.currentVao);
            assertEquals(66, backend.currentArrayBuffer);
            assertEquals(512, backend.boundTex2d[0]);
            assertTrue(backend.stencilEnabled);

            backend.failOnVertexAttribPointer = false;
            host.stateTracker().onLegacyUseProgram(0);
            backend.currentProgram = 0;
            host.stateTracker().onLegacyBindVao(0);
            backend.currentVao = 0;

            final RenderPipeline secondPipeline = host.registerPipeline(multiTexPipelineDescriptor(3));
            final CommandEncoder mixedEnc = host.createEncoder();
            mixedEnc.drawInstanced(okPipeline, BlendMode.ALPHA, 300, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            mixedEnc.drawInstanced(secondPipeline, BlendMode.ALPHA, 302, encodeInstance(2f, 3f, 1f), 0, INSTANCE_STRIDE, 1);

            backend.failOnCompileShader = true;
            assertThrows(IllegalStateException.class, () -> host.execute(mixedEnc.seal()));
            assertEquals(GlExecutionDomain.LEGACY, host.stateTracker().domain());
            assertEquals(0, backend.currentProgram);
            assertEquals(0, backend.currentVao);
            assertEquals(66, backend.currentArrayBuffer);
            assertEquals(512, backend.boundTex2d[0]);
        }
    }

    @Test
    void streamingRingBufferHandlesFenceTimeoutByRetiringPersistentAndThrowsOnWaitFailed() {
        // 超时场景：废弃原持久缓冲（不覆写旧内存）并切到新 orphan 缓冲继续完成上传。
        final FakeGlBackend timeoutBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(
                timeoutBackend, timeoutBackend::probeCapabilities, 128, 2)) {
            final int originalId = ring.ensureInitialized();
            assertTrue(ring.isPersistent());
            ring.upload(new byte[] {1, 2, 3, 4}, 0, 4, 4);
            final ByteBuffer originalMapped = Objects.requireNonNull(timeoutBackend.buffers.get(originalId));
            assertEquals(1, originalMapped.get(0));

            // 填满段 0 和段 1 后触发回绕并模拟超时。
            ring.upload(new byte[60], 0, 60, 4);
            ring.upload(new byte[64], 0, 64, 4);
            timeoutBackend.nextClientWaitStatus = GL32.GL_TIMEOUT_EXPIRED;

            final var slice = ring.upload(new byte[] {9, 8, 7, 6}, 0, 4, 4);
            assertFalse(ring.isPersistent());
            assertFalse(slice.persistent());
            assertTrue(slice.bufferId() != originalId);
            // 原持久缓冲首字节绝未被覆写。
            assertEquals(1, originalMapped.get(0));
            assertEquals(9, Objects.requireNonNull(timeoutBackend.buffers.get(slice.bufferId())).get(0));
        }

        // GL_WAIT_FAILED 场景：直接抛异常且已删除失效 sync 对象。
        final FakeGlBackend failedBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(
                failedBackend, failedBackend::probeCapabilities, 128, 2)) {
            ring.upload(new byte[64], 0, 64, 4);
            ring.upload(new byte[64], 0, 64, 4);
            failedBackend.nextClientWaitStatus = GL32.GL_WAIT_FAILED;
            assertThrows(IllegalStateException.class, () -> ring.upload(new byte[32], 0, 32, 4));
            assertFalse(failedBackend.deletedSyncs.isEmpty());
        }
    }

    @Test
    void streamingRingBufferSupportsDirectByteBufferUploadAndZeroCopyWriter() {
        final FakeGlBackend persistentBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(
                persistentBackend, persistentBackend::probeCapabilities, 3 * 192, 3)) {
            final int id = ring.ensureInitialized();
            assertTrue(id > 0);
            assertTrue(ring.isPersistent());
            assertTrue(ring.lastUploadBoundArrayBuffer());

            final ByteBuffer src = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder());
            src.putFloat(0, 12.5f);
            src.putFloat(44, 3.0f);
            src.position(8).limit(64);

            final var slice1 = ring.upload(src, 0, 48, 48);
            assertEquals(8, src.position());
            assertEquals(64, src.limit());
            assertTrue(slice1.persistent());
            assertEquals(0, slice1.byteOffset());
            assertEquals(0, slice1.baseElement());
            assertFalse(ring.lastUploadBoundArrayBuffer());

            final var slice2 = ring.write(48, 48, (dst, off) -> {
                dst.putFloat(off, 99.25f);
                dst.putFloat(off + 44, 7.0f);
            });
            assertTrue(slice2.persistent());
            assertEquals(48, slice2.byteOffset());
            assertEquals(1, slice2.baseElement());

            final ByteBuffer mapped = Objects.requireNonNull(persistentBackend.buffers.get(id));
            assertEquals(12.5f, mapped.getFloat(0));
            assertEquals(3.0f, mapped.getFloat(44));
            assertEquals(99.25f, mapped.getFloat(48));
            assertEquals(7.0f, mapped.getFloat(92));
        }

        final FakeGlBackend fallbackBackend = new FakeGlBackend(FakeGlBackend.gl33OnlyCapabilities());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(
                fallbackBackend, fallbackBackend::probeCapabilities, 3 * 192, 3)) {
            final var slice1 = ring.write(80, 80, (dst, off) -> dst.putFloat(off, 42.0f));
            assertFalse(slice1.persistent());
            assertTrue(ring.lastUploadBoundArrayBuffer());
            assertEquals(0, slice1.byteOffset());
            assertEquals(0, slice1.baseElement());
            final ByteBuffer fallbackBuf1 = Objects.requireNonNull(fallbackBackend.buffers.get(slice1.bufferId()));
            assertEquals(3 * 192, fallbackBuf1.capacity());
            assertEquals(42.0f, fallbackBuf1.getFloat(0));

            final var slice2 = ring.write(80, 80, (dst, off) -> dst.putFloat(off, 84.0f));
            assertFalse(slice2.persistent());
            assertEquals(slice1.bufferId(), slice2.bufferId());
            assertEquals(80, slice2.byteOffset());
            assertEquals(1, slice2.baseElement());
            final ByteBuffer fallbackBuf2 = Objects.requireNonNull(fallbackBackend.buffers.get(slice2.bufferId()));
            assertEquals(42.0f, fallbackBuf2.getFloat(0));
            assertEquals(84.0f, fallbackBuf2.getFloat(80));
            final long bufferDataCalls = fallbackBackend.calls.stream()
                    .filter(c -> c.startsWith("bufferData:" + GL15.GL_ARRAY_BUFFER + ":"))
                    .count();
            assertEquals(1L, bufferDataCalls);
        }
    }

    @Test
    void nonPersistentLinearOffsetSlicesWorkAcrossInstancedIndexedAndArraysDraws() {
        final VertexLayout vertexLayout = VertexLayout.builder(20)
                .floatAttribute(0, 2, 0, 0)
                .floatAttribute(1, 2, 8, 0)
                .ubyteNormalizedAttribute(2, 4, 16, 0)
                .build();
        final RenderPipelineDescriptor quadDesc = RenderPipelineDescriptor.builder("non_persistent_quad")
                .shader(ShaderSource.of("quad", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                .vertexLayout(vertexLayout)
                .primitiveMode(GL11.GL_TRIANGLES)
                .dynamicBlend(true)
                .textureSlotCount(1)
                .build();

        // GL 4.2 禁用持久映射：非持久切片按步长对齐线性推进，复用 baseInstance 与 baseVertex 且不反复重绑 VAO。
        final FakeGlBackend intelModernBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities().withoutBufferStorage());
        try (FlareGlHost host = FlareGlHost.create(intelModernBackend, 4096, 4)) {
            final RenderPipeline instPipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final RenderPipeline quadPipeline = host.registerPipeline(quadDesc);

            final CommandEncoder enc = host.createEncoder();
            enc.drawInstanced(instPipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            enc.drawInstanced(instPipeline, BlendMode.ADDITIVE, 10, encodeInstance(3f, 4f, 1f), 0, INSTANCE_STRIDE, 1);
            enc.drawQuads(quadPipeline, BlendMode.ALPHA, 11, 1, (dst, off) -> dst.putFloat(off, 5f));
            enc.drawArrays(quadPipeline, BlendMode.ADDITIVE, 11, 3, (dst, off) -> dst.putFloat(off, 7f));
            host.execute(enc.seal());

            assertFalse(host.streamingBuffer().isPersistent());
            assertEquals(4, intelModernBackend.drawCalls.size());
            assertEquals("drawArraysInstancedBaseInstance", intelModernBackend.drawCalls.get(0).kind());
            assertEquals(0, intelModernBackend.drawCalls.get(0).baseInstance());
            assertEquals("drawArraysInstancedBaseInstance", intelModernBackend.drawCalls.get(1).kind());
            assertEquals(1, intelModernBackend.drawCalls.get(1).baseInstance());
            assertEquals("drawElementsBaseVertex", intelModernBackend.drawCalls.get(2).kind());
            assertTrue(intelModernBackend.drawCalls.get(2).first() > 0);
            assertEquals("drawArrays", intelModernBackend.drawCalls.get(3).kind());
            assertTrue(Objects.requireNonNull(intelModernBackend.vaoAttribOffsets.get(0)) > 0L);
        }

        // GL 3.3 无 baseInstance：两次非持久实例化绘制将递增偏移折叠到 VAO 属性指针。
        final FakeGlBackend gl33Backend = new FakeGlBackend(FakeGlBackend.gl33OnlyCapabilities());
        try (FlareGlHost host = FlareGlHost.create(gl33Backend, 4096, 4)) {
            final RenderPipeline instPipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandEncoder enc = host.createEncoder();
            enc.drawInstanced(instPipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            enc.drawInstanced(instPipeline, BlendMode.ADDITIVE, 10, encodeInstance(3f, 4f, 1f), 0, INSTANCE_STRIDE, 1);
            host.execute(enc.seal());

            assertEquals(2, gl33Backend.drawCalls.size());
            assertEquals("drawArraysInstanced", gl33Backend.drawCalls.get(0).kind());
            assertEquals("drawArraysInstanced", gl33Backend.drawCalls.get(1).kind());
            assertEquals(INSTANCE_STRIDE, gl33Backend.vaoAttribOffsets.get(0));
        }
    }

    @Test
    void releasesBatchedSegmentsOnlyAfterFlushAndHandlesMidSegmentFlushAndFailureOnce() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(multiTexPipelineDescriptor(2));
            final AtomicInteger releaseA = new AtomicInteger();
            final AtomicInteger releaseB = new AtomicInteger();
            final AtomicInteger releaseMid = new AtomicInteger();
            final AtomicInteger releaseEmpty = new AtomicInteger();

            final CommandEncoder encA = host.createEncoder();
            encA.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment segA = encA.seal(releaseA::incrementAndGet);
            assertThrows(IllegalStateException.class, () -> encA.seal(() -> {}));

            final CommandEncoder encB = host.createEncoder();
            encB.drawInstanced(pipeline, BlendMode.ALPHA, 11, encodeInstance(2f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment segB = encB.seal(releaseB::incrementAndGet);

            // 跨段合并期间两段 CPU 数据页仍被 pendingPages 引用，冲刷前均不得释放。
            final ReplaySession session = host.replaySession();
            session.executeSegment(segA);
            session.executeSegment(segB);
            assertEquals(0, releaseA.get());
            assertEquals(0, releaseB.get());

            session.flushOpenBatch();
            assertEquals(1, releaseA.get());
            assertEquals(1, releaseB.get());
            // 幂等性验证与释放后禁止重放验证。
            segA.release();
            assertEquals(1, releaseA.get());
            assertThrows(IllegalStateException.class, () -> session.executeSegment(segA));

            // 同一段内前半段触发冲刷后，当前段仍在回放后续条目，必须等整段回放且冲刷完成后才释放一次。
            final CommandEncoder encMid = host.createEncoder();
            encMid.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(3f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            encMid.drawInstanced(pipeline, BlendMode.ADDITIVE, 10, encodeInstance(4f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment segMid = encMid.seal(releaseMid::incrementAndGet);
            session.executeSegment(segMid);
            assertEquals(0, releaseMid.get());
            session.ensureLegacy();
            assertEquals(1, releaseMid.get());

            // 空段绑定回调时同样精确释放一次；无回调编码器 reset() 后旧段自动失效不可继续回放。
            final CommandEncoder encEmpty = host.createEncoder();
            final CommandSegment segEmpty = encEmpty.seal(releaseEmpty::incrementAndGet);
            session.executeSegment(segEmpty);
            assertEquals(1, releaseEmpty.get());

            final CommandEncoder reusable = host.createEncoder();
            reusable.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment staleSeg = reusable.seal();
            reusable.reset();
            assertThrows(IllegalStateException.class, () -> session.executeSegment(staleSeg));

            // 多段回放中途异常时：已滞留前段、出错当前段与未执行后续段全部释放一次，并保留主异常。
            final AtomicInteger releasePre = new AtomicInteger();
            final AtomicInteger releaseBoom = new AtomicInteger();
            final AtomicInteger releaseTail = new AtomicInteger();
            final RuntimeException boom = new IllegalStateException("legacy boom");

            final CommandEncoder encPre = host.createEncoder();
            encPre.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(5f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment segPre = encPre.seal(releasePre::incrementAndGet);

            final CommandEncoder encBoom = host.createEncoder();
            encBoom.recordLegacy(() -> {
                throw boom;
            });
            final CommandSegment segBoom = encBoom.seal(releaseBoom::incrementAndGet);

            final CommandEncoder encTail = host.createEncoder();
            encTail.drawInstanced(pipeline, BlendMode.ALPHA, 11, encodeInstance(6f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            final CommandSegment segTail = encTail.seal(releaseTail::incrementAndGet);

            final IllegalStateException thrown = assertThrows(
                    IllegalStateException.class,
                    () -> host.executeAll(List.of(segPre, segBoom, segTail)));
            assertEquals(boom, thrown);
            assertEquals(1, releasePre.get());
            assertEquals(1, releaseBoom.get());
            assertEquals(1, releaseTail.get());
        }
    }

    @Test
    void deferredLegacyExitPreservesCrossSegmentBatchingAndCoalescesByKey() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareGlHost host = FlareGlHost.create(backend, 8192, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(multiTexPipelineDescriptor(4));
            final ReplaySession session = host.replaySession();
            final Object keyA = new Object();
            final Object keyB = new Object();
            final List<String> order = new ArrayList<>();

            final CommandEncoder enc1 = host.createEncoder();
            enc1.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            enc1.recordDeferredLegacyExit(keyA, () -> order.add("A1"));

            final CommandEncoder enc2 = host.createEncoder();
            enc2.drawInstanced(pipeline, BlendMode.ALPHA, 20, encodeInstance(3f, 4f, 1f), 0, INSTANCE_STRIDE, 1);
            enc2.recordDeferredLegacyExit(keyB, () -> order.add("B1"));

            final CommandEncoder enc3 = host.createEncoder();
            enc3.drawInstanced(pipeline, BlendMode.ALPHA, 30, encodeInstance(5f, 6f, 1f), 0, INSTANCE_STRIDE, 1);
            enc3.recordDeferredLegacyExit(keyA, () -> order.add("A2"));

            session.executeSegment(enc1.seal());
            session.executeSegment(enc2.seal());
            session.executeSegment(enc3.seal());

            assertEquals(0, backend.drawCalls.size());
            assertTrue(order.isEmpty());

            session.ensureLegacy();
            assertEquals(1, backend.drawCalls.size());
            assertEquals(3, backend.drawCalls.get(0).instanceCount());
            assertEquals(List.of("B1", "A2"), order);

            order.clear();
            final CommandEncoder encLegacy = host.createEncoder();
            encLegacy.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(7f, 8f, 1f), 0, INSTANCE_STRIDE, 1);
            encLegacy.recordDeferredLegacyExit(keyA, () -> order.add("deferred"));
            encLegacy.recordLegacy(() -> order.add("legacy"));
            session.executeSegment(encLegacy.seal());
            assertEquals(List.of("deferred", "legacy"), order);

            order.clear();
            final CommandEncoder encInherit = host.createEncoder();
            encInherit.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 1f, 1f), 0, INSTANCE_STRIDE, 1);
            encInherit.recordDeferredLegacyExit(keyA, () -> {
                order.add("syncTex");
                host.stateTracker().onLegacyBindTexture2d(777);
                backend.boundTex2d[0] = 777;
            });
            encInherit.drawInstanced(pipeline, BlendMode.ALPHA, CommandEncoder.TEXTURE_INHERIT_LEGACY,
                    encodeInstance(2f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            session.executeSegment(encInherit.seal());
            session.ensureLegacy();
            assertEquals(List.of("syncTex"), order);
            assertEquals(777, backend.drawCalls.get(backend.drawCalls.size() - 1).boundTextures()[0]);

            order.clear();
            final CommandEncoder encStandalone = host.createEncoder();
            encStandalone.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 1f, 1f), 0, INSTANCE_STRIDE, 1);
            encStandalone.recordDeferredLegacyExit(keyA, () -> order.add("standalone"));
            host.execute(encStandalone.seal());
            assertEquals(List.of("standalone"), order);

            order.clear();
            final CommandEncoder encStandaloneFail = host.createEncoder();
            encStandaloneFail.recordDeferredLegacyExit(keyA, () -> order.add("failDeferred"));
            encStandaloneFail.recordLegacy(() -> {
                order.add("failLegacy");
                throw new IllegalStateException("standalone boom");
            });
            assertThrows(IllegalStateException.class, () -> host.execute(encStandaloneFail.seal()));
            assertEquals(List.of("failDeferred", "failLegacy"), order);

            order.clear();
            final CommandEncoder encPass = host.createEncoder();
            encPass.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 1f, 1f), 0, INSTANCE_STRIDE, 1);
            encPass.recordDeferredLegacyExit(keyA, () -> order.add("beforePass"));
            session.executeSegment(encPass.seal());
            try (var scope = session.beginRenderPass(
                    github.kasuminova.flare2d.pass.RenderPassDescriptor.builder(
                            github.kasuminova.flare2d.pass.RenderTarget.defaultBackbuffer(1280, 720)).build())) {
                assertEquals(List.of("beforePass"), order);
            }
            session.ensureLegacy();
            assertEquals(List.of("beforePass"), order);

            order.clear();
            final CommandEncoder encStale = host.createEncoder();
            encStale.recordDeferredLegacyExit(keyA, () -> order.add("stale"));
            session.executeSegment(encStale.seal());
            host.onContextRecreated();
            session.ensureLegacy();
            assertTrue(order.isEmpty());
        }
    }

}
