package github.kasuminova.ssoptimizer.util.geometry;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class EarClippingTriangulatorTest {

    private static final double           AREA_TOLERANCE = 1e-4;
    private final EarClippingTriangulator triangulator   = new EarClippingTriangulator();

    @Test
    void triangulatesConvexPolygonsAndMatchesArea() {
        final float[] triangle = {0, 0, 40, 0, 0, 30};
        final float[] triSoup = triangulator.triangulate(triangle, 3);
        assertNotNull(triSoup);
        assertEquals(1, triSoup.length / 6);
        assertAreaConsistent(triangle, 3, triSoup);

        final int n = 12;
        final float[] regular = new float[n * 2];
        for (int i = 0; i < n; i++) {
            final double angle = i * 2.0 * Math.PI / n;
            regular[i * 2] = (float) (Math.cos(angle) * 100.0);
            regular[i * 2 + 1] = (float) (Math.sin(angle) * 100.0);
        }
        final float[] fanSoup = triangulator.triangulate(regular, n);
        assertNotNull(fanSoup);
        assertEquals(n - 2, fanSoup.length / 6);
        assertAreaConsistent(regular, n, fanSoup);
    }

    @Test
    void triangulatesConcaveClockwiseUShapeAndStarWithSamplingOwnership() {
        final float[] lShapeCw = {0, 0, 0, 40, 20, 40, 20, 20, 40, 20, 40, 0};
        final float[] lSoup = triangulator.triangulate(lShapeCw, 6);
        assertNotNull(lSoup);
        assertEquals(4, lSoup.length / 6);
        assertAreaConsistent(lShapeCw, 6, lSoup);
        assertSamplingOwnership(lShapeCw, 6, lSoup);

        final float[] uShape = {0, 0, 40, 0, 40, 30, 30, 30, 30, 10, 10, 10, 10, 30, 0, 30};
        final float[] uSoup = triangulator.triangulate(uShape, 8);
        assertNotNull(uSoup);
        assertEquals(6, uSoup.length / 6);
        assertAreaConsistent(uShape, 8, uSoup);
        assertSamplingOwnership(uShape, 8, uSoup);

        final int starCount = 10;
        final float[] star = new float[starCount * 2];
        for (int i = 0; i < starCount; i++) {
            final double angle = Math.PI / 2 + i * Math.PI / 5;
            final double radius = (i % 2 == 0) ? 50.0 : 20.0;
            star[i * 2] = (float) (Math.cos(angle) * radius);
            star[i * 2 + 1] = (float) (Math.sin(angle) * radius);
        }
        final float[] starSoup = triangulator.triangulate(star, starCount);
        assertNotNull(starSoup);
        assertEquals(starCount - 2, starSoup.length / 6);
        assertAreaConsistent(star, starCount, starSoup);
        assertSamplingOwnership(star, starCount, starSoup);
    }

    @Test
    void handlesDuplicatesCollinearSpikesAndExposedCollinearVertices() {
        final float[] duplicatesAndCollinear = {
                0, 0, 0.05f, 0.05f, 25, 0, 50, 0, 50, 0, 50, 20, 0, 20, 0, 0
        };
        final float[] rectSoup = triangulator.triangulate(duplicatesAndCollinear, 8);
        assertNotNull(rectSoup);
        assertEquals(2, rectSoup.length / 6);
        assertEquals(1000.0, soupArea(rectSoup), 1000.0 * AREA_TOLERANCE);

        final float[] spike = {0, 0, 25, 0, 25, -15, 25, 0, 50, 0, 50, 20, 0, 20};
        final float[] spikeSoup = triangulator.triangulate(spike, 7);
        assertNotNull(spikeSoup);
        assertEquals(2, spikeSoup.length / 6);
        assertEquals(1000.0, soupArea(spikeSoup), 1000.0 * AREA_TOLERANCE);

        final float[] exposedCollinear = {0, 0, 60, 0, 60, 30, 40, 30, 30, 40, 20, 30, 0, 30};
        final float[] exposedSoup = triangulator.triangulate(exposedCollinear, 7);
        assertNotNull(exposedSoup);
        assertAreaConsistent(exposedCollinear, 7, exposedSoup);
        assertSamplingOwnership(exposedCollinear, 7, exposedSoup);
    }

    @Test
    void rejectsSelfIntersectingDegenerateAndTooFewVertices() {
        final float[] twoVertices = triangulator.triangulate(new float[] {5, 5, 5.05f, 5.05f}, 2);
        assertNotNull(twoVertices);
        assertEquals(0, twoVertices.length);
        final float[] collinear = triangulator.triangulate(new float[] {0, 0, 5, 0, 10, 0}, 3);
        assertNotNull(collinear);
        assertEquals(0, collinear.length);
        assertNull(triangulator.triangulate(new float[] {0, 0, 20, 20, 0, 20, 20, 0}, 4));
    }

    private static double shoelace(final float[] xy, final int vertexCount) {
        double sum = 0;
        for (int i = 0; i < vertexCount; i++) {
            final int j = (i + 1) % vertexCount;
            sum += (double) xy[i * 2] * xy[j * 2 + 1] - (double) xy[j * 2] * xy[i * 2 + 1];
        }
        return sum / 2.0;
    }

    private static double soupArea(final float[] soup) {
        double sum = 0;
        for (int i = 0; i + 5 < soup.length; i += 6) {
            final double ux = soup[i + 2] - soup[i];
            final double uy = soup[i + 3] - soup[i + 1];
            final double vx = soup[i + 4] - soup[i];
            final double vy = soup[i + 5] - soup[i + 1];
            sum += Math.abs(ux * vy - uy * vx) / 2.0;
        }
        return sum;
    }

    private static void assertAreaConsistent(final float[] xy, final int vertexCount, final float[] soup) {
        final double expected = Math.abs(shoelace(xy, vertexCount));
        final double actual = soupArea(soup);
        assertEquals(expected, actual, expected * AREA_TOLERANCE);
    }

    private static void assertSamplingOwnership(final float[] xy, final int vertexCount, final float[] soup) {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (int i = 0; i < vertexCount; i++) {
            minX = Math.min(minX, xy[i * 2]);
            minY = Math.min(minY, xy[i * 2 + 1]);
            maxX = Math.max(maxX, xy[i * 2]);
            maxY = Math.max(maxY, xy[i * 2 + 1]);
        }
        final Random random = new Random(42);
        for (int s = 0; s < 2000; s++) {
            final double px = minX + (maxX - minX) * random.nextDouble();
            final double py = minY + (maxY - minY) * random.nextDouble();
            final boolean insidePolygon = evenOddContains(xy, vertexCount, px, py);
            int containing = 0;
            for (int i = 0; i + 5 < soup.length; i += 6) {
                if (triangleContains(soup, i, px, py)) {
                    containing++;
                }
            }
            assertEquals(insidePolygon ? 1 : 0, containing);
        }
    }

    private static boolean evenOddContains(final float[] xy, final int vertexCount, final double px, final double py) {
        boolean inside = false;
        for (int i = 0, j = vertexCount - 1; i < vertexCount; j = i++) {
            final double xi = xy[i * 2];
            final double yi = xy[i * 2 + 1];
            final double xj = xy[j * 2];
            final double yj = xy[j * 2 + 1];
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static boolean triangleContains(final float[] soup, final int offset, final double px, final double py) {
        final double ax = soup[offset];
        final double ay = soup[offset + 1];
        final double bx = soup[offset + 2];
        final double by = soup[offset + 3];
        final double cx = soup[offset + 4];
        final double cy = soup[offset + 5];
        final double d0 = (bx - ax) * (py - ay) - (by - ay) * (px - ax);
        final double d1 = (cx - bx) * (py - by) - (cy - by) * (px - bx);
        final double d2 = (ax - cx) * (py - cy) - (ay - cy) * (px - cx);
        final boolean hasNeg = d0 < -1e-6 || d1 < -1e-6 || d2 < -1e-6;
        final boolean hasPos = d0 > 1e-6 || d1 > 1e-6 || d2 > 1e-6;
        return !(hasNeg && hasPos);
    }

}
