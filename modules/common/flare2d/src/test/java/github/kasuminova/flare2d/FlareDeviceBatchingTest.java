package github.kasuminova.flare2d;

import github.kasuminova.flare2d.command.CommandList;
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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FlareDeviceBatchingTest {

    private static final int INSTANCE_STRIDE = 16; // 每实例包含 x、y、scale、texSlot 四个 float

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

    private static byte[] encodeInstance(final float x, final float y, final float scale) {
        final ByteBuffer buf = ByteBuffer.allocate(INSTANCE_STRIDE).order(ByteOrder.nativeOrder());
        buf.putFloat(0, x);
        buf.putFloat(4, y);
        buf.putFloat(8, scale);
        buf.putFloat(12, -1.0f);
        return buf.array();
    }

    @Test
    void mergesAdjacentDrawsAcrossCommandListsAndPatchesMultiTextureSlots() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareDevice device = FlareDevice.create(backend, 4096, 4)) {
            final RenderPipeline pipeline = device.registerPipeline(multiTexPipelineDescriptor(4));

            final CommandList listA = device.createCommandList();
            listA.drawInstanced(pipeline, null, 101, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            listA.drawInstanced(pipeline, null, 102, encodeInstance(3f, 4f, 1f), 0, INSTANCE_STRIDE, 1);

            final CommandList listB = device.createCommandList();
            listB.drawInstanced(pipeline, BlendMode.ALPHA, 101, encodeInstance(5f, 6f, 1f), 0, INSTANCE_STRIDE, 1);
            listB.drawInstanced(pipeline, null, 103, encodeInstance(7f, 8f, 1f), 0, INSTANCE_STRIDE, 1);
            listB.drawInstanced(pipeline, null, 104, encodeInstance(9f, 10f, 1f), 0, INSTANCE_STRIDE, 1);

            device.executeAll(List.of(listA, listB));

            // 跨两个 CommandList 的 5 个实例、4 张纹理应合并为 1 次 Instanced BaseInstance 绘制。
            assertEquals(1, backend.drawCalls.size());
            final FakeGlBackend.DrawCall draw = backend.drawCalls.get(0);
            assertEquals("drawArraysInstancedBaseInstance", draw.kind());
            assertEquals(5, draw.instanceCount());
            assertEquals(0, draw.baseInstance());
            assertEquals(101, draw.boundTextures()[0]);
            assertEquals(102, draw.boundTextures()[1]);
            assertEquals(103, draw.boundTextures()[2]);
            assertEquals(104, draw.boundTextures()[3]);

            // 验证写入 GPU 持久缓冲的每实例 texSlot 偏移值：0, 1, 0, 2, 3。
            final ByteBuffer uploaded = backend.buffers.get(device.streamingBuffer().bufferId());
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
        try (FlareDevice device = FlareDevice.create(backend, 4096, 4)) {
            // 配置兼容域基线，验证 recordLegacy 前已完整还原。
            device.stateTracker().onLegacyUseProgram(3);
            backend.currentProgram = 3;
            device.stateTracker().onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 55);
            backend.currentArrayBuffer = 55;
            device.stateTracker().onLegacyActiveTexture(GL13.GL_TEXTURE0);
            device.stateTracker().onLegacyBindTexture2d(888);
            backend.boundTex2d[0] = 888;
            device.stateTracker().onLegacyEnable(GL11.GL_STENCIL_TEST);
            backend.stencilEnabled = true;

            final RenderPipeline pipeline = device.registerPipeline(multiTexPipelineDescriptor(2));
            final List<String> executionOrder = new ArrayList<>();

            final CommandList list1 = device.createCommandList();
            // 批次 1：纹理 10 与 11（槽位满 = 2）。
            list1.drawInstanced(pipeline, BlendMode.ALPHA, 10, encodeInstance(1f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            list1.drawInstanced(pipeline, BlendMode.ALPHA, 11, encodeInstance(2f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            // 批次 2：第 3 张纹理 12 溢出槽位，触发刷出批次 1。
            list1.drawInstanced(pipeline, BlendMode.ALPHA, 12, encodeInstance(3f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            // 批次 3：动态混合模式切换为 ADDITIVE，触发刷出批次 2。
            list1.drawInstanced(pipeline, BlendMode.ADDITIVE, 12, encodeInstance(4f, 0f, 1f), 0, INSTANCE_STRIDE, 1);

            final CommandList list2 = device.createCommandList();
            // 插入兼容域动作：必须先刷出批次 3 并还原全部受污染状态。
            list2.recordLegacy(() -> {
                executionOrder.add("legacy_after_" + backend.drawCalls.size() + "_draws");
                assertEquals(GlExecutionDomain.LEGACY, device.stateTracker().domain());
                assertEquals(3, backend.currentProgram);
                assertEquals(0, backend.currentVao);
                assertEquals(55, backend.currentArrayBuffer);
                assertEquals(GL13.GL_TEXTURE0, backend.currentActiveTextureUnit);
                assertEquals(888, backend.boundTex2d[0]);
                assertEquals(0, backend.boundTex2d[1]);
                assertTrue(backend.stencilEnabled);
            });
            // 批次 4：兼容动作之后重新切回 MODERN 并继续合批。
            list2.drawInstanced(pipeline, BlendMode.ALPHA, 20, encodeInstance(5f, 0f, 1f), 0, INSTANCE_STRIDE, 1);
            list2.drawInstanced(pipeline, BlendMode.ALPHA, 21, encodeInstance(6f, 0f, 1f), 0, INSTANCE_STRIDE, 1);

            device.executeAll(new CommandList[]{list1, list2}, 2);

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
        try (FlareDevice device = FlareDevice.create(backend, 2048, 4)) {
            final RenderPipeline pipeline = device.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandList list = device.createCommandList();
            list.drawInstanced(pipeline, null, 7, encodeInstance(1f, 1f, 1f), 0, INSTANCE_STRIDE, 1);

            device.execute(list);
            assertTrue(pipeline.isReady());
            assertFalse(device.streamingBuffer().isPersistent());
            assertEquals(1, backend.programLinkCount);
            assertEquals("drawArraysInstanced", backend.drawCalls.get(0).kind());
            final int firstProgram = pipeline.programId();

            // 上下文重建后应重置管线状态并在下次绘制时自动重编。
            device.onContextRecreated();
            assertFalse(pipeline.isReady());
            assertEquals(2, device.contextEpoch());

            backend.setCapabilities(FakeGlBackend.fullModernCapabilities());
            device.execute(list);
            assertTrue(pipeline.isReady());
            assertTrue(device.streamingBuffer().isPersistent());
            assertEquals(2, backend.programLinkCount);
            assertTrue(pipeline.programId() != firstProgram);
            assertEquals("drawArraysInstancedBaseInstance", backend.drawCalls.get(1).kind());
        }
    }

    @Test
    void handlesNonDivisibleSegmentStrideAcrossMultipleSegmentsWithoutOverflow() {
        final int stride = 48;
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        // 单段 1024 字节，1024 % 48 == 16 != 0，段首最坏对齐损耗为 48 - gcd(1024, 48) = 32 字节，每段稳定容纳 20 个实例。
        try (FlareDevice device = FlareDevice.create(backend, 4096, 4)) {
            final VertexLayout layout = VertexLayout.builder(stride)
                    .floatAttribute(0, 4, 0, 1)
                    .floatAttribute(1, 4, 16, 1)
                    .floatAttribute(2, 4, 32, 1)
                    .build();
            final RenderPipeline pipeline = device.registerPipeline(
                    RenderPipelineDescriptor.builder("stride48")
                            .shader(ShaderSource.of("stride48", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                            .vertexLayout(layout)
                            .textureSlotCount(1)
                            .build()
            );

            final int totalInstances = 120;
            final byte[] batchBytes = new byte[totalInstances * stride];
            final CommandList list = device.createCommandList();
            list.drawInstanced(pipeline, null, 77, batchBytes, 0, batchBytes.length, totalInstances);

            device.execute(list);

            final int renderedInstances = backend.drawCalls.stream()
                    .mapToInt(FakeGlBackend.DrawCall::instanceCount)
                    .sum();
            assertEquals(totalInstances, renderedInstances);
            assertTrue(backend.drawCalls.size() >= 6);
            assertFalse(backend.createdSyncs.isEmpty());
            assertFalse(backend.waitedSyncs.isEmpty());
        }

        // 当扣除最坏对齐损耗后单段无法容纳 1 个实例时，应明确抛 IllegalArgumentException。
        try (FlareDevice tinyDevice = FlareDevice.create(backend, 128, 2)) {
            final VertexLayout hugeLayout = VertexLayout.builder(48)
                    .floatAttribute(0, 4, 0, 1)
                    .build();
            final RenderPipeline pipeline = tinyDevice.registerPipeline(
                    RenderPipelineDescriptor.builder("tiny_fail")
                            .shader(ShaderSource.of("tiny_fail", "#version 330 core\nvoid main(){}", "#version 330 core\nvoid main(){}"))
                            .vertexLayout(hugeLayout)
                            .build()
            );
            final CommandList list = tinyDevice.createCommandList();
            list.drawInstanced(pipeline, null, 1, new byte[48], 0, 48, 1);
            assertThrows(IllegalArgumentException.class, () -> tinyDevice.execute(list));
        }
    }

    @Test
    void restoresLegacyDomainAfterModernOnlyExecuteAndOnCompileFailure() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (FlareDevice device = FlareDevice.create(backend, 4096, 4)) {
            device.stateTracker().onLegacyUseProgram(9);
            backend.currentProgram = 9;
            device.stateTracker().onLegacyBindVao(4);
            backend.currentVao = 4;
            device.stateTracker().onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 66);
            backend.currentArrayBuffer = 66;
            device.stateTracker().onLegacyActiveTexture(GL13.GL_TEXTURE0);
            device.stateTracker().onLegacyBindTexture2d(512);
            backend.boundTex2d[0] = 512;
            device.stateTracker().onLegacyEnable(GL11.GL_STENCIL_TEST);
            backend.stencilEnabled = true;

            final RenderPipeline okPipeline = device.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandList modernOnly = device.createCommandList();
            modernOnly.drawInstanced(okPipeline, BlendMode.ADDITIVE, 300, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);

            device.execute(modernOnly);
            assertEquals(GlExecutionDomain.LEGACY, device.stateTracker().domain());
            assertEquals(9, backend.currentProgram);
            assertEquals(4, backend.currentVao);
            assertEquals(66, backend.currentArrayBuffer);
            assertEquals(512, backend.boundTex2d[0]);
            assertTrue(backend.stencilEnabled);

            // 模拟新管线在编译并绑定程序与 VAO 后配置顶点属性失败，验证异常退出后同样完整切回 LEGACY。
            final RenderPipeline failingPipeline = device.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandList failingList = device.createCommandList();
            failingList.drawInstanced(failingPipeline, BlendMode.ALPHA, 301, encodeInstance(3f, 4f, 1f), 0, INSTANCE_STRIDE, 1);

            backend.failOnVertexAttribPointer = true;
            assertThrows(IllegalStateException.class, () -> device.execute(failingList));
            assertFalse(failingPipeline.isReady());
            assertEquals(GlExecutionDomain.LEGACY, device.stateTracker().domain());
            assertEquals(9, backend.currentProgram);
            assertEquals(4, backend.currentVao);
            assertEquals(66, backend.currentArrayBuffer);
            assertEquals(512, backend.boundTex2d[0]);
            assertTrue(backend.stencilEnabled);

            // 同一次 execute 内第 1 条管线成功绘制后，第 2 条管线编译失败抛异常时，
            // 必须将第 1 条管线留下的非零 program 与 vao 完整还原回兼容域基线（即使兼容域为 0）。
            backend.failOnVertexAttribPointer = false;
            device.stateTracker().onLegacyUseProgram(0);
            backend.currentProgram = 0;
            device.stateTracker().onLegacyBindVao(0);
            backend.currentVao = 0;

            final RenderPipeline secondPipeline = device.registerPipeline(multiTexPipelineDescriptor(2));
            final CommandList mixedList = device.createCommandList();
            mixedList.drawInstanced(okPipeline, BlendMode.ALPHA, 300, encodeInstance(1f, 2f, 1f), 0, INSTANCE_STRIDE, 1);
            mixedList.drawInstanced(secondPipeline, BlendMode.ALPHA, 302, encodeInstance(2f, 3f, 1f), 0, INSTANCE_STRIDE, 1);

            backend.failOnCompileShader = true;
            assertThrows(IllegalStateException.class, () -> device.execute(mixedList));
            assertEquals(GlExecutionDomain.LEGACY, device.stateTracker().domain());
            assertEquals(0, backend.currentProgram);
            assertEquals(0, backend.currentVao);
            assertEquals(66, backend.currentArrayBuffer);
            assertEquals(512, backend.boundTex2d[0]);
        }
    }

    @Test
    void streamingRingBufferSupportsDirectByteBufferUploadAndZeroCopyWriter() {
        final FakeGlBackend persistentBackend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        try (var ring = github.kasuminova.flare2d.memory.StreamingRingBuffer.create(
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

            final ByteBuffer mapped = persistentBackend.buffers.get(id);
            assertEquals(12.5f, mapped.getFloat(0));
            assertEquals(3.0f, mapped.getFloat(44));
            assertEquals(99.25f, mapped.getFloat(48));
            assertEquals(7.0f, mapped.getFloat(92));
        }

        // 非持久模式应按当次长度 orphan 并正确上传 ByteBuffer 与 BufferWriter 数据。
        final FakeGlBackend fallbackBackend = new FakeGlBackend(FakeGlBackend.gl33OnlyCapabilities());
        try (var ring = github.kasuminova.flare2d.memory.StreamingRingBuffer.create(
                fallbackBackend, fallbackBackend::probeCapabilities, 3 * 192, 3)) {
            final var slice = ring.write(80, 80, (dst, off) -> dst.putFloat(off, 42.0f));
            assertFalse(slice.persistent());
            assertTrue(ring.lastUploadBoundArrayBuffer());
            assertEquals(0, slice.byteOffset());
            assertEquals(80, fallbackBackend.buffers.get(slice.bufferId()).capacity());
            assertEquals(42.0f, fallbackBackend.buffers.get(slice.bufferId()).getFloat(0));
        }
    }
}
