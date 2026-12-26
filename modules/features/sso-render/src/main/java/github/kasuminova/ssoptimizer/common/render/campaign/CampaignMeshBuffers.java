package github.kasuminova.ssoptimizer.common.render.campaign;

import github.kasuminova.flare2d.bridge.opengl.draw.ClientArrayScratch;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

public final class CampaignMeshBuffers implements CampaignArrayMesh.Vertex {
    private final ClientArrayScratch scratch = new ClientArrayScratch();

    public void fill(CampaignArrayMesh mesh) {
        scratch.ensureVertexCapacity(mesh.vertexCount());
        scratch.clear();
        mesh.expand(this);
        scratch.flip();
    }

    @Override
    public void put(float x, float y, float u, float v, int rgba) {
        scratch.put(x, y, u, v, rgba);
    }

    public FloatBuffer xy() {
        return scratch.xy();
    }

    public FloatBuffer uv() {
        return scratch.uv();
    }

    public ByteBuffer xyBytes() {
        return scratch.xyBytes();
    }

    public ByteBuffer uvBytes() {
        return scratch.uvBytes();
    }

    public ByteBuffer colors() {
        return scratch.colors();
    }

    void drawRecorded(CampaignArrayMesh mesh) {
        fill(mesh);
        GL11.glColorPointer(4, true, 0, scratch.colors());
        GL11.glVertexPointer(2, 0, scratch.xy());
        GL11.glTexCoordPointer(2, 0, scratch.uv());
        GL11.glDrawArrays(mesh.mode(), 0, mesh.vertexCount());
    }
}
