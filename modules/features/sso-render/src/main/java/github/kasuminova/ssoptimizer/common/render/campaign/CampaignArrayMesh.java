package github.kasuminova.ssoptimizer.common.render.campaign;

public interface CampaignArrayMesh {
    enum MeshKind {
        QUADS,
        QUAD_STRIP
    }

    MeshKind kind();
    int vertexCount();
    void expand(Vertex out);

    @FunctionalInterface
    interface Vertex {
        void put(float x, float y, float u, float v, int rgba);
    }
}
