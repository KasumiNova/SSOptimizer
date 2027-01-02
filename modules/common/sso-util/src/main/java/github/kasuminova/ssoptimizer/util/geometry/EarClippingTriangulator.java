package github.kasuminova.ssoptimizer.util.geometry;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 基于耳切法的二维简单多边形三角剖分器，无内部可变状态，可跨线程共享复用。
 */
public final class EarClippingTriangulator {

    private static final float[] EMPTY = new float[0];

    private static final float EPSILON = 0.1F;

    private static final double COLLINEAR_SIN         = 1e-3;
    private static final double INSIDE_RATIO          = 1e-9;
    private static final double DEGENERATE_AREA_RATIO = 1e-12;

    /**
     * 对交错排列的二维顶点序列 {@code [x0, y0, x1, y1, ...]} 进行三角剖分，返回三角形顶点坐标数组。
     * 顶点数不足 3 时返回空数组；遇到自交轮廓、退化零面积或无法完成剖分时返回 {@code null}。
     */
    public float @Nullable [] triangulate(final float[] xy, final int vertexCount) {
        Objects.requireNonNull(xy, "xy");
        final float[] pts = preprocess(xy, vertexCount);
        final int n = pts.length >>> 1;
        if (n < 3) {
            return EMPTY;
        }

        // 自交轮廓可能产生错误覆盖，返回 null 交由调用方处理。
        if (selfIntersects(pts)) {
            return null;
        }

        final double areaX2 = signedAreaX2(pts);
        final double extentX2 = bboxExtentX2(pts);
        if (Math.abs(areaX2) <= extentX2 * DEGENERATE_AREA_RATIO) {
            return null;
        }
        if (areaX2 < 0) {
            reverse(pts);
        }

        if (isConvex(pts)) {
            return triangleFan(pts);
        }
        return earClip(pts, extentX2 * DEGENERATE_AREA_RATIO);
    }

    private static float[] preprocess(final float[] xy, final int vertexCount) {
        final int n = Math.max(0, Math.min(vertexCount, xy.length >>> 1));
        final float[] pts = new float[n * 2];

        int m = 0;
        for (int i = 0; i < n; i++) {
            final float x = xy[i * 2];
            final float y = xy[i * 2 + 1];
            if (m > 0 && near(pts[(m - 1) * 2], pts[(m - 1) * 2 + 1], x, y)) {
                continue;
            }
            pts[m * 2] = x;
            pts[m * 2 + 1] = y;
            m++;
        }
        while (m > 1 && near(pts[0], pts[1], pts[(m - 1) * 2], pts[(m - 1) * 2 + 1])) {
            m--;
        }

        boolean changed = true;
        int rounds = 0;
        while (changed && m >= 3 && rounds++ <= m) {
            changed = false;
            final int deduped = compactConsecutiveNear(pts, m);
            if (deduped != m) {
                m = deduped;
                changed = true;
                if (m < 3) {
                    break;
                }
            }
            for (int i = 0; i < m && m >= 3; i++) {
                final int prev = (i - 1 + m) % m;
                final int next = (i + 1) % m;
                if (collinearOrSpike(pts, prev, i, next)) {
                    System.arraycopy(pts, (i + 1) * 2, pts, i * 2, (m - i - 1) * 2);
                    m--;
                    changed = true;
                    i--;
                }
            }
        }
        if (m >= 2) {
            m = compactConsecutiveNear(pts, m);
        }

        if (m == n && rounds == 1 && !changed) {
            return pts;
        }
        final float[] trimmed = new float[m * 2];
        System.arraycopy(pts, 0, trimmed, 0, trimmed.length);
        return trimmed;
    }

    private static int compactConsecutiveNear(final float[] pts, final int m) {
        int out = 0;
        for (int i = 0; i < m; i++) {
            final float x = pts[i * 2];
            final float y = pts[i * 2 + 1];
            if (out > 0 && near(pts[(out - 1) * 2], pts[(out - 1) * 2 + 1], x, y)) {
                continue;
            }
            if (out != i) {
                pts[out * 2] = x;
                pts[out * 2 + 1] = y;
            }
            out++;
        }
        while (out > 1 && near(pts[0], pts[1], pts[(out - 1) * 2], pts[(out - 1) * 2 + 1])) {
            out--;
        }
        return out;
    }

    private static boolean near(final float ax, final float ay, final float bx, final float by) {
        return Math.abs(ax - bx) < EPSILON && Math.abs(ay - by) < EPSILON;
    }

    private static boolean collinearOrSpike(final float[] pts, final int prev, final int cur, final int next) {
        final double ux = pts[cur * 2] - pts[prev * 2];
        final double uy = pts[cur * 2 + 1] - pts[prev * 2 + 1];
        final double vx = pts[next * 2] - pts[cur * 2];
        final double vy = pts[next * 2 + 1] - pts[cur * 2 + 1];
        final double lenProduct = Math.hypot(ux, uy) * Math.hypot(vx, vy);
        if (lenProduct == 0) {
            return true;
        }
        final double cross = ux * vy - uy * vx;
        return Math.abs(cross) <= COLLINEAR_SIN * lenProduct;
    }

    private static double signedAreaX2(final float[] pts) {
        final int n = pts.length >>> 1;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            final int j = (i + 1) % n;
            sum += (double) pts[i * 2] * pts[j * 2 + 1] - (double) pts[j * 2] * pts[i * 2 + 1];
        }
        return sum;
    }

    private static double bboxExtentX2(final float[] pts) {
        final int n = pts.length >>> 1;
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            final float x = pts[i * 2];
            final float y = pts[i * 2 + 1];
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        final double w = maxX - minX;
        final double h = maxY - minY;
        return w * w + h * h;
    }

    private static void reverse(final float[] pts) {
        final int n = pts.length >>> 1;
        for (int i = 0, j = n - 1; i < j; i++, j--) {
            final float tx = pts[i * 2];
            final float ty = pts[i * 2 + 1];
            pts[i * 2] = pts[j * 2];
            pts[i * 2 + 1] = pts[j * 2 + 1];
            pts[j * 2] = tx;
            pts[j * 2 + 1] = ty;
        }
    }

    private static boolean isConvex(final float[] pts) {
        final int n = pts.length >>> 1;
        for (int i = 0; i < n; i++) {
            final int prev = (i - 1 + n) % n;
            final int next = (i + 1) % n;
            if (cross(pts, prev, i, next) <= 0) {
                return false;
            }
        }
        return true;
    }

    private static float[] triangleFan(final float[] pts) {
        final int n = pts.length >>> 1;
        final float[] out = new float[(n - 2) * 6];
        int pos = 0;
        for (int i = 1; i < n - 1; i++) {
            out[pos++] = pts[0];
            out[pos++] = pts[1];
            out[pos++] = pts[i * 2];
            out[pos++] = pts[i * 2 + 1];
            out[pos++] = pts[(i + 1) * 2];
            out[pos++] = pts[(i + 1) * 2 + 1];
        }
        return out;
    }

    private static float @Nullable [] earClip(final float[] pts, final double degenerateAreaEps) {
        final int n = pts.length >>> 1;
        final int[] prev = new int[n];
        final int[] next = new int[n];
        for (int i = 0; i < n; i++) {
            prev[i] = (i - 1 + n) % n;
            next[i] = (i + 1) % n;
        }

        final float[] out = new float[(n - 2) * 6];
        int outPos = 0;
        int remaining = n;
        final int maxIterations = n * n + 16;
        int iterations = 0;
        int cursor = 0;

        while (remaining > 3) {
            boolean clipped = false;
            int v = cursor;
            for (int k = 0; k < remaining; k++) {
                final int a = prev[v];
                final int b = next[v];
                if (isEar(pts, a, v, b, next)) {
                    emit(out, outPos, pts, a, v, b);
                    outPos += 6;
                    next[a] = b;
                    prev[b] = a;
                    remaining--;
                    cursor = a;
                    clipped = true;
                    break;
                }
                v = next[v];
            }
            if (!clipped) {
                // 切耳后新相邻的共线顶点会导致耳面积归零停滞，移除该零面积顶点以继续推进。
                final int degenerateVertex = findDegenerateCollinearVertex(pts, cursor, remaining, prev, next, degenerateAreaEps);
                if (degenerateVertex < 0) {
                    return null;
                }
                final int a = prev[degenerateVertex];
                final int b = next[degenerateVertex];
                next[a] = b;
                prev[b] = a;
                remaining--;
                cursor = a;
            }
            if (++iterations > maxIterations) {
                return null;
            }
        }

        if (remaining == 3 && Math.abs(cross(pts, prev[cursor], cursor, next[cursor])) > degenerateAreaEps) {
            emit(out, outPos, pts, prev[cursor], cursor, next[cursor]);
            outPos += 6;
        }
        return outPos == out.length ? out : Arrays.copyOf(out, outPos);
    }

    private static int findDegenerateCollinearVertex(final float[] pts, final int cursor, final int remaining,
                                                     final int[] prev, final int[] next, final double degenerateAreaEps) {
        int v = cursor;
        for (int k = 0; k < remaining; k++) {
            final int a = prev[v];
            final int b = next[v];
            final double earArea = cross(pts, a, v, b);
            if (Math.abs(earArea) <= degenerateAreaEps) {
                return v;
            }
            v = next[v];
        }
        return -1;
    }

    private static boolean isEar(final float[] pts, final int a, final int v, final int b, final int[] next) {
        final double earArea = cross(pts, a, v, b);
        if (earArea <= 0) {
            return false;
        }
        for (int p = next[b]; p != a; p = next[p]) {
            if (insideOrOnEdge(pts, p, a, v, b, earArea)) {
                return false;
            }
        }
        return true;
    }

    // 边界点也必须排除，否则耳三角形可能跨越凹口。
    private static boolean insideOrOnEdge(final float[] pts, final int p, final int a, final int b, final int c,
                                          final double earArea) {
        final double threshold = earArea * INSIDE_RATIO;
        return cross(pts, a, b, p) > -threshold
                && cross(pts, b, c, p) > -threshold
                && cross(pts, c, a, p) > -threshold;
    }

    private static double cross(final float[] pts, final int a, final int b, final int c) {
        final double abx = pts[b * 2] - pts[a * 2];
        final double aby = pts[b * 2 + 1] - pts[a * 2 + 1];
        final double acx = pts[c * 2] - pts[a * 2];
        final double acy = pts[c * 2 + 1] - pts[a * 2 + 1];
        return abx * acy - aby * acx;
    }

    private static boolean selfIntersects(final float[] pts) {
        final int n = pts.length >>> 1;
        for (int i = 0; i < n; i++) {
            final int i2 = (i + 1) % n;
            for (int j = i + 1; j < n; j++) {
                final int j2 = (j + 1) % n;
                if (j == i2 || j2 == i) {
                    continue;
                }
                if (segmentsIntersect(pts, i, i2, j, j2)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean segmentsIntersect(final float[] pts, final int a, final int b, final int c, final int d) {
        final double o1 = cross(pts, a, b, c);
        final double o2 = cross(pts, a, b, d);
        final double o3 = cross(pts, c, d, a);
        final double o4 = cross(pts, c, d, b);
        if (o1 * o2 < 0 && o3 * o4 < 0) {
            return true;
        }
        return (o1 == 0 && onSegment(pts, a, b, c))
                || (o2 == 0 && onSegment(pts, a, b, d))
                || (o3 == 0 && onSegment(pts, c, d, a))
                || (o4 == 0 && onSegment(pts, c, d, b));
    }

    private static boolean onSegment(final float[] pts, final int a, final int b, final int p) {
        final double px = pts[p * 2];
        final double py = pts[p * 2 + 1];
        return px >= Math.min(pts[a * 2], pts[b * 2]) && px <= Math.max(pts[a * 2], pts[b * 2])
                && py >= Math.min(pts[a * 2 + 1], pts[b * 2 + 1]) && py <= Math.max(pts[a * 2 + 1], pts[b * 2 + 1]);
    }

    private static void emit(final float[] out, final int pos, final float[] pts, final int a, final int b, final int c) {
        out[pos] = pts[a * 2];
        out[pos + 1] = pts[a * 2 + 1];
        out[pos + 2] = pts[b * 2];
        out[pos + 3] = pts[b * 2 + 1];
        out[pos + 4] = pts[c * 2];
        out[pos + 5] = pts[c * 2 + 1];
    }

}
