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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class CommandEncoderCoalesceTest {

    private static final VertexLayout LAYOUT_4B = VertexLayout.builder(4)
            .floatAttribute(0, 1, 0, 0)
            .build();

    private static RenderPipeline stubPipeline(final String name, final PrimitiveTopology topology) {
        final RenderPipelineDescriptor desc = RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, "void main(){}", "void main(){}"))
                .vertexLayout(LAYOUT_4B)
                .primitiveTopology(topology)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .textureSlotCount(1)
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
    void drawQuadsCoalescesSameStateAndSplitsOnStateOrLimit() {
        final RenderPipeline p1 = stubPipeline("quads-1", PrimitiveTopology.TRIANGLES);
        final RenderPipeline p2 = stubPipeline("quads-2", PrimitiveTopology.TRIANGLES);
        final CommandEncoder encoder = CommandEncoder.create(8, 256);

        encoder.drawQuads(p1, BlendMode.ALPHA, 10, 2, (dst, off) -> dst.putFloat(off, 1.0f));
        encoder.drawQuads(p1, BlendMode.ALPHA, 10, 3, (dst, off) -> dst.putFloat(off, 2.0f));
        // 切换纹理应开启新条目
        encoder.drawQuads(p1, BlendMode.ALPHA, 11, 1, (dst, off) -> dst.putFloat(off, 3.0f));
        // 切换混合模式应开启新条目
        encoder.drawQuads(p1, BlendMode.ADDITIVE, 11, 1, (dst, off) -> dst.putFloat(off, 4.0f));
        // 切换管线应开启新条目
        encoder.drawQuads(p2, BlendMode.ADDITIVE, 11, 1, (dst, off) -> dst.putFloat(off, 5.0f));

        final CommandSegment seg = encoder.seal();
        assertEquals(4, seg.entryCount());

        final List<Integer> replayedCounts = new ArrayList<>();
        final List<Integer> replayedBytes = new ArrayList<>();
        final List<Float> firstFloats = new ArrayList<>();
        seg.replay(new RecordingSink() {

            @Override
            public void onDrawQuads(final RenderPipeline pipeline,
                                    final @Nullable BlendMode blendOverride,
                                    final int textureId,
                                    final int @Nullable [] textures,
                                    final int textureCount,
                                    final ByteBuffer data,
                                    final int dataOffset,
                                    final int dataLength,
                                    final int quadCount) {
                replayedCounts.add(quadCount);
                replayedBytes.add(dataLength);
                firstFloats.add(data.getFloat(dataOffset));
            }

        });

        assertEquals(List.of(5, 1, 1, 1), replayedCounts);
        assertEquals(List.of(5 * 16, 16, 16, 16), replayedBytes);
        assertEquals(List.of(1.0f, 3.0f, 4.0f, 5.0f), firstFloats);
    }

    @Test
    void drawQuadsRespectsShortIndexQuadLimit() {
        final RenderPipeline p = stubPipeline("quads-limit", PrimitiveTopology.TRIANGLES);
        final CommandEncoder encoder = CommandEncoder.create(4, 1024);

        encoder.drawQuads(p, BlendMode.ALPHA, 7, 16380, (dst, off) -> {});
        encoder.drawQuads(p, BlendMode.ALPHA, 7, 3, (dst, off) -> {});
        // 16383 已达上限，下一笔必须拆成新条目
        encoder.drawQuads(p, BlendMode.ALPHA, 7, 2, (dst, off) -> {});

        final CommandSegment seg = encoder.seal();
        assertEquals(2, seg.entryCount());
        final List<Integer> counts = new ArrayList<>();
        seg.replay(new RecordingSink() {

            @Override
            public void onDrawQuads(final RenderPipeline pipeline,
                                    final @Nullable BlendMode blendOverride,
                                    final int textureId,
                                    final int @Nullable [] textures,
                                    final int textureCount,
                                    final ByteBuffer data,
                                    final int dataOffset,
                                    final int dataLength,
                                    final int quadCount) {
                counts.add(quadCount);
            }

        });
        assertEquals(List.of(16383, 2), counts);
    }

    @Test
    void drawArraysCoalescesTrianglesOnlyNotTriangleStrip() {
        final RenderPipeline tri = stubPipeline("tri", PrimitiveTopology.TRIANGLES);
        final RenderPipeline strip = stubPipeline("strip", PrimitiveTopology.TRIANGLE_STRIP);
        final CommandEncoder encoder = CommandEncoder.create(4, 256);

        encoder.drawArrays(tri, BlendMode.ALPHA, 5, 3, (dst, off) -> {});
        encoder.drawArrays(tri, BlendMode.ALPHA, 5, 6, (dst, off) -> {});
        encoder.drawArrays(strip, BlendMode.ALPHA, 5, 4, (dst, off) -> {});
        encoder.drawArrays(strip, BlendMode.ALPHA, 5, 4, (dst, off) -> {});

        final CommandSegment seg = encoder.seal();
        assertEquals(3, seg.entryCount());
        final List<Integer> verts = new ArrayList<>();
        seg.replay(new RecordingSink() {

            @Override
            public void onDrawArrays(final RenderPipeline pipeline,
                                     final @Nullable BlendMode blendOverride,
                                     final int textureId,
                                     final ByteBuffer data,
                                     final int dataOffset,
                                     final int dataLength,
                                     final int vertexCount) {
                verts.add(vertexCount);
            }

        });
        assertEquals(List.of(9, 4, 4), verts);
    }

    @Test
    void drawArraysRespectsVertexLimitAndEncoderReuseAfterReset() {
        final RenderPipeline tri = stubPipeline("tri-limit", PrimitiveTopology.TRIANGLES);
        final CommandEncoder encoder = CommandEncoder.create(4, 1024);

        encoder.drawArrays(tri, BlendMode.ALPHA, 9, 65529, (dst, off) -> {});
        encoder.drawArrays(tri, BlendMode.ALPHA, 9, 3, (dst, off) -> {});
        // 达到 65532 上限，下一笔必须拆成新条目
        encoder.drawArrays(tri, BlendMode.ALPHA, 9, 3, (dst, off) -> {});

        final CommandSegment firstSeg = encoder.seal();
        assertEquals(2, firstSeg.entryCount());
        final List<Integer> firstCounts = new ArrayList<>();
        firstSeg.replay(new RecordingSink() {

            @Override
            public void onDrawArrays(final RenderPipeline pipeline,
                                     final @Nullable BlendMode blendOverride,
                                     final int textureId,
                                     final ByteBuffer data,
                                     final int dataOffset,
                                     final int dataLength,
                                     final int vertexCount) {
                firstCounts.add(vertexCount);
            }

        });
        assertEquals(List.of(65532, 3), firstCounts);

        // reset 后复用编码器，验证不会残留旧槽位状态
        encoder.reset();
        encoder.drawQuads(tri, BlendMode.ADDITIVE, 2, 2, (dst, off) -> dst.putFloat(off, 9.5f));
        encoder.drawQuads(tri, BlendMode.ADDITIVE, 2, 1, (dst, off) -> dst.putFloat(off, 10.5f));
        final CommandSegment secondSeg = encoder.seal();
        assertEquals(1, secondSeg.entryCount());
        final List<Integer> quadCounts = new ArrayList<>();
        final List<Float> firstFloats = new ArrayList<>();
        secondSeg.replay(new RecordingSink() {

            @Override
            public void onDrawQuads(final RenderPipeline pipeline,
                                    final @Nullable BlendMode blendOverride,
                                    final int textureId,
                                    final int @Nullable [] textures,
                                    final int textureCount,
                                    final ByteBuffer data,
                                    final int dataOffset,
                                    final int dataLength,
                                    final int quadCount) {
                quadCounts.add(quadCount);
                firstFloats.add(data.getFloat(dataOffset));
            }

        });
        assertEquals(List.of(3), quadCounts);
        assertEquals(List.of(9.5f), firstFloats);
    }

    @Test
    void interveningCommandsBreakCoalescingBetweenMatchingDrawQuads() {
        final RenderPipeline p = stubPipeline("quads-break", PrimitiveTopology.TRIANGLES);
        final CommandEncoder encoder = CommandEncoder.create(8, 256);

        encoder.drawQuads(p, BlendMode.ALPHA, 10, 2, (dst, off) -> {});
        encoder.recordLegacy(() -> {});
        encoder.drawQuads(p, BlendMode.ALPHA, 10, 3, (dst, off) -> {});
        encoder.uniform1f(p, "uAlpha", 0.5f);
        encoder.drawQuads(p, BlendMode.ALPHA, 10, 4, (dst, off) -> {});

        final CommandSegment seg = encoder.seal();
        assertEquals(5, seg.entryCount());
        final List<Integer> quadCounts = new ArrayList<>();
        seg.replay(new RecordingSink() {

            @Override
            public void onDrawQuads(final RenderPipeline pipeline,
                                    final @Nullable BlendMode blendOverride,
                                    final int textureId,
                                    final int @Nullable [] textures,
                                    final int textureCount,
                                    final ByteBuffer data,
                                    final int dataOffset,
                                    final int dataLength,
                                    final int quadCount) {
                quadCounts.add(quadCount);
            }

        });
        assertEquals(List.of(2, 3, 4), quadCounts);
    }

    private abstract static class RecordingSink implements CommandSink {

        @Override
        public void onDrawInstanced(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                    final int textureId, final ByteBuffer data, final int dataOffset,
                                    final int dataLength, final int instanceCount) {
        }

        @Override
        public void onBeginRenderPass(final RenderPassDescriptor descriptor) {
        }

        @Override
        public void onEndRenderPass() {
        }

        @Override
        public void onDrawArrays(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                 final int textureId, final ByteBuffer data, final int dataOffset,
                                 final int dataLength, final int vertexCount) {
        }

        @Override
        public void onDrawIndexed(final RenderPipeline pipeline, final @Nullable BlendMode blendOverride,
                                  final int textureId, final int elementBufferId, final int indexCount,
                                  final int indexType, final long indicesOffset, final ByteBuffer data,
                                  final int dataOffset, final int dataLength, final int vertexCount) {
        }

        @Override
        public void onUploadBuffer(final int target, final int bufferId, final long dstOffset,
                                   final ByteBuffer data, final int dataOffset, final int dataLength) {
        }

        @Override
        public void onCopyBuffer(final int srcBufferId, final long srcOffset, final int dstBufferId,
                                 final long dstOffset, final long byteLength) {
        }

        @Override
        public void onReadPixels(final int x, final int y, final int width, final int height,
                                 final int format, final int type, final ByteBuffer dst) {
        }

        @Override
        public void onLegacy(final Runnable legacyAction) {
        }

        @Override
        public void onUniform1f(final RenderPipeline pipeline, final String uniformName, final float x) {
        }

    }

}
