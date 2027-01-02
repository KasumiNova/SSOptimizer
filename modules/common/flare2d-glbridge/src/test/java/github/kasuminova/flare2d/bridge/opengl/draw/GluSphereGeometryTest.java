package github.kasuminova.flare2d.bridge.opengl.draw;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GluSphereGeometryTest {

    @Test
    void buildsValidUnitSphereAcrossAttributeAndOrientationCombinations() {
        int[][] sizes = {{3, 2}, {8, 4}, {16, 12}, {32, 32}};
        boolean[] bools = {false, true};

        for (int[] size : sizes) {
            int slices = size[0];
            int stacks = size[1];
            for (boolean hasNormals : bools) {
                for (boolean inside : bools) {
                    for (boolean hasTexCoords : bools) {
                        GluSphereGeometry geo = GluSphereGeometry.build(
                                slices, stacks, hasNormals, inside, hasTexCoords);
                        verifyGeometryInvariants(geo, slices, stacks, hasNormals, inside, hasTexCoords);
                    }
                }
            }
        }
    }

    @Test
    void matchesLwjglSphereFormulaVertexByVertex() {
        int slices = 12;
        int stacks = 6;
        float drho = (float) Math.PI / (float) stacks;
        float dtheta = (float) (2.0 * Math.PI) / (float) slices;

        for (boolean inside : new boolean[] {false, true}) {
            float nsign = inside ? -1.0f : 1.0f;
            GluSphereGeometry geo = GluSphereGeometry.build(slices, stacks, true, inside, true);
            float[] v = geo.vertices();
            int stride = geo.floatsPerVertex();
            assertEquals(8, stride);
            assertEquals(12, geo.normalOffsetBytes());
            assertEquals(24, geo.texCoordOffsetBytes());

            int rowStride = slices + 1;
            for (int i = 0; i <= stacks; i++) {
                float expectedT = (i == 0) ? 1.0f : (i == stacks ? 0.0f : 1.0f - i * (1.0f / stacks));
                for (int j = 0; j <= slices; j++) {
                    int base = (i * rowStride + j) * stride;
                    float expectedS = (j == slices) ? 1.0f : j * (1.0f / slices);

                    float expectedX;
                    float expectedY;
                    float expectedZ;
                    float expectedNx;
                    float expectedNy;
                    float expectedNz;
                    if (i == 0) {
                        expectedX = 0.0f;
                        expectedY = 0.0f;
                        expectedZ = nsign;
                        expectedNx = 0.0f;
                        expectedNy = 0.0f;
                        expectedNz = 1.0f;
                    } else if (i == stacks) {
                        expectedX = 0.0f;
                        expectedY = 0.0f;
                        expectedZ = -nsign;
                        expectedNx = 0.0f;
                        expectedNy = 0.0f;
                        expectedNz = -1.0f;
                    } else {
                        float rho = i * drho;
                        float theta = (j == slices) ? 0.0f : j * dtheta;
                        expectedX = -(float) Math.sin(theta) * (float) Math.sin(rho);
                        expectedY = (float) Math.cos(theta) * (float) Math.sin(rho);
                        expectedZ = nsign * (float) Math.cos(rho);
                        expectedNx = expectedX * nsign;
                        expectedNy = expectedY * nsign;
                        expectedNz = expectedZ * nsign;
                    }

                    assertEquals(expectedX, v[base], 1e-6f);
                    assertEquals(expectedY, v[base + 1], 1e-6f);
                    assertEquals(expectedZ, v[base + 2], 1e-6f);
                    assertEquals(expectedNx, v[base + 3], 1e-6f);
                    assertEquals(expectedNy, v[base + 4], 1e-6f);
                    assertEquals(expectedNz, v[base + 5], 1e-6f);
                    assertEquals(expectedS, v[base + 6], 1e-6f);
                    assertEquals(expectedT, v[base + 7], 1e-6f);
                }

                // 经线首尾顶点空间位置必须完全重合，避免贴图接缝处出现裂缝。
                int seamStart = (i * rowStride) * stride;
                int seamEnd = (i * rowStride + slices) * stride;
                assertEquals(v[seamStart], v[seamEnd], 1e-6f);
                assertEquals(v[seamStart + 1], v[seamEnd + 1], 1e-6f);
                assertEquals(v[seamStart + 2], v[seamEnd + 2], 1e-6f);
            }
        }
    }

    @Test
    void switchesTo32BitIndicesWhenVertexCountExceedsUnsignedShortLimit() {
        GluSphereGeometry boundaryShort = GluSphereGeometry.build(255, 255, false, false, true);
        assertEquals(256 * 256, boundaryShort.vertexCount());
        assertFalse(boundaryShort.usesShortIndices());
        assertNull(boundaryShort.shortIndices());
        assertNotNull(boundaryShort.intIndices());

        GluSphereGeometry maxShort = GluSphereGeometry.build(254, 254, false, false, true);
        assertEquals(255 * 255, maxShort.vertexCount());
        assertTrue(maxShort.vertexCount() <= GluSphereGeometry.MAX_UNSIGNED_SHORT_VERTICES);
        assertTrue(maxShort.usesShortIndices());
        assertNotNull(maxShort.shortIndices());
        assertNull(maxShort.intIndices());
        // 超过 32767 的顶点索引按无符号 short 解读仍保持单调合法。
        int maxObservedIndex = 0;
        for (int i = 0; i < maxShort.indexCount(); i++) {
            int idx = maxShort.indexAt(i);
            assertTrue(idx >= 0 && idx < maxShort.vertexCount());
            if (idx > maxObservedIndex) {
                maxObservedIndex = idx;
            }
        }
        assertTrue(maxObservedIndex > Short.MAX_VALUE);
    }

    @Test
    void rejectsInvalidAndOverflowingSegmentCounts() {
        assertThrows(IllegalArgumentException.class, () -> GluSphereGeometry.build(2, 4, true, false, true));
        assertThrows(IllegalArgumentException.class, () -> GluSphereGeometry.build(4, 1, true, false, true));
        assertThrows(IllegalArgumentException.class, () -> GluSphereGeometry.build(0, 0, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> GluSphereGeometry.build(65535, 65535, true, false, true));
    }

    private static void verifyGeometryInvariants(final GluSphereGeometry geo,
                                                 final int slices,
                                                 final int stacks,
                                                 final boolean hasNormals,
                                                 final boolean inside,
                                                 final boolean hasTexCoords) {
        int expectedVertices = hasTexCoords ? (stacks + 1) * (slices + 1) : 2 + (stacks - 1) * slices;
        int expectedTriangles = 2 * slices * (stacks - 1);
        int expectedFloatsPerVertex = 3 + (hasNormals ? 3 : 0) + (hasTexCoords ? 2 : 0);

        assertEquals(expectedVertices, geo.vertexCount());
        assertEquals(expectedTriangles * 3, geo.indexCount());
        assertEquals(expectedFloatsPerVertex, geo.floatsPerVertex());
        assertEquals(expectedFloatsPerVertex * Float.BYTES, geo.strideBytes());
        assertEquals(expectedVertices * expectedFloatsPerVertex, geo.vertices().length);
        assertEquals(hasNormals ? 12 : -1, geo.normalOffsetBytes());
        assertEquals(hasTexCoords ? (hasNormals ? 24 : 12) : -1, geo.texCoordOffsetBytes());
        assertTrue(geo.usesShortIndices());

        float[] v = geo.vertices();
        int stride = geo.floatsPerVertex();
        float expectedRadialSign = inside ? -1.0f : 1.0f;

        for (int vi = 0; vi < geo.vertexCount(); vi++) {
            int base = vi * stride;
            float x = v[base];
            float y = v[base + 1];
            float z = v[base + 2];
            double len = Math.sqrt((double) x * x + (double) y * y + (double) z * z);
            assertEquals(1.0, len, 1e-5, "顶点必须位于单位球面上");

            if (hasNormals) {
                float nx = v[base + 3];
                float ny = v[base + 4];
                float nz = v[base + 5];
                double nLen = Math.sqrt((double) nx * nx + (double) ny * ny + (double) nz * nz);
                assertEquals(1.0, nLen, 1e-5, "法线必须为单位向量");
                double dot = (double) x * nx + (double) y * ny + (double) z * nz;
                assertEquals(expectedRadialSign, dot, 1e-5, "法线朝向必须匹配 orientation");
            }

            if (hasTexCoords) {
                int uvBase = base + (hasNormals ? 6 : 3);
                float s = v[uvBase];
                float t = v[uvBase + 1];
                assertTrue(s >= 0.0f && s <= 1.0f, "UV s 超出范围: " + s);
                assertTrue(t >= 0.0f && t <= 1.0f, "UV t 超出范围: " + t);
            }
        }

        assertEquals(0.0f, v[0], 1e-6f);
        assertEquals(0.0f, v[1], 1e-6f);
        assertEquals(expectedRadialSign, v[2], 1e-6f);
        int lastBase = (geo.vertexCount() - 1) * stride;
        assertEquals(0.0f, v[lastBase], 1e-6f);
        assertEquals(0.0f, v[lastBase + 1], 1e-6f);
        assertEquals(-expectedRadialSign, v[lastBase + 2], 1e-6f);

        for (int tri = 0; tri < expectedTriangles; tri++) {
            int i0 = geo.indexAt(tri * 3);
            int i1 = geo.indexAt(tri * 3 + 1);
            int i2 = geo.indexAt(tri * 3 + 2);
            assertTrue(i0 >= 0 && i0 < geo.vertexCount());
            assertTrue(i1 >= 0 && i1 < geo.vertexCount());
            assertTrue(i2 >= 0 && i2 < geo.vertexCount());

            int b0 = i0 * stride;
            int b1 = i1 * stride;
            int b2 = i2 * stride;
            double ax = v[b1] - v[b0];
            double ay = v[b1 + 1] - v[b0 + 1];
            double az = v[b1 + 2] - v[b0 + 2];
            double bx = v[b2] - v[b0];
            double by = v[b2 + 1] - v[b0 + 1];
            double bz = v[b2 + 2] - v[b0 + 2];

            double cx = ay * bz - az * by;
            double cy = az * bx - ax * bz;
            double cz = ax * by - ay * bx;
            double area2 = Math.sqrt(cx * cx + cy * cy + cz * cz);
            assertTrue(area2 > 1e-7, "不应存在零面积退化三角形");

            double mx = (v[b0] + v[b1] + v[b2]) / 3.0;
            double my = (v[b0 + 1] + v[b1 + 1] + v[b2 + 1]) / 3.0;
            double mz = (v[b0 + 2] + v[b1 + 2] + v[b2 + 2]) / 3.0;
            double orientationDot = cx * mx + cy * my + cz * mz;
            if (inside) {
                assertTrue(orientationDot < 0.0, "GLU_INSIDE 三角形绕序应朝向球心");
            } else {
                assertTrue(orientationDot > 0.0, "GLU_OUTSIDE 三角形绕序应朝向球外");
            }
        }
    }

}
