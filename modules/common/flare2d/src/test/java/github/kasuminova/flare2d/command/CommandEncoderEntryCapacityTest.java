package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.BlendMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 验证 ensureEntryCapacity 拆分慢路径 growEntryCapacity 后，扩容阈值、条目计数与重放语义保持一致。
 */
final class CommandEncoderEntryCapacityTest {

    private static final VertexLayout LAYOUT_4B = VertexLayout.builder(4)
            .floatAttribute(0, 1, 0, 0)
            .build();

    private static RenderPipeline stubPipeline(final String name) {
        final RenderPipelineDescriptor desc = RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, "void main(){}", "void main(){}"))
                .vertexLayout(LAYOUT_4B)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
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

    private static final class CountingSink implements CommandSink {

        int quads;
        int bytes;

        @Override
        public void onDrawInstanced(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                    final int textureId, final ByteBuffer dataPage, final int offset,
                                    final int byteLength, final int instanceCount) {
        }

        @Override
        public void onBeginRenderPass(final RenderPassDescriptor descriptor) {
        }

        @Override
        public void onEndRenderPass() {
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
            quads += quadCount;
            bytes += byteLength;
        }

        @Override
        public void onDrawIndexed(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                  final int textureId, final int elementBufferId, final int indexCount,
                                  final int indexType, final long indicesOffset, final ByteBuffer dataPage,
                                  final int offset, final int byteLength, final int vertexCount) {
        }

        @Override
        public void onUploadBuffer(final int target, final int bufferId, final long dstOffset,
                                   final ByteBuffer dataPage, final int offset, final int byteLength) {
        }

        @Override
        public void onCopyBuffer(final int srcBufferId, final long srcOffset,
                                 final int dstBufferId, final long dstOffset, final long byteLength) {
        }

        @Override
        public void onReadPixels(final int x, final int y, final int width, final int height,
                                 final int format, final int type, final ByteBuffer dst) {
        }

        @Override
        public void onLegacy(final Runnable legacyAction) {
        }

    }

    @Test
    void entryCapacityGrowthPreservesEntriesAndReplay() {
        final RenderPipeline pipeline = stubPipeline("entry-capacity-test");
        // 初始容量 2，写入 3 个不同纹理的四边形条目触发一次扩容（2 -> 4）。
        final CommandEncoder encoder = CommandEncoder.create(2, 256);
        final byte[] quad = new byte[16];
        for (int i = 0; i < 3; i++) {
            encoder.drawQuads(pipeline, null, 10 + i, quad, 0, quad.length, 1);
        }
        assertEquals(3, encoder.entryCount());
        assertFalse(encoder.isEmpty());
        final CommandSegment seg = encoder.seal();
        assertEquals(3, seg.entryCount());
        final CountingSink sink = new CountingSink();
        seg.replay(sink);
        assertEquals(3, sink.quads);
        assertEquals(3 * quad.length, sink.bytes);
        seg.release();
        encoder.reset();
        assertEquals(0, encoder.entryCount());
        assertFalse(encoder.isSealed());
    }

}
