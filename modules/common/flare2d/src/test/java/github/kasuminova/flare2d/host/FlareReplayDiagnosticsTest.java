package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.BlendMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlareReplayDiagnosticsTest {

    @Test
    void ranksBreakTransitionsAndPipelineWorkAndResetsOnDrain() {
        final FlareReplayDiagnostics diag = new FlareReplayDiagnostics();
        final RenderPipeline pTex = stubPipeline("tex-quad");
        final RenderPipeline pSolid = stubPipeline("solid-tri");
        final RenderPipeline pStrip = stubPipeline("tex-strip");

        for (int i = 0; i < 5; i++) {
            diag.recordPipelineBreak(pTex, pSolid);
        }
        for (int i = 0; i < 2; i++) {
            diag.recordPipelineBreak(pSolid, pStrip);
        }
        diag.recordPipelineBreak(pStrip, pTex);

        diag.recordStateBreak(pTex, BlendMode.ALPHA, BlendMode.ADDITIVE, false);
        diag.recordStateBreak(pTex, BlendMode.ALPHA, BlendMode.ADDITIVE, false);
        diag.recordStateBreak(pTex, BlendMode.ADDITIVE, BlendMode.ALPHA, false);
        diag.recordStateBreak(pStrip, BlendMode.ALPHA, BlendMode.ALPHA, true);
        diag.recordStateBreak(pStrip, BlendMode.ADDITIVE, BlendMode.ADDITIVE, true);
        diag.recordStateBreak(pStrip, BlendMode.ALPHA, BlendMode.ADDITIVE, true);

        diag.recordTextureBreak(pStrip);
        diag.recordLegacyBreak(pTex);
        diag.recordLegacyBreak(pTex);

        diag.recordDraw(pTex, 1024 * 1024);
        diag.recordDraw(pTex, 1024 * 1024);
        diag.recordBatch(pTex);
        diag.recordBatch(pTex);
        diag.recordDraw(pSolid, 512 * 1024);
        diag.recordBatch(pSolid);

        final FlareReplayDiagnosticsSnapshot snap = diag.drainSnapshot(2);
        assertEquals("tex-quad->solid-tri=5; solid-tri->tex-strip=2", snap.topPipelineBreaks());
        assertEquals("tex-strip:autoMultiTexMismatch=3; tex-quad:ALPHA->ADD=2", snap.topStateBreaks());
        assertEquals("tex-strip=1", snap.topTextureBreaks());
        assertEquals("tex-quad=2", snap.topLegacyBreaks());
        assertEquals("tex-quad(d=2,b=2,mb=2.00); solid-tri(d=1,b=1,mb=0.50)", snap.topPipelineWork());

        assertTrue(diag.drainSnapshot(5).isEmpty());
    }

    private static RenderPipeline stubPipeline(final String name) {
        final RenderPipelineDescriptor desc = RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, "vs", "fs"))
                .vertexLayout(VertexLayout.builder(8).floatAttribute(0, 2, 0, 0).build())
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
                return false;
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

}
