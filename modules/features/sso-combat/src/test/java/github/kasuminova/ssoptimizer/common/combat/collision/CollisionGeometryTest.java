package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.api.combat.CollisionClass;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CollisionEngine;
import com.fs.starfarer.combat.CollisionHandler;
import com.fs.starfarer.combat.CollisionType;
import com.fs.util.VectorMathUtils;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollisionGeometryTest {

    private static final float EPS = 1e-4f;

    @Test
    void boundsIntersectionMatchesVanillaOnEdgeAndRandomCases() {
        final float[][][] edgePairs = {
                {{0, 0, 10, 0}, {5, 0, 15, 0}},
                {{0, 0, 10, 0}, {12, 0, 20, 0}},
                {{0, 0, 10, 0}, {0, 5, 10, 5}},
                {{0, 0, 10, 0}, {10, 0, 10, 10}},
                {{0, 0, 10, 0}, {5, 0, 5, 10}},
                {{0, 0, 10, 10}, {0, 10, 10, 0}},
                {{5, 5, 5, 5}, {0, 0, 10, 10}},
        };
        for (int idx = 0; idx < edgePairs.length; idx++) {
            final Bounds b1 = boundsOf(edgePairs[idx][0]);
            final Bounds b2 = boundsOf(edgePairs[idx][1]);
            final Vector2f expected = CollisionEngine.getBoundsIntersectionPoint(b1, b2);
            final Vector2f actual = callFastBoundsIntersection(b1, b2);
            assertVectorEquals(expected, actual, "edgePair#" + idx);
        }

        final Random rng = new Random(20260101L);
        for (int trial = 0; trial < 300; trial++) {
            final Bounds b1 = randomPolygonBounds(rng, 5 + rng.nextInt(8), rng.nextFloat() * 120 - 60, rng.nextFloat() * 120 - 60, 40);
            final Bounds b2 = randomPolygonBounds(rng, 5 + rng.nextInt(8), rng.nextFloat() * 120 - 60, rng.nextFloat() * 120 - 60, 40);
            final Vector2f expected = CollisionEngine.getBoundsIntersectionPoint(b1, b2);
            final Vector2f actual = callFastBoundsIntersection(b1, b2);
            assertVectorEquals(expected, actual, "randomBounds#" + trial);
        }
    }

    @Test
    void lineBoundsCollisionMatchesVanillaNearestIntersection() {
        final Random rng = new Random(20260202L);
        for (int trial = 0; trial < 300; trial++) {
            final Bounds b = randomPolygonBounds(rng, 6 + rng.nextInt(10), 0, 0, 80);
            final Vector2f from = new Vector2f(rng.nextFloat() * 300 - 150, rng.nextFloat() * 300 - 150);
            final Vector2f to = new Vector2f(rng.nextFloat() * 300 - 150, rng.nextFloat() * 300 - 150);
            final Vector2f expected = CollisionEngine.getLineBoundsCollisionPoint(from, to, b);

            final BoundsPoseCache cache = new BoundsPoseCache();
            assertTrue(cache.ensureWorldSegsReady(b.segments));
            final Vector2f actual = CollisionGeometry.getLineBoundsCollisionPoint(
                    from.x, from.y, to.x, to.y,
                    cache.worldSegs(), cache.worldSegCount(),
                    cache.worldMinX(), cache.worldMinY(), cache.worldMaxX(), cache.worldMaxY());
            assertVectorEquals(expected, actual, "lineBounds#" + trial);
        }
    }

    @Test
    void closestPointOnBoundsMatchesVanillaFormula() {
        final Random rng = new Random(20260303L);
        for (int trial = 0; trial < 300; trial++) {
            final Bounds b = randomPolygonBounds(rng, 4 + rng.nextInt(10), 20, -30, 60);
            if (trial % 25 == 0) {
                b.addSegment(5, 5, 5, 5);
            }
            final Vector2f pt = new Vector2f(rng.nextFloat() * 240 - 120, rng.nextFloat() * 240 - 120);
            final float maxDist = 5.0f + rng.nextFloat() * 90.0f;

            final Vector2f expected = vanillaClosestPointOnBounds(pt, maxDist, b);
            final BoundsPoseCache cache = new BoundsPoseCache();
            assertTrue(cache.ensureWorldSegsReady(b.segments));
            final Vector2f actual = CollisionGeometry.getClosestPointOnBounds(
                    pt.x, pt.y, maxDist,
                    cache.worldSegs(), cache.worldSegCount(),
                    cache.worldMinX(), cache.worldMinY(), cache.worldMaxX(), cache.worldMaxY());
            assertVectorEquals(expected, actual, "closestPoint#" + trial);
        }
        assertNull(CollisionGeometry.getClosestPointOnBounds(0, 0, 0.0f, new float[] {0, 0, 10, 0}, 1, 0, 0, 10, 0));
        assertNull(CollisionGeometry.getClosestPointOnBounds(0, 0, Float.NaN, new float[] {0, 0, 10, 0}, 1, 0, 0, 10, 0));
    }

    @Test
    void isPointInsideBoundsMatchesVanillaOnConvexConcaveAndVertexRays() {
        final Bounds uShape = new Bounds();
        uShape.addSegment(0, 0, 100, 0);
        uShape.addSegment(100, 100);
        uShape.addSegment(70, 100);
        uShape.addSegment(70, 30);
        uShape.addSegment(30, 30);
        uShape.addSegment(30, 100);
        uShape.addSegment(0, 100);
        uShape.addSegment(0, 0);

        final BoundsPoseCache cache = new BoundsPoseCache();
        assertTrue(cache.ensureWorldSegsReady(uShape.segments));

        final float[][] probePoints = {
                {15, 50},
                {85, 50},
                {50, 15},
                {50, 60},
                {10, 30},
                {-10, 30},
                {200, 50},
                {50, 0},
        };
        for (final float[] p : probePoints) {
            final Vector2f v = new Vector2f(p[0], p[1]);
            final boolean expected = CollisionEngine.isPointInsideBounds(v, uShape);
            final boolean actual = CollisionGeometry.isPointInsideBounds(
                    v.x, v.y,
                    cache.worldSegs(), cache.worldSegCount(),
                    cache.worldMinX(), cache.worldMinY(), cache.worldMaxX(), cache.worldMaxY());
            assertEquals(expected, actual, "uShape point (" + p[0] + ", " + p[1] + ")");
        }

        final Random rng = new Random(20260404L);
        for (int trial = 0; trial < 200; trial++) {
            final Bounds poly = randomPolygonBounds(rng, 5 + rng.nextInt(8), 0, 0, 75);
            final BoundsPoseCache polyCache = new BoundsPoseCache();
            assertTrue(polyCache.ensureWorldSegsReady(poly.segments));
            for (int q = 0; q < 10; q++) {
                final Vector2f pt = new Vector2f(rng.nextFloat() * 200 - 100, rng.nextFloat() * 200 - 100);
                final boolean expected = CollisionEngine.isPointInsideBounds(pt, poly);
                final boolean actual = CollisionGeometry.isPointInsideBounds(
                        pt.x, pt.y,
                        polyCache.worldSegs(), polyCache.worldSegCount(),
                        polyCache.worldMinX(), polyCache.worldMinY(),
                        polyCache.worldMaxX(), polyCache.worldMaxY());
                assertEquals(expected, actual, "poly#" + trial + " q#" + q);
            }
        }
    }

    @Test
    void segmentCircleIntersectionAndCircleContactMatchVanilla() {
        final float[][] fixedCases = {
                {-100, 0, 100, 0, 0, 0, 25},
                {-100, 25, 100, 25, 0, 0, 25},
                {-100, 30, 100, 30, 0, 0, 25},
                {0, 0, 100, 0, 0, 0, 25},
                {-100, 0, 5, 0, 0, 0, 25},
                {-5, 0, 5, 0, 0, 0, 25},
                {5, 5, 5, 5, 0, 0, 25},
                {50, 50, 50, 50, 0, 0, 25},
        };
        final Vector2f out = new Vector2f();
        for (int i = 0; i < fixedCases.length; i++) {
            final float[] c = fixedCases[i];
            final Vector2f a = new Vector2f(c[0], c[1]);
            final Vector2f b = new Vector2f(c[2], c[3]);
            final Vector2f center = new Vector2f(c[4], c[5]);
            final Vector2f expected = VectorMathUtils.segmentCircleIntersection(a, b, center, c[6]);
            final boolean hitBool = CollisionGeometry.segmentCircleIntersection(c[0], c[1], c[2], c[3], c[4], c[5], c[6], null);
            final boolean hitOut = CollisionGeometry.segmentCircleIntersection(c[0], c[1], c[2], c[3], c[4], c[5], c[6], out);
            assertEquals(expected != null, hitBool, "fixedBool#" + i);
            assertEquals(expected != null, hitOut, "fixedOut#" + i);
            if (expected != null) {
                assertVectorEquals(expected, out, "fixedPoint#" + i);
            }
        }

        final Random rng = new Random(20260505L);
        for (int i = 0; i < 400; i++) {
            final float ax = rng.nextFloat() * 400 - 200;
            final float ay = rng.nextFloat() * 400 - 200;
            final float bx = rng.nextFloat() * 400 - 200;
            final float by = rng.nextFloat() * 400 - 200;
            final float cx = rng.nextFloat() * 200 - 100;
            final float cy = rng.nextFloat() * 200 - 100;
            final float r = 10.0f + rng.nextFloat() * 80.0f;

            final Vector2f expected = VectorMathUtils.segmentCircleIntersection(
                    new Vector2f(ax, ay), new Vector2f(bx, by), new Vector2f(cx, cy), r);
            final boolean hit = CollisionGeometry.segmentCircleIntersection(ax, ay, bx, by, cx, cy, r, out);
            assertEquals(expected != null, hit, "randSegCircle#" + i);
            if (expected != null) {
                assertEquals(expected.x, out.x, 1e-3f, "randSegCirclePt#" + i + " x 不一致");
                assertEquals(expected.y, out.y, 1e-3f, "randSegCirclePt#" + i + " y 不一致");
            }

            final Vector2f ccExpected = VectorMathUtils.circleContactPoint(
                    new Vector2f(ax, ay), r, new Vector2f(cx, cy), r * 0.7f);
            final Vector2f ccActual = CollisionGeometry.circleContactPoint(ax, ay, r, cx, cy, r * 0.7f);
            assertVectorEquals(ccExpected, ccActual, "circleContact#" + i);
        }
    }

    @Test
    void boundsPoseCacheMatchesVanillaTransformAndInvalidationLifecycle() {
        final Bounds vanilla = new Bounds();
        final Bounds cached = new Bounds();
        final float[][] segs = {
                {-20, -10, 30, -15},
                {30, -15, 40, 20},
                {40, 20, -25, 25},
                {-25, 25, -20, -10},
        };
        for (final float[] s : segs) {
            vanilla.addSegment(s[0], s[1], s[2], s[3]);
            cached.addSegment(s[0], s[1], s[2], s[3]);
        }
        vanilla.origSegments.get(1).isBreakEdge = true;
        cached.origSegments.get(1).isBreakEdge = true;

        final BoundsPoseCache poseCache = new BoundsPoseCache();
        assertFalse(poseCache.isPoseHit(37.5f, 120.0f, -45.0f, cached.origSegments.size()));

        final Vector2f loc = new Vector2f(120.0f, -45.0f);
        vanilla.rotateAndTranslate(37.5f, loc);
        poseCache.recomputeWorld(37.5f, loc.x, loc.y, cached.origSegments, cached.segments, null);

        assertTrue(poseCache.isPoseHit(37.5f, loc.x, loc.y, cached.origSegments.size()));
        assertFalse(poseCache.isPoseHit(38.0f, loc.x, loc.y, cached.origSegments.size()));
        assertFalse(poseCache.isPoseHit(37.5f, loc.x + 1.0f, loc.y, cached.origSegments.size()));
        assertEquals(4, poseCache.worldSegCount());
        assertTrue(cached.segments.get(1).isBreakEdge);

        float expMinX = Float.POSITIVE_INFINITY;
        float expMinY = Float.POSITIVE_INFINITY;
        float expMaxX = Float.NEGATIVE_INFINITY;
        float expMaxY = Float.NEGATIVE_INFINITY;
        final float[] ws = poseCache.worldSegs();
        for (int i = 0; i < 4; i++) {
            final Bounds.BoundsSegment vs = vanilla.segments.get(i);
            final Bounds.BoundsSegment cs = cached.segments.get(i);
            assertEquals(vs.x1, cs.x1, 1e-5f);
            assertEquals(vs.y1, cs.y1, 1e-5f);
            assertEquals(vs.x2, cs.x2, 1e-5f);
            assertEquals(vs.y2, cs.y2, 1e-5f);
            assertEquals(vs.x1, ws[i * 4], 1e-5f);
            assertEquals(vs.y1, ws[i * 4 + 1], 1e-5f);
            assertEquals(vs.x2, ws[i * 4 + 2], 1e-5f);
            assertEquals(vs.y2, ws[i * 4 + 3], 1e-5f);
            expMinX = Math.min(expMinX, Math.min(vs.x1, vs.x2));
            expMinY = Math.min(expMinY, Math.min(vs.y1, vs.y2));
            expMaxX = Math.max(expMaxX, Math.max(vs.x1, vs.x2));
            expMaxY = Math.max(expMaxY, Math.max(vs.y1, vs.y2));
        }
        assertEquals(expMinX, poseCache.worldMinX(), 1e-5f);
        assertEquals(expMinY, poseCache.worldMinY(), 1e-5f);
        assertEquals(expMaxX, poseCache.worldMaxX(), 1e-5f);
        assertEquals(expMaxY, poseCache.worldMaxY(), 1e-5f);

        cached.origSegments.get(0).set(-50, -50, 50, -50);
        vanilla.origSegments.get(0).set(-50, -50, 50, -50);
        poseCache.invalidate();
        assertFalse(poseCache.isPoseHit(37.5f, loc.x, loc.y, cached.origSegments.size()));

        vanilla.rotateAndTranslate(37.5f, loc);
        poseCache.recomputeWorld(37.5f, loc.x, loc.y, cached.origSegments, cached.segments, null);
        assertEquals(vanilla.segments.get(0).x1, poseCache.worldSegs()[0], 1e-5f);
        assertEquals(vanilla.segments.get(0).y1, poseCache.worldSegs()[1], 1e-5f);

        cached.clear();
        poseCache.clearBounds();
        assertFalse(poseCache.isCachedValid());
        assertEquals(0, poseCache.worldSegCount());
        assertFalse(poseCache.ensureWorldSegsReady(cached.segments));
    }

    @Test
    void collisionHandlerTableMatchesSymmetryRelationsAndSync() {
        final CollisionHandlerTable table = new CollisionHandlerTable();
        assertEquals(CollisionClass.values().length * CollisionClass.values().length * 2, table.slotCount());

        final CollisionHandler hAny = noopHandler();
        final CollisionHandler hEnemy = noopHandler();
        final CollisionHandler hFriendly = noopHandler();

        table.register(hAny, new CollisionType(CollisionClass.SHIP, CollisionClass.ASTEROID, CollisionType.CollisionRelation.ANY));
        table.register(hEnemy, new CollisionType(CollisionClass.PROJECTILE_NO_FF, CollisionClass.SHIP, CollisionType.CollisionRelation.ENEMY));
        table.register(hFriendly, new CollisionType(CollisionClass.FIGHTER, CollisionClass.MISSILE_FF, CollisionType.CollisionRelation.FRIENDLY));
        table.register(hAny, new CollisionType(CollisionClass.SHIP, CollisionClass.SHIP, CollisionType.CollisionRelation.ANY));

        assertSame(hAny, table.lookup(CollisionClass.SHIP.ordinal(), CollisionClass.ASTEROID.ordinal(), true));
        assertSame(hAny, table.lookup(CollisionClass.ASTEROID.ordinal(), CollisionClass.SHIP.ordinal(), false));
        assertSame(hEnemy, table.lookup(CollisionClass.PROJECTILE_NO_FF.ordinal(), CollisionClass.SHIP.ordinal(), false));
        assertSame(hEnemy, table.lookup(CollisionClass.SHIP.ordinal(), CollisionClass.PROJECTILE_NO_FF.ordinal(), false));
        assertNull(table.lookup(CollisionClass.PROJECTILE_NO_FF.ordinal(), CollisionClass.SHIP.ordinal(), true));
        assertSame(hFriendly, table.lookup(CollisionClass.MISSILE_FF.ordinal(), CollisionClass.FIGHTER.ordinal(), true));
        assertNull(table.lookup(CollisionClass.MISSILE_FF.ordinal(), CollisionClass.FIGHTER.ordinal(), false));

        assertEquals(3, table.uniqueHandlers().length);
        assertSame(hAny, table.uniqueHandlers()[0]);
        assertSame(hEnemy, table.uniqueHandlers()[1]);
        assertSame(hFriendly, table.uniqueHandlers()[2]);

        final Map<CollisionType, CollisionHandler> externalMap = new HashMap<>();
        externalMap.put(new CollisionType(CollisionClass.RAY, CollisionClass.SHIP, CollisionType.CollisionRelation.ANY), hEnemy);
        table.syncIfNeeded(externalMap);
        assertEquals(1, table.uniqueHandlers().length);
        assertSame(hEnemy, table.lookup(CollisionClass.SHIP.ordinal(), CollisionClass.RAY.ordinal(), true));
        assertNull(table.lookup(CollisionClass.SHIP.ordinal(), CollisionClass.ASTEROID.ordinal(), true));
    }

    private static CollisionHandler noopHandler() {
        return new CollisionHandler() {

            @Override
            public void handleCollision(final Object a, final Object b, final Vector2f point,
                                        final boolean shieldA, final boolean shieldB, final float dt) {
            }

            @Override
            public void advance(final float dt) {
            }

        };
    }

    private static @Nullable Vector2f callFastBoundsIntersection(final Bounds b1, final Bounds b2) {
        final BoundsPoseCache c1 = new BoundsPoseCache();
        final BoundsPoseCache c2 = new BoundsPoseCache();
        if (!c1.ensureWorldSegsReady(b1.segments) || !c2.ensureWorldSegsReady(b2.segments)) {
            return null;
        }
        return CollisionGeometry.getBoundsIntersectionPoint(
                c1.worldSegs(), c1.worldSegCount(), c1.worldMinX(), c1.worldMinY(), c1.worldMaxX(), c1.worldMaxY(),
                c2.worldSegs(), c2.worldSegCount(), c2.worldMinX(), c2.worldMinY(), c2.worldMaxX(), c2.worldMaxY());
    }

    private static @Nullable Vector2f vanillaClosestPointOnBounds(final Vector2f pt, final float maxDist, final Bounds bounds) {
        Vector2f closest = null;
        float minDist = Float.MAX_VALUE;
        for (final Bounds.BoundsSegment seg : bounds.segments) {
            final Vector2f candidate = VectorMathUtils.closestPointOnSegment(seg.p1, seg.p2, pt);
            final float dist = Vector2f.sub(candidate, pt, new Vector2f()).length();
            if (dist < maxDist && dist < minDist) {
                minDist = dist;
                closest = candidate;
            }
        }
        return closest;
    }

    private static Bounds boundsOf(final float[] seg) {
        final Bounds b = new Bounds();
        b.addSegment(seg[0], seg[1], seg[2], seg[3]);
        return b;
    }

    private static Bounds randomPolygonBounds(final Random rng, final int sides,
                                              final float cx, final float cy, final float radius) {
        final Bounds b = new Bounds();
        final float[] xs = new float[sides];
        final float[] ys = new float[sides];
        for (int i = 0; i < sides; i++) {
            final double angle = (2.0 * Math.PI * i) / sides + rng.nextDouble() * 0.25;
            final float r = radius * (0.4f + rng.nextFloat() * 0.6f);
            xs[i] = cx + (float) Math.cos(angle) * r;
            ys[i] = cy + (float) Math.sin(angle) * r;
        }
        for (int i = 0; i < sides; i++) {
            final int next = (i + 1) % sides;
            b.addSegment(xs[i], ys[i], xs[next], ys[next]);
        }
        return b;
    }

    private static void assertVectorEquals(final @Nullable Vector2f expected, final @Nullable Vector2f actual, final String msg) {
        if (expected == null) {
            assertNull(actual, msg + " 期望为 null，实际 " + actual);
            return;
        }
        assertNotNull(actual, msg + " 期望 " + expected + "，实际为 null");
        assertEquals(expected.x, actual.x, EPS, msg + " x 不一致");
        assertEquals(expected.y, actual.y, EPS, msg + " y 不一致");
    }

}
