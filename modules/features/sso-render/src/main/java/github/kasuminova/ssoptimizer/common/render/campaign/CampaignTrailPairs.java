package github.kasuminova.ssoptimizer.common.render.campaign;

import java.util.Arrays;
import java.util.BitSet;

public final class CampaignTrailPairs implements CampaignArrayMesh {

    private static final int STRIDE = 6;

    private static final int MIN_CAPACITY         = 32;
    private static final int MAX_INITIAL_CAPACITY = 4096;

    private float[]      points;
    private int[]        colors;
    private final BitSet joins = new BitSet();
    private int          pairs;

    CampaignTrailPairs() {
        this(MIN_CAPACITY);
    }

    CampaignTrailPairs(final int estimatedPairs) {
        final int capacity = Math.max(MIN_CAPACITY, Math.min(MAX_INITIAL_CAPACITY, estimatedPairs));
        this.points = new float[capacity * STRIDE];
        this.colors = new int[capacity];
    }

    int size() {
        return pairs;
    }

    void ensureAdditional(final int additionalPairs) {
        final int required = pairs + additionalPairs;
        if (required <= colors.length) {
            return;
        }
        int newCapacity = colors.length;
        while (newCapacity < required) {
            newCapacity <<= 1;
        }
        colors = Arrays.copyOf(colors, newCapacity);
        points = Arrays.copyOf(points, newCapacity * STRIDE);
    }

    float[] pointsArray() {
        return points;
    }

    int[] colorsArray() {
        return colors;
    }

    void commitSize(final int newPairs) {
        this.pairs = newPairs;
    }

    void add(float x, float y, float nx, float ny, float halfWidth, float u, int rgba) {
        ensureCapacity();
        int p = pairs * STRIDE;
        points[p] = x;
        points[p + 1] = y;
        points[p + 2] = nx;
        points[p + 3] = ny;
        points[p + 4] = halfWidth;
        points[p + 5] = u;
        colors[pairs++] = rgba;
    }

    void join() {
        ensureCapacity();
        joins.set(pairs++);
    }

    private void ensureCapacity() {
        if (pairs == colors.length) {
            colors = Arrays.copyOf(colors, pairs * 2);
            points = Arrays.copyOf(points, pairs * 2 * STRIDE);
        }
    }

    @Override
    public MeshKind kind() {
        return MeshKind.QUAD_STRIP;
    }

    public int vertexCount() {
        return pairs * 2;
    }

    public void expand(Vertex out) {
        float rightX = 0;
        float rightY = 0;
        float u = 0;
        int rgba = 0;
        for (int i = 0; i < pairs; i++) {
            if (joins.get(i)) {
                out.put(rightX, rightY, u, 0.99F, rgba);
            } else {
                int p = i * STRIDE;
                float x = points[p];
                float y = points[p + 1];
                float dx = points[p + 2] * points[p + 4];
                float dy = points[p + 3] * points[p + 4];
                u = points[p + 5];
                rgba = colors[i];
                out.put(x - dx, y - dy, u, 0.01F, rgba);
                rightX = x + dx;
                rightY = y + dy;
            }
            out.put(rightX, rightY, u, 0.99F, rgba);
        }
    }

}
