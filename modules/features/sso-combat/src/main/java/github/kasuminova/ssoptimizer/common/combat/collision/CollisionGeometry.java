package github.kasuminova.ssoptimizer.common.combat.collision;

import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

public final class CollisionGeometry {

    private static final float POINT_IN_BOUNDS_RAY_LENGTH = 10000.0f;
    private static final float POINT_IN_BOUNDS_RETRY_DY   = 100.0f;
    private static final float POINT_IN_BOUNDS_VERTEX_EPS = 0.001f;

    private CollisionGeometry() {
    }

    public static @Nullable Vector2f getBoundsIntersectionPoint(final float[] segsA, final int countA,
                                                                final float minXA, final float minYA,
                                                                final float maxXA, final float maxYA,
                                                                final float[] segsB, final int countB,
                                                                final float minXB, final float minYB,
                                                                final float maxXB, final float maxYB) {
        if (countA <= 0 || countB <= 0
                || maxXA < minXB || maxXB < minXA
                || maxYA < minYB || maxYB < minYA) {
            return null;
        }
        final int endA = countA << 2;
        final int endB = countB << 2;
        for (int i = 0; i < endA; i += 4) {
            final float ax1 = segsA[i];
            final float ay1 = segsA[i + 1];
            final float ax2 = segsA[i + 2];
            final float ay2 = segsA[i + 3];
            final float aMinX = ax1 < ax2 ? ax1 : ax2;
            final float aMaxX = ax1 < ax2 ? ax2 : ax1;
            if (aMaxX < minXB || maxXB < aMinX) {
                continue;
            }
            final float aMinY = ay1 < ay2 ? ay1 : ay2;
            final float aMaxY = ay1 < ay2 ? ay2 : ay1;
            if (aMaxY < minYB || maxYB < aMinY) {
                continue;
            }
            final float dx1 = ax2 - ax1;
            final float dy1 = ay2 - ay1;
            for (int j = 0; j < endB; j += 4) {
                final float bx1 = segsB[j];
                final float bx2 = segsB[j + 2];
                if (bx1 < bx2) {
                    if (aMaxX < bx1 || bx2 < aMinX) {
                        continue;
                    }
                } else {
                    if (aMaxX < bx2 || bx1 < aMinX) {
                        continue;
                    }
                }
                final float by1 = segsB[j + 1];
                final float by2 = segsB[j + 3];
                if (by1 < by2) {
                    if (aMaxY < by1 || by2 < aMinY) {
                        continue;
                    }
                } else {
                    if (aMaxY < by2 || by1 < aMinY) {
                        continue;
                    }
                }

                final float dx2 = bx2 - bx1;
                final float dy2 = by2 - by1;
                final float denom = dy2 * dx1 - dx2 * dy1;
                final float rx = ax1 - bx1;
                final float ry = ay1 - by1;
                final float numA = dx2 * ry - dy2 * rx;
                final float numB = dx1 * ry - dy1 * rx;

                if (denom > 0.0f) {
                    if (numA >= 0.0f && numA <= denom && numB >= 0.0f && numB <= denom) {
                        final float ua = numA / denom;
                        return new Vector2f(ax1 + ua * dx1, ay1 + ua * dy1);
                    }
                } else if (denom < 0.0f) {
                    if (numA <= 0.0f && numA >= denom && numB <= 0.0f && numB >= denom) {
                        final float ua = numA / denom;
                        return new Vector2f(ax1 + ua * dx1, ay1 + ua * dy1);
                    }
                } else if (numA == 0.0f && numB == 0.0f) {
                    if (bx1 >= aMinX && bx1 <= aMaxX && by1 >= aMinY && by1 <= aMaxY) {
                        return new Vector2f(bx1, by1);
                    }
                    if (bx2 >= aMinX && bx2 <= aMaxX && by2 >= aMinY && by2 <= aMaxY) {
                        return new Vector2f(bx2, by2);
                    }
                }
            }
        }
        return null;
    }

    public static @Nullable Vector2f getLineBoundsCollisionPoint(final float fx, final float fy,
                                                                 final float tx, final float ty,
                                                                 final float[] segs, final int count,
                                                                 final float bMinX, final float bMinY,
                                                                 final float bMaxX, final float bMaxY) {
        if (count <= 0) {
            return null;
        }
        final float lMinX = fx < tx ? fx : tx;
        final float lMaxX = fx < tx ? tx : fx;
        if (lMaxX < bMinX || bMaxX < lMinX) {
            return null;
        }
        final float lMinY = fy < ty ? fy : ty;
        final float lMaxY = fy < ty ? ty : fy;
        if (lMaxY < bMinY || bMaxY < lMinY) {
            return null;
        }

        final float dx1 = tx - fx;
        final float dy1 = ty - fy;
        boolean found = false;
        float bestDistSq = Float.MAX_VALUE;
        float bestX = 0.0f;
        float bestY = 0.0f;

        final int end = count << 2;
        for (int i = 0; i < end; i += 4) {
            final float bx1 = segs[i];
            final float bx2 = segs[i + 2];
            if (bx1 < bx2) {
                if (lMaxX < bx1 || bx2 < lMinX) {
                    continue;
                }
            } else {
                if (lMaxX < bx2 || bx1 < lMinX) {
                    continue;
                }
            }
            final float by1 = segs[i + 1];
            final float by2 = segs[i + 3];
            if (by1 < by2) {
                if (lMaxY < by1 || by2 < lMinY) {
                    continue;
                }
            } else {
                if (lMaxY < by2 || by1 < lMinY) {
                    continue;
                }
            }

            final float dx2 = bx2 - bx1;
            final float dy2 = by2 - by1;
            final float denom = dy2 * dx1 - dx2 * dy1;
            final float rx = fx - bx1;
            final float ry = fy - by1;
            final float numA = dx2 * ry - dy2 * rx;
            final float numB = dx1 * ry - dy1 * rx;

            final float ix;
            final float iy;
            if (denom > 0.0f) {
                if (numA < 0.0f || numA > denom || numB < 0.0f || numB > denom) {
                    continue;
                }
                final float ua = numA / denom;
                ix = fx + ua * dx1;
                iy = fy + ua * dy1;
            } else if (denom < 0.0f) {
                if (numA > 0.0f || numA < denom || numB > 0.0f || numB < denom) {
                    continue;
                }
                final float ua = numA / denom;
                ix = fx + ua * dx1;
                iy = fy + ua * dy1;
            } else if (numA == 0.0f && numB == 0.0f) {
                if (bx1 >= lMinX && bx1 <= lMaxX && by1 >= lMinY && by1 <= lMaxY) {
                    ix = bx1;
                    iy = by1;
                } else if (bx2 >= lMinX && bx2 <= lMaxX && by2 >= lMinY && by2 <= lMaxY) {
                    ix = bx2;
                    iy = by2;
                } else {
                    continue;
                }
            } else {
                continue;
            }

            final float ddx = fx - ix;
            final float ddy = fy - iy;
            final float distSq = ddx * ddx + ddy * ddy;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestX = ix;
                bestY = iy;
                found = true;
            }
        }
        return found ? new Vector2f(bestX, bestY) : null;
    }

    public static @Nullable Vector2f getClosestPointOnBounds(final float px, final float py,
                                                             final float maxDist,
                                                             final float[] segs, final int count,
                                                             final float bMinX, final float bMinY,
                                                             final float bMaxX, final float bMaxY) {
        if (count <= 0 || !(maxDist > 0.0f)) {
            return null;
        }
        if (px + maxDist < bMinX || px - maxDist > bMaxX
                || py + maxDist < bMinY || py - maxDist > bMaxY) {
            return null;
        }
        boolean found = false;
        float bestDistSq = maxDist * maxDist;
        float bestX = 0.0f;
        float bestY = 0.0f;

        final int end = count << 2;
        for (int i = 0; i < end; i += 4) {
            final float x1 = segs[i];
            final float x2 = segs[i + 2];
            if (x1 < x2) {
                if (px + maxDist < x1 || px - maxDist > x2) {
                    continue;
                }
            } else {
                if (px + maxDist < x2 || px - maxDist > x1) {
                    continue;
                }
            }
            final float y1 = segs[i + 1];
            final float y2 = segs[i + 3];
            if (y1 < y2) {
                if (py + maxDist < y1 || py - maxDist > y2) {
                    continue;
                }
            } else {
                if (py + maxDist < y2 || py - maxDist > y1) {
                    continue;
                }
            }

            final float dx = x2 - x1;
            final float dy = y2 - y1;
            final float lenSq = dx * dx + dy * dy;
            if (lenSq == 0.0f) {
                continue;
            }
            float u = ((px - x1) * dx + (py - y1) * dy) / lenSq;
            if (u < 0.0f) {
                u = 0.0f;
            } else if (u > 1.0f) {
                u = 1.0f;
            }
            final float cx = x1 + u * dx;
            final float cy = y1 + u * dy;
            final float ddx = cx - px;
            final float ddy = cy - py;
            final float distSq = ddx * ddx + ddy * ddy;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestX = cx;
                bestY = cy;
                found = true;
            }
        }
        return found ? new Vector2f(bestX, bestY) : null;
    }

    public static boolean isPointInsideBounds(final float px, final float py,
                                              final float[] segs, final int count,
                                              final float bMinX, final float bMinY,
                                              final float bMaxX, final float bMaxY) {
        if (count <= 0 || px < bMinX || px > bMaxX || py < bMinY || py > bMaxY) {
            return false;
        }
        final int hits0 = countRayIntersections(px, py, POINT_IN_BOUNDS_RAY_LENGTH, 0.0f, segs, count);
        if ((hits0 & 1) == 0) {
            return false;
        }
        final int hits1 = countRayIntersections(
                px, py, POINT_IN_BOUNDS_RAY_LENGTH, POINT_IN_BOUNDS_RETRY_DY, segs, count);
        return (hits1 & 1) == 1;
    }

    private static int countRayIntersections(final float px, final float py,
                                             final float dx1, final float dy1,
                                             final float[] segs, final int count) {
        final float rMaxX = px + dx1;
        final float rMinY = dy1 >= 0.0f ? py : py + dy1;
        final float rMaxY = dy1 >= 0.0f ? py + dy1 : py;
        final int end = count << 2;
        int hits = 0;
        for (int i = 0; i < end; i += 4) {
            final float x1 = segs[i];
            final float x2 = segs[i + 2];
            if (x1 < x2) {
                if (x2 < px || x1 > rMaxX) {
                    continue;
                }
            } else {
                if (x1 < px || x2 > rMaxX) {
                    continue;
                }
            }
            final float y1 = segs[i + 1];
            final float y2 = segs[i + 3];
            if (y1 < y2) {
                if (y2 < rMinY || y1 > rMaxY) {
                    continue;
                }
            } else {
                if (y1 < rMinY || y2 > rMaxY) {
                    continue;
                }
            }

            final float dx2 = x2 - x1;
            final float dy2 = y2 - y1;
            final float denom = dy2 * dx1 - dx2 * dy1;
            // 原版对共线（denom==0 && numA==0 && numB==0）与平行边均不计数，此处直接跳过。
            if (denom == 0.0f) {
                continue;
            }
            final float rx = px - x1;
            final float ry = py - y1;
            final float numA = dx2 * ry - dy2 * rx;
            final float numB = dx1 * ry - dy1 * rx;
            if (denom > 0.0f) {
                if (numA < 0.0f || numA > denom || numB < 0.0f || numB > denom) {
                    continue;
                }
            } else {
                if (numA > 0.0f || numA < denom || numB > 0.0f || numB < denom) {
                    continue;
                }
            }
            final float ua = numA / denom;
            final float hx = px + ua * dx1;
            final float hy = py + ua * dy1;
            if (Math.abs(hx - x1) < POINT_IN_BOUNDS_VERTEX_EPS
                    && Math.abs(hy - y1) < POINT_IN_BOUNDS_VERTEX_EPS) {
                continue;
            }
            hits++;
        }
        return hits;
    }

    /**
     * 判定线段是否与圆相交；相交时将近端点写入 {@code out}（允许为 {@code null}）并返回 {@code true}。
     */
    public static boolean segmentCircleIntersection(final float ax, final float ay,
                                                    final float bx, final float by,
                                                    final float cx, final float cy,
                                                    final float radius,
                                                    final @Nullable Vector2f out) {
        final float dx = bx - ax;
        final float dy = by - ay;
        final float segLenSq = dx * dx + dy * dy;
        final float rSq = radius * radius;
        if (segLenSq == 0.0f) {
            final float fx = ax - cx;
            final float fy = ay - cy;
            if (fx * fx + fy * fy > rSq) {
                return false;
            }
            if (out != null) {
                out.set(ax, ay);
            }
            return true;
        }

        final float u = ((cx - ax) * dx + (cy - ay) * dy) / segLenSq;
        final float lx = ax + u * dx - cx;
        final float ly = ay + u * dy - cy;
        if (lx * lx + ly * ly > rSq) {
            return false;
        }

        final float ox = ax - cx;
        final float oy = ay - cy;
        final float b = 2.0f * (dx * ox + dy * oy);
        final float c = ox * ox + oy * oy - rSq;
        final float disc = b * b - 4.0f * segLenSq * c;
        if (disc < 0.0f) {
            return false;
        }
        final float sqrtDisc = (float) Math.sqrt(disc);
        final float denom = 2.0f * segLenSq;
        final float t1 = (-b + sqrtDisc) / denom;
        final float t2 = (-b - sqrtDisc) / denom;
        float t = t1;
        if ((t2 < t && t2 >= 0.0f) || t < 0.0f) {
            t = t2;
        }
        if (t < 0.0f || t > 1.0f) {
            final float ex = bx - cx;
            final float ey = by - cy;
            if (ex * ex + ey * ey <= rSq) {
                if (out != null) {
                    out.set(bx, by);
                }
                return true;
            }
            return false;
        }
        if (out != null) {
            out.set(ax + t * dx, ay + t * dy);
        }
        return true;
    }

    public static @Nullable Vector2f circleContactPoint(final float ax, final float ay, final float ra,
                                                        final float bx, final float by, final float rb) {
        final float dx = ax - bx;
        final float dy = ay - by;
        final float rSum = ra + rb;
        if (dx * dx + dy * dy > rSum * rSum) {
            return null;
        }
        return new Vector2f(bx + dx * rb / rSum, by + dy * rb / rSum);
    }

}
