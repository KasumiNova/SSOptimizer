package github.kasuminova.ssoptimizer.common.combat.collision;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

import java.util.BitSet;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollisionBroadPhaseSapTest {

    @Test
    void smallCountsAndReuseAcrossFramesMatchBruteForce() {
        final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();
        final IntArrayList out = new IntArrayList();

        sap.beginFrame(0);
        sap.build();
        assertEquals(0, sap.entityCount());
        assertEquals(0, sap.pairEdgeCount());
        sap.queryBeamCandidates(0.0f, 0.0f, 100.0f, 100.0f, 0.0f, out);
        assertTrue(out.isEmpty());

        sap.beginFrame(1);
        sap.addEntityBounds(0, -10.0f, -10.0f, 10.0f, 10.0f);
        sap.build();
        assertEquals(1, sap.entityCount());
        assertEquals(0, sap.pairEdgeCount());
        assertEquals(-1, sap.firstCandidateEdge(0));
        sap.queryBeamCandidates(-50.0f, 0.0f, 50.0f, 0.0f, 0.0f, out);
        assertEquals(1, out.size());
        assertEquals(0, out.getInt(0));

        sap.beginFrame(2);
        sap.addEntityBounds(0, 0.0f, 0.0f, 10.0f, 10.0f);
        sap.addEntityBounds(1, 10.0f, 10.0f, 20.0f, 20.0f);
        sap.build();
        assertEquals(1, sap.pairEdgeCount(), "相切包围盒必须产生候选对");
        sap.collectCandidatesAfter(0, out);
        assertEquals(1, out.size());
        assertEquals(1, out.getInt(0));
        assertEquals(-1, sap.firstCandidateEdge(1));

        sap.beginFrame(2);
        sap.addEntityBounds(0, 0.0f, 0.0f, 10.0f, 10.0f);
        sap.addEntityBounds(1, 10.01f, 0.0f, 20.0f, 10.0f);
        sap.build();
        assertEquals(0, sap.pairEdgeCount(), "分离包围盒不应产生候选对");
    }

    @Test
    void randomStressScenariosMatchBruteForceExactly() {
        final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();
        final Random rng = new Random(20261225L);

        verifyRandomScenario(sap, rng, 100, 4000.0f, 4000.0f, 10.0f, 200.0f, false);
        verifyRandomScenario(sap, rng, 1500, 16000.0f, 16000.0f, 8.0f, 480.0f, true);
        verifyRandomScenario(sap, rng, 300, 120.0f, 120.0f, 15.0f, 80.0f, false);
        verifyMixedScaleScenario(sap, rng, 1200);
    }

    @Test
    void adaptiveAxisSwitchesToYForVerticalColumnAndToXForHorizontalLine() {
        final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();
        final Random rng = new Random(424242L);
        final int n = 400;
        final float[] minX = new float[n];
        final float[] minY = new float[n];
        final float[] maxX = new float[n];
        final float[] maxY = new float[n];

        sap.beginFrame(n);
        for (int i = 0; i < n; i++) {
            final float cx = 500.0f + (rng.nextFloat() - 0.5f) * 20.0f;
            final float cy = -8000.0f + i * 40.0f;
            final float r = 15.0f + rng.nextFloat() * 30.0f;
            minX[i] = cx - r;
            minY[i] = cy - r;
            maxX[i] = cx + r;
            maxY[i] = cy + r;
            sap.addEntityBounds(i, minX[i], minY[i], maxX[i], maxY[i]);
        }
        sap.build();
        assertTrue(sap.isUsingYAxis(), "沿 Y 轴排成纵队时应自动切换到 Y 轴扫描");
        assertPairsMatchBruteForce(sap, minX, minY, maxX, maxY, n);

        sap.beginFrame(n);
        for (int i = 0; i < n; i++) {
            final float cx = -8000.0f + i * 40.0f;
            final float cy = -300.0f + (rng.nextFloat() - 0.5f) * 20.0f;
            final float r = 15.0f + rng.nextFloat() * 30.0f;
            minX[i] = cx - r;
            minY[i] = cy - r;
            maxX[i] = cx + r;
            maxY[i] = cy + r;
            sap.addEntityBounds(i, minX[i], minY[i], maxX[i], maxY[i]);
        }
        sap.build();
        assertFalse(sap.isUsingYAxis(), "沿 X 轴排成横队时应选择 X 轴扫描");
        assertPairsMatchBruteForce(sap, minX, minY, maxX, maxY, n);
    }

    @Test
    void eccentricShieldUnionAndNonFiniteCoordinatesHandledSafely() {
        final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();
        sap.beginFrame(8);

        sap.addEntityCircle(0, 0.0f, 0.0f, 20.0f, true, 180.0f, 0.0f, 120.0f);
        sap.addEntityCircle(1, 290.0f, 0.0f, 15.0f, false, 0.0f, 0.0f, 0.0f);
        sap.addEntityCircle(2, Float.NaN, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f);
        sap.addEntityCircle(3, -15.0f, 0.0f, 10.0f, true, Float.POSITIVE_INFINITY, 0.0f, 50.0f);
        sap.addEntityCircle(4, 5.0f, 5.0f, -10.0f, false, 0.0f, 0.0f, 0.0f);

        sap.build();
        assertEquals(4, sap.entityCount());

        final IntArrayList out = new IntArrayList();
        sap.collectCandidatesAfter(0, out);
        assertEquals(3, out.size());
        assertTrue(out.contains(1), "偏心护盾覆盖的实体必须命中");
        assertTrue(out.contains(3), "护盾非有限时基础圆仍应生效");
        assertTrue(out.contains(4), "负半径规范为 0 后仍应命中");
        assertFalse(out.contains(2), "NaN 实体必须跳过");
    }

    @Test
    void beamSlabPruningMatchesBruteForceAndRejectsCornerFalsePositives() {
        final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();
        final Random rng = new Random(99112233L);
        final int n = 800;
        final float[] minX = new float[n];
        final float[] minY = new float[n];
        final float[] maxX = new float[n];
        final float[] maxY = new float[n];

        sap.beginFrame(n);
        for (int i = 0; i < n; i++) {
            final float cx = (rng.nextFloat() - 0.5f) * 10000.0f;
            final float cy = (rng.nextFloat() - 0.5f) * 10000.0f;
            final float rx = 10.0f + rng.nextFloat() * 180.0f;
            final float ry = 10.0f + rng.nextFloat() * 180.0f;
            minX[i] = cx - rx;
            minY[i] = cy - ry;
            maxX[i] = cx + rx;
            maxY[i] = cy + ry;
            sap.addEntityBounds(i, minX[i], minY[i], maxX[i], maxY[i]);
        }
        sap.build();

        final float[][] fixedBeams = {
                {-4000.0f, 0.0f, 4000.0f, 0.0f},
                {0.0f, -4000.0f, 0.0f, 4000.0f},
                {-4000.0f, -4000.0f, 4000.0f, 4000.0f},
                {4000.0f, -4000.0f, -4000.0f, 4000.0f},
                {123.0f, 456.0f, 123.0f, 456.0f},
                {100.0f, 100.0f, 110.0f, 100.0f},
        };
        final IntArrayList actual = new IntArrayList();
        for (final float[] beam : fixedBeams) {
            verifyBeamQuery(sap, minX, minY, maxX, maxY, n, beam[0], beam[1], beam[2], beam[3], 0.0f, actual);
            verifyBeamQuery(sap, minX, minY, maxX, maxY, n, beam[0], beam[1], beam[2], beam[3], 50.0f, actual);
        }

        for (int q = 0; q < 200; q++) {
            final float x0 = (rng.nextFloat() - 0.5f) * 12000.0f;
            final float y0 = (rng.nextFloat() - 0.5f) * 12000.0f;
            final float x1 = (rng.nextFloat() - 0.5f) * 12000.0f;
            final float y1 = (rng.nextFloat() - 0.5f) * 12000.0f;
            verifyBeamQuery(sap, minX, minY, maxX, maxY, n, x0, y0, x1, y1, 0.0f, actual);
        }

        sap.beginFrame(4);
        sap.addEntityBounds(0, 500.0f, 500.0f, 540.0f, 540.0f);
        sap.addEntityBounds(1, 0.0f, 950.0f, 50.0f, 1000.0f);
        sap.addEntityBounds(2, 950.0f, 0.0f, 1000.0f, 50.0f);
        sap.addEntityBounds(3, 40.0f, 0.0f, 60.0f, 10.0f);
        sap.build();

        sap.queryBeamCandidates(0.0f, 0.0f, 1000.0f, 1000.0f, 0.0f, actual);
        assertEquals(1, actual.size());
        assertEquals(0, actual.getInt(0));

        sap.queryBeamCandidates(0.0f, 0.0f, 10.0f, 0.0f, 50.0f, actual);
        assertEquals(1, actual.size());
        assertEquals(3, actual.getInt(0));

        sap.queryBeamCandidates(Float.NaN, 0.0f, 100.0f, 100.0f, 0.0f, actual);
        assertTrue(actual.isEmpty());
    }

    @Test
    void displacedOrNewlyShieldedEntityDiscoversNewCandidatesAfter() {
        final CollisionBroadPhaseSap sap = new CollisionBroadPhaseSap();
        sap.beginFrame(4);
        sap.addEntityCircle(0, 0.0f, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f);
        sap.addEntityCircle(1, 100.0f, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f);
        sap.addEntityCircle(2, 500.0f, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f);
        sap.addEntityCircle(3, 520.0f, 10.0f, 25.0f, false, 0.0f, 0.0f, 0.0f);
        sap.build();

        assertTrue(sap.isCircleWithinRecordedBounds(1, 100.0f, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f));
        assertFalse(sap.isCircleWithinRecordedBounds(1, 495.0f, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f));
        assertFalse(sap.isCircleWithinRecordedBounds(1, 100.0f, 0.0f, 20.0f, true, 100.0f, 0.0f, 100.0f));

        final IntArrayList out = new IntArrayList();
        sap.queryCircleCandidatesAfter(1, 495.0f, 0.0f, 20.0f, false, 0.0f, 0.0f, 0.0f, out);
        assertEquals(2, out.size());
        assertTrue(out.contains(2));
        assertTrue(out.contains(3));
        assertFalse(out.contains(0));
        assertFalse(out.contains(1));
    }

    private static void verifyRandomScenario(final CollisionBroadPhaseSap sap,
                                             final Random rng,
                                             final int n,
                                             final float spanX,
                                             final float spanY,
                                             final float minRadius,
                                             final float maxRadius,
                                             final boolean withRandomShields) {
        final float[] minX = new float[n];
        final float[] minY = new float[n];
        final float[] maxX = new float[n];
        final float[] maxY = new float[n];

        sap.beginFrame(n);
        for (int i = 0; i < n; i++) {
            final float cx = (rng.nextFloat() - 0.5f) * spanX;
            final float cy = (rng.nextFloat() - 0.5f) * spanY;
            final float r = minRadius + rng.nextFloat() * (maxRadius - minRadius);
            float loX = cx - r;
            float loY = cy - r;
            float hiX = cx + r;
            float hiY = cy + r;
            if (withRandomShields && rng.nextInt(4) == 0) {
                final float sx = cx + (rng.nextFloat() - 0.5f) * r;
                final float sy = cy + (rng.nextFloat() - 0.5f) * r;
                final float sr = r * (0.8f + rng.nextFloat() * 0.8f);
                sap.addEntityCircle(i, cx, cy, r, true, sx, sy, sr);
                loX = Math.min(loX, sx - sr);
                loY = Math.min(loY, sy - sr);
                hiX = Math.max(hiX, sx + sr);
                hiY = Math.max(hiY, sy + sr);
            } else {
                sap.addEntityCircle(i, cx, cy, r, false, 0.0f, 0.0f, 0.0f);
            }
            minX[i] = loX;
            minY[i] = loY;
            maxX[i] = hiX;
            maxY[i] = hiY;
        }
        sap.build();
        assertPairsMatchBruteForce(sap, minX, minY, maxX, maxY, n);
    }

    private static void verifyMixedScaleScenario(final CollisionBroadPhaseSap sap, final Random rng, final int n) {
        final float[] minX = new float[n];
        final float[] minY = new float[n];
        final float[] maxX = new float[n];
        final float[] maxY = new float[n];

        sap.beginFrame(n);
        for (int i = 0; i < n; i++) {
            final float cx = (rng.nextFloat() - 0.5f) * 12000.0f;
            final float cy = (rng.nextFloat() - 0.5f) * 12000.0f;
            final float r = (i % 20 == 0) ? (300.0f + rng.nextFloat() * 300.0f) : (5.0f + rng.nextFloat() * 15.0f);
            minX[i] = cx - r;
            minY[i] = cy - r;
            maxX[i] = cx + r;
            maxY[i] = cy + r;
            sap.addEntityBounds(i, minX[i], minY[i], maxX[i], maxY[i]);
        }
        sap.build();
        assertPairsMatchBruteForce(sap, minX, minY, maxX, maxY, n);
    }

    private static void assertPairsMatchBruteForce(final CollisionBroadPhaseSap sap,
                                                   final float[] minX,
                                                   final float[] minY,
                                                   final float[] maxX,
                                                   final float[] maxY,
                                                   final int n) {
        final LongOpenHashSet actualPairs = new LongOpenHashSet();
        for (int i = 0; i < n; i++) {
            for (int e = sap.firstCandidateEdge(i); e >= 0; e = sap.nextCandidateEdge(e)) {
                final int j = sap.candidateTarget(e);
                assertTrue(j > i, "候选对必须严格满足 i < j: i=" + i + ", j=" + j);
                final long key = (((long) i) << 32) | (j & 0xFFFFFFFFL);
                assertTrue(actualPairs.add(key), "候选对不得重复: (" + i + ", " + j + ")");
            }
        }

        int expectedCount = 0;
        for (int i = 0; i < n; i++) {
            final float ax0 = minX[i];
            final float ay0 = minY[i];
            final float ax1 = maxX[i];
            final float ay1 = maxY[i];
            for (int j = i + 1; j < n; j++) {
                if (ax0 <= maxX[j] && minX[j] <= ax1 && ay0 <= maxY[j] && minY[j] <= ay1) {
                    expectedCount++;
                    final long key = (((long) i) << 32) | (j & 0xFFFFFFFFL);
                    assertTrue(actualPairs.contains(key), "SAP 漏报重叠对: (" + i + ", " + j + ")");
                }
            }
        }
        assertEquals(expectedCount, actualPairs.size(), "SAP 输出对数与精确暴力对比不一致");
    }

    private static void verifyBeamQuery(final CollisionBroadPhaseSap sap,
                                        final float[] minX,
                                        final float[] minY,
                                        final float[] maxX,
                                        final float[] maxY,
                                        final int n,
                                        final float x0,
                                        final float y0,
                                        final float x1,
                                        final float y1,
                                        final float minReach,
                                        final IntArrayList actual) {
        sap.queryBeamCandidates(x0, y0, x1, y1, minReach, actual);
        final BitSet actualSet = new BitSet(n);
        for (int i = 0; i < actual.size(); i++) {
            final int idx = actual.getInt(i);
            assertFalse(actualSet.get(idx), "光束候选不得重复: " + idx);
            actualSet.set(idx);
        }

        float endX = x1;
        float endY = y1;
        if (minReach > 0.0f) {
            final float rdx = x1 - x0;
            final float rdy = y1 - y0;
            final float lenSq = rdx * rdx + rdy * rdy;
            if (lenSq > Float.MIN_VALUE && lenSq < minReach * minReach) {
                final float scale = minReach / (float) Math.sqrt(lenSq);
                endX = x0 + rdx * scale;
                endY = y0 + rdy * scale;
            }
        }

        for (int i = 0; i < n; i++) {
            if (segmentIntersectsAabbExact(x0, y0, endX, endY, minX[i], minY[i], maxX[i], maxY[i])) {
                assertTrue(actualSet.get(i), "光束查询漏报实体 " + i);
            }
        }
    }

    private static boolean segmentIntersectsAabbExact(final double x0, final double y0,
                                                      final double x1, final double y1,
                                                      final double minX, final double minY,
                                                      final double maxX, final double maxY) {
        double tMin = 0.0;
        double tMax = 1.0;
        final double dx = x1 - x0;
        if (dx == 0.0) {
            if (x0 < minX || x0 > maxX) {
                return false;
            }
        } else {
            double t0 = (minX - x0) / dx;
            double t1 = (maxX - x0) / dx;
            if (t0 > t1) {
                final double tmp = t0;
                t0 = t1;
                t1 = tmp;
            }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) {
                return false;
            }
        }

        final double dy = y1 - y0;
        if (dy == 0.0) {
            if (y0 < minY || y0 > maxY) {
                return false;
            }
        } else {
            double t0 = (minY - y0) / dy;
            double t1 = (maxY - y0) / dy;
            if (t0 > t1) {
                final double tmp = t0;
                t0 = t1;
                t1 = tmp;
            }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) {
                return false;
            }
        }
        return tMin <= tMax;
    }

}
