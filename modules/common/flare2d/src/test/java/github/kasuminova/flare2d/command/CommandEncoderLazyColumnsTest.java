package github.kasuminova.flare2d.command;

import com.sun.management.ThreadMXBean;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pass.LoadOp;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.BlendMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 CommandEncoderImpl 稀有列懒分配后的回放、扩容、重置与池复用语义，
 * 以及仅使用单纹理 drawQuads/drawInstanced 的编码器不分配稀有列。
 */
final class CommandEncoderLazyColumnsTest {

    private static final VertexLayout LAYOUT_4B = VertexLayout.builder(4)
            .floatAttribute(0, 1, 0, 0)
            .build();

    private static RenderPipeline stubPipeline(final String name) {
        final RenderPipelineDescriptor desc = RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, "void main(){}", "void main(){}"))
                .vertexLayout(LAYOUT_4B)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .textureSlotCount(2)
                .build();
        return new RenderPipeline() {

            @Override
            public RenderPipelineDescriptor descriptor() {
                return desc;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public int programId() {
                return 0;
            }

            @Override
            public int vaoId() {
                return 0;
            }

            @Override
            public int preparedContextEpoch() {
                return 0;
            }

            @Override
            public int uniformLocation(final String uniformName) {
                return -1;
            }

            @Override
            public boolean prepare(final int vertexBufferId, final long baseByteOffset, final int contextEpoch) {
                return false;
            }

            @Override
            public void onContextRecreated() {
            }

            @Override
            public void close() {
            }

        };
    }

    @Test
    void singleTextureQuadsAndInstancedWithoutRareColumnsSurviveReplayResetAndGrowth() {
        final RenderPipeline p = stubPipeline("quads");
        final CommandEncoder encoder = CommandEncoder.create(4, 64);
        for (int i = 0; i < 12; i++) {
            final float value = i;
            encoder.drawQuads(p, null, 100 + i, 1, (dst, off) -> dst.putFloat(off, value));
        }
        final byte[] instanceData = {1, 2, 3, 4};
        for (int i = 0; i < 4; i++) {
            encoder.drawInstanced(p, null, 200 + i, instanceData, 0, instanceData.length, 1);
        }
        assertEquals(16, encoder.entryCount());

        final RecordingSink sink = new RecordingSink();
        encoder.seal().replay(sink);
        assertEquals(16, sink.events.size());
        assertEquals("quads:null:100:-1:-1:0.0", sink.events.get(0));
        assertEquals("quads:null:111:-1:-1:11.0", sink.events.get(11));
        assertEquals("inst:null:200:1", sink.events.get(12));
        assertEquals("inst:null:203:1", sink.events.get(15));

        encoder.reset();
        for (int i = 0; i < 6; i++) {
            final float value = i;
            encoder.drawQuads(p, null, 300 + i, 2, (dst, off) -> dst.putFloat(off, value + 0.5f));
        }
        final CommandSegment second = encoder.seal();
        assertEquals(6, second.entryCount());
        final RecordingSink secondSink = new RecordingSink();
        second.replay(secondSink);
        assertEquals(6, secondSink.events.size());
        assertEquals("quads:null:300:-1:-1:0.5", secondSink.events.get(0));
        assertEquals("quads:null:305:-1:-1:5.5", secondSink.events.get(5));
    }

    @Test
    void mixedEncoderAllocatesRareColumnsMidStreamAfterGrowthAndReplaysInOrder() {
        final RenderPipeline p = stubPipeline("mixed");
        final CommandEncoder encoder = CommandEncoder.create(4, 64);
        for (int i = 0; i < 10; i++) {
            final float value = i;
            encoder.drawQuads(p, null, 10 + i, 1, (dst, off) -> dst.putFloat(off, value));
        }
        assertEquals(10, encoder.entryCount());
        encoder.drawQuads(p, BlendMode.ADDITIVE, 20, 1, (dst, off) -> dst.putFloat(off, 20.0f));
        encoder.drawInstanced(p, BlendMode.ALPHA, new int[] {31, 32}, 2, 1,
                (dst, off) -> dst.putFloat(off, 31.0f));
        encoder.drawQuads(p, null, 21, 1, (dst, off) -> dst.putFloat(off, 21.0f));
        encoder.uniform1f(p, "uAlpha", 0.5f);
        final float[] matrix = new float[16];
        matrix[0] = 7.0f;
        encoder.uniformMatrix4f(p, "uM", matrix);

        final RenderTarget target = RenderTarget.defaultBackbuffer(64, 64);
        final RenderPassDescriptor passDescriptor = RenderPassDescriptor.builder(target)
                .colorLoadOp(LoadOp.CLEAR)
                .build();
        encoder.beginRenderPass(passDescriptor);
        encoder.endRenderPass();
        encoder.drawQuads(p, BlendMode.ADDITIVE, 22, 2, (dst, off) -> dst.putFloat(off, 22.0f));
        encoder.uploadBuffer(1, 7, 128L, 4, (dst, off) -> dst.putInt(off, 99));
        encoder.copyBuffer(7, 0L, 8, 8L, 16L);
        final Runnable legacyAction = () -> {};
        encoder.recordLegacy(legacyAction);
        final Object mergeKey = new Object();
        final Runnable exitAction = () -> {};
        encoder.recordDeferredLegacyExit(mergeKey, exitAction);
        assertEquals(22, encoder.entryCount());

        final RecordingSink sink = new RecordingSink();
        sink.legacyAction = legacyAction;
        sink.mergeKey = mergeKey;
        sink.exitAction = exitAction;
        sink.passDescriptor = passDescriptor;
        encoder.seal().replay(sink);
        assertEquals(22, sink.events.size());
        for (int i = 0; i < 10; i++) {
            assertEquals("quads:null:" + (10 + i) + ":-1:-1:" + i + ".0", sink.events.get(i));
        }
        assertEquals("quads:ADDITIVE:20:-1:-1:20.0", sink.events.get(10));
        assertEquals("multi:ALPHA:31,32:2", sink.events.get(11));
        assertEquals("quads:null:21:-1:-1:21.0", sink.events.get(12));
        assertEquals("u1f:uAlpha:0.5", sink.events.get(13));
        assertEquals("mat:uM:7.0", sink.events.get(14));
        assertEquals("begin:true", sink.events.get(15));
        assertEquals("end", sink.events.get(16));
        assertEquals("quads:ADDITIVE:22:-1:-1:22.0", sink.events.get(17));
        assertEquals("upload:1:7:128:99", sink.events.get(18));
        assertEquals("copy:7:0:8:8:16", sink.events.get(19));
        assertEquals("legacy:true", sink.events.get(20));
        assertEquals("deferred:true:true", sink.events.get(21));

        encoder.reset();
        encoder.beginRenderPass(passDescriptor);
        encoder.endRenderPass();
        encoder.drawQuads(p, null, 5, 1, (dst, off) -> dst.putFloat(off, 5.0f));
        encoder.readPixels(1, 2, 3, 4, 6408, 5121,
                ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()));
        encoder.drawIndexed(p, null, 9, 11, 3, 5121, 0L, 6, (dst, off) -> dst.putFloat(off, 9.0f));
        encoder.recordLegacy(legacyAction);
        encoder.recordDeferredLegacyExit(mergeKey, exitAction);
        final RecordingSink afterReset = new RecordingSink();
        afterReset.legacyAction = legacyAction;
        afterReset.mergeKey = mergeKey;
        afterReset.exitAction = exitAction;
        afterReset.passDescriptor = passDescriptor;
        encoder.seal().replay(afterReset);
        assertEquals(List.of(
                "begin:true",
                "end",
                "quads:null:5:-1:-1:5.0",
                "read:1:2:3:4:6408:5121:true",
                "indexed:null:11:3:9:5121:0:9.0",
                "legacy:true",
                "deferred:true:true"
        ), afterReset.events);
    }

    @Test
    void compositeEncoderExternalAndChildSegmentsHandleLazyObjectArrays() {
        final CommandEncoder childEncoder = CommandEncoder.create(2, 16);
        final RenderPipeline p = stubPipeline("child");
        childEncoder.drawQuads(p, null, 77, 1, (dst, off) -> dst.putFloat(off, 7.0f));
        final CommandSegment child = childEncoder.seal();

        final CommandEncoder composite = CommandEncoder.create(2, 16);
        final Object payload = new Object();
        final AtomicInteger discarded = new AtomicInteger();
        final RecordingSink discardSink = new RecordingSink();
        discardSink.expectedPayload = payload;
        final java.util.concurrent.atomic.AtomicReference<Object> discardedValue = new java.util.concurrent.atomic.AtomicReference<>();
        composite.recordExternal(payload, obj -> {
            discardedValue.set(obj);
            discarded.incrementAndGet();
        });
        composite.appendSegment(child);
        final CommandSegment seg = composite.seal();
        assertEquals(2, seg.entryCount());
        assertSame(payload, seg.externalEntryAt(0));
        final Object replacement = new Object();
        seg.replaceExternalEntryAt(0, replacement);
        assertSame(replacement, seg.externalEntryAt(0));
        final RecordingSink sink = new RecordingSink();
        sink.expectedPayload = replacement;
        seg.replay(sink);
        assertEquals(List.of("external:true", "child-start", "quads:null:77:-1:-1:7.0"), sink.events);
        seg.release();
        assertEquals(1, discarded.get());
        assertSame(replacement, discardedValue.get());

        final CommandEncoder composite2 = CommandEncoder.create(1, 8);
        final Object payload2 = new Object();
        final AtomicInteger discarded2 = new AtomicInteger();
        composite2.recordExternal(payload2, obj -> {
            assertSame(payload2, obj);
            discarded2.incrementAndGet();
        });
        composite2.seal().discardFrom(0, null);
        assertEquals(1, discarded2.get());

        composite.reset();
        final Object payload3 = new Object();
        composite.recordExternal(payload3, null);
        final RecordingSink sink2 = new RecordingSink();
        sink2.expectedPayload = payload3;
        composite.seal().replay(sink2);
        assertEquals(List.of("external:true"), sink2.events);
        assertEquals(0, discardSink.events.size());
    }

    @Test
    void pooledEncoderReuseKeepsLazyColumnsSynchronized() {
        final CommandEncoderPool pool = new CommandEncoderPool(4, 4, 64, 65536);
        final RenderPipeline p = stubPipeline("pooled");

        final CommandEncoder enc = pool.acquire();
        for (int i = 0; i < 10; i++) {
            final float value = i;
            enc.drawQuads(p, null, i, 1, (dst, off) -> dst.putFloat(off, value));
        }
        final CommandSegment first = pool.sealToPool(enc);
        final RecordingSink sink1 = new RecordingSink();
        first.replay(sink1);
        first.release();
        assertEquals(10, sink1.events.size());
        assertEquals(1, pool.idleCount());

        final CommandEncoder reused = pool.acquire();
        assertSame(enc, reused);
        reused.drawQuads(p, BlendMode.ADDITIVE, 9, 1, (dst, off) -> dst.putFloat(off, 1.0f));
        reused.uniform2f(p, "u2", 1.0f, 2.0f);
        reused.drawQuads(p, null, 8, 1, (dst, off) -> dst.putFloat(off, 2.0f));
        final CommandSegment second = pool.sealToPool(reused);
        final RecordingSink sink2 = new RecordingSink();
        second.replay(sink2);
        second.release();
        assertEquals(List.of(
                "quads:ADDITIVE:9:-1:-1:1.0",
                "u2f:u2:1.0:2.0",
                "quads:null:8:-1:-1:2.0"
        ), sink2.events);

        final CommandEncoder third = pool.acquire();
        assertSame(enc, third);
        third.drawQuads(p, null, 3, 1, (dst, off) -> dst.putFloat(off, 3.0f));
        final CommandSegment thirdSeg = pool.sealToPool(third);
        final RecordingSink sink3 = new RecordingSink();
        thirdSeg.replay(sink3);
        thirdSeg.release();
        assertEquals(List.of("quads:null:3:-1:-1:3.0"), sink3.events);
        assertEquals(0, pool.borrowedCount());
    }

    @Test
    void singleTextureQuadWritesSentinelOverStaleMultiTextureSlotAfterReset() {
        final RenderPipeline p = stubPipeline("sentinel");
        final CommandEncoder encoder = CommandEncoder.create(2, 64);
        encoder.drawInstanced(p, null, new int[] {41, 42}, 2, 1, (dst, off) -> dst.putFloat(off, 1.0f));
        final RecordingSink multiSink = new RecordingSink();
        encoder.seal().replay(multiSink);
        assertEquals(List.of("multi:null:41,42:2"), multiSink.events);

        encoder.reset();
        encoder.drawQuads(p, null, 7, 1, (dst, off) -> dst.putFloat(off, 7.0f));
        final RecordingSink singleSink = new RecordingSink();
        encoder.seal().replay(singleSink);
        assertEquals(List.of("quads:null:7:-1:-1:7.0"), singleSink.events);

        // 反过来：先写单纹理四边形（intArg4 尚未分配），中途首次分配 intArg4 时必须把旧槽补成 -1 哨兵。
        final CommandEncoder reverse = CommandEncoder.create(2, 64);
        reverse.drawQuads(p, null, 8, 1, (dst, off) -> dst.putFloat(off, 8.0f));
        reverse.drawInstanced(p, null, new int[] {51, 52}, 2, 1, (dst, off) -> dst.putFloat(off, 2.0f));
        final RecordingSink reverseSink = new RecordingSink();
        reverse.seal().replay(reverseSink);
        assertEquals(List.of("quads:null:8:-1:-1:8.0", "multi:null:51,52:2"), reverseSink.events);
    }

    @Test
    void drawQuadsOnlyEncoderAllocationIsBelowEagerLayoutCost() {
        final java.lang.management.ThreadMXBean rawMx = ManagementFactory.getThreadMXBean();
        if (!(rawMx instanceof ThreadMXBean mx) || !mx.isThreadAllocatedMemorySupported()) {
            return;
        }
        mx.setThreadAllocatedMemoryEnabled(true);
        final int initialEntryCapacity = 64;
        // 预热类初始化，避免首次创建引入一次性元数据分配。
        for (int i = 0; i < 8; i++) {
            final CommandEncoder warm = CommandEncoder.create(initialEntryCapacity, 0);
            assertEquals(0, warm.entryCount());
        }
        final long before = mx.getCurrentThreadAllocatedBytes();
        final CommandEncoder fresh = CommandEncoder.create(initialEntryCapacity, 0);
        final long after = mx.getCurrentThreadAllocatedBytes();
        final long allocated = after - before;
        // 旧实现构造即分配 16 个数组（含 4 个引用列、3 个 long 列、6 个 int 列与 2 个纹理数组），
        // 64 槽默认容量下仅数组体即约 4800 字节；懒分配后仅 6 个核心列约 1450 字节。
        assertTrue(allocated < 3000L, "drawQuads 热路径编码器构造分配应低于旧 16 列布局: " + allocated);
        assertEquals(0, fresh.entryCount());
    }

    private static final class RecordingSink implements CommandSink {

        final List<String> events = new ArrayList<>();

        @Nullable
        Runnable legacyAction;
        @Nullable
        Object   mergeKey;
        @Nullable
        Runnable exitAction;
        @Nullable
        Object   expectedPayload;

        @Nullable
        RenderPassDescriptor passDescriptor;

        @Override
        public void onDrawInstanced(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                    final int textureId, final ByteBuffer dataPage, final int offset,
                                    final int byteLength, final int instanceCount) {
            events.add("inst:" + blendName(blendOverride) + ":" + textureId + ":" + instanceCount);
        }

        @Override
        public void onDrawInstancedMulti(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                         final int @Nullable [] textures, final int textureCount, final ByteBuffer dataPage,
                                         final int offset, final int byteLength, final int instanceCount) {
            final String texSummary = textures == null ? "null" : textures[0] + "," + textures[1];
            events.add("multi:" + blendName(blendOverride) + ":" + texSummary + ":" + textureCount);
        }

        @Override
        public void onBeginRenderPass(final RenderPassDescriptor descriptor) {
            events.add("begin:" + (descriptor == passDescriptor));
        }

        @Override
        public void onEndRenderPass() {
            events.add("end");
        }

        @Override
        public void onDrawArrays(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                 final int textureId, final ByteBuffer dataPage, final int offset,
                                 final int byteLength, final int vertexCount) {
        }

        @Override
        public void onDrawQuads(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                final int textureId, final int @Nullable [] textures, final int textureCount,
                                final ByteBuffer dataPage, final int offset, final int byteLength,
                                final int quadCount) {
            events.add("quads:" + blendName(blendOverride) + ":" + textureId + ":"
                    + (textures == null ? "-1" : textures.length) + ":" + textureCount
                    + ":" + dataPage.getFloat(offset));
        }

        @Override
        public void onDrawIndexed(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                  final int textureId, final int elementBufferId, final int indexCount,
                                  final int indexType, final long indicesOffset, final ByteBuffer dataPage,
                                  final int offset, final int byteLength, final int vertexCount) {
            events.add("indexed:" + blendName(blendOverride) + ":" + elementBufferId
                    + ":" + indexCount + ":" + textureId + ":" + indexType + ":" + indicesOffset
                    + ":" + dataPage.getFloat(offset));
        }

        @Override
        public void onUploadBuffer(final int target, final int bufferId, final long dstOffset,
                                   final ByteBuffer dataPage, final int offset, final int byteLength) {
            events.add("upload:" + target + ":" + bufferId + ":" + dstOffset + ":" + dataPage.getInt(offset));
        }

        @Override
        public void onCopyBuffer(final int srcBufferId, final long srcOffset, final int dstBufferId,
                                 final long dstOffset, final long byteLength) {
            events.add("copy:" + srcBufferId + ":" + srcOffset + ":" + dstBufferId + ":" + dstOffset
                    + ":" + byteLength);
        }

        @Override
        public void onReadPixels(final int x, final int y, final int width, final int height,
                                 final int format, final int type, final ByteBuffer dst) {
            events.add("read:" + x + ":" + y + ":" + width + ":" + height + ":" + format + ":"
                    + type + ":" + dst.isDirect());
        }

        @Override
        public void onLegacy(final Runnable legacyAction) {
            events.add("legacy:" + (legacyAction == this.legacyAction));
        }

        @Override
        public void onDeferredLegacyExit(final @Nullable Object mergeKey, final Runnable exitAction) {
            events.add("deferred:" + (mergeKey == this.mergeKey) + ":" + (exitAction == this.exitAction));
        }

        @Override
        public void onUniform1f(final RenderPipeline pipeline, final String uniformName, final float x) {
            events.add("u1f:" + uniformName + ":" + x);
        }

        @Override
        public void onUniform2f(final RenderPipeline pipeline, final String uniformName, final float x,
                                final float y) {
            events.add("u2f:" + uniformName + ":" + x + ":" + y);
        }

        @Override
        public void onUniformMatrix4f(final RenderPipeline pipeline, final String uniformName,
                                      final float[] matrix16) {
            events.add("mat:" + uniformName + ":" + matrix16[0]);
        }

        @Override
        public void onExternal(final Object payload) {
            events.add("external:" + (payload == expectedPayload));
        }

        @Override
        public void onChildSegment(final CommandSegment child) {
            events.add("child-start");
            child.replay(this);
        }

        private static String blendName(final @Nullable BlendMode blendOverride) {
            if (blendOverride == null) {
                return "null";
            }
            if (blendOverride == BlendMode.ADDITIVE) {
                return "ADDITIVE";
            }
            if (blendOverride == BlendMode.ALPHA) {
                return "ALPHA";
            }
            return blendOverride.toString();
        }

    }

}
