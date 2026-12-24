package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshot;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignArrayMesh;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignMeshBuffers;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import org.lwjgl.opengl.GL15;

/** 渲染线程独占展开缓冲。调用点已按原顺序设置客户端数组开关与混合状态。 */
public final class CampaignArrayDraw {
    private static final CampaignMeshBuffers SCRATCH = new CampaignMeshBuffers();

    private CampaignArrayDraw() {
    }

    public static void submit(CampaignArrayMesh mesh) {
        GlDispatch.submit(new Batch(mesh, BridgeSupport.pointerState().retainNormal()),
                GlDispatch.STATE_IMPACT_NONE);
    }

    private record Batch(CampaignArrayMesh mesh, PointerSnapshot normal) implements DiscardableGlCommand {
        @Override
        public void execute() {
            try {
                SCRATCH.fill(mesh);
                draw(mesh.mode(), mesh.vertexCount(), normal);
            } finally {
                try {
                    GlDispatch.onExternalGlStateChange();
                } finally {
                    discard();
                }
            }
        }

        @Override
        public void discard() {
            if (normal != null) {
                normal.release();
            }
        }
    }

    private static void draw(int mode, int count, PointerSnapshot normal) {
        int previous = BridgeSupport.executedArrayBufferBinding();
        int binding = previous;
        try {
            binding = ClientArrayScratch.prepareArrayBufferForClientPointers(previous, normal);
            ClientArrayScratch.bindSeparatePointers(SCRATCH.colors(), SCRATCH.xy(), SCRATCH.uv());
            ClientArrayScratch.drawArrays(mode, count, BridgeSupport.isCompilingDisplayList());
        } finally {
            if (binding != previous) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previous);
            }
        }
    }
}
