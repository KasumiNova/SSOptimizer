package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.ssoptimizer.bridge.draw.ContrailDraw;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailBatchEncodingTest.FakeGroup;
import github.kasuminova.ssoptimizer.common.render.contrail.ContrailBatchHelper.ContrailTaskSlot;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContrailBucketPlanTest {

    @Test
    void bucketsByBlendAndTextureIdentityAcrossLinearAndHashModes() {
        ContrailBucketPlan plan = new ContrailBucketPlan();
        Object[] textures = new Object[36];
        for (int i = 0; i < textures.length; i++) {
            textures[i] = new Object();
        }

        List<FakeGroup> allGroups = new ArrayList<>();
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < textures.length; i++) {
                boolean glow = (i & 1) == 1;
                FakeGroup group = createGroup(4 + (i % 5), new Color(100, 150, 200, 255), null);
                allGroups.add(group);
                plan.addGroup(glow, textures[i], group, group.segments.size());
            }
        }

        assertEquals(textures.length, plan.bucketCount());
        assertEquals(allGroups.size(), plan.totalGroups());

        int orderedCount = plan.buildOrderedBuckets();
        assertEquals(textures.length, orderedCount);

        boolean seenGlow = false;
        int totalVerifiedGroups = 0;
        for (int o = 0; o < orderedCount; o++) {
            ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
            if (bucket.glow) {
                seenGlow = true;
            } else {
                assertFalse(seenGlow, "non-glow buckets must precede glow buckets");
            }
            assertEquals(3, bucket.groupCount);
            totalVerifiedGroups += bucket.groupCount;
        }
        assertEquals(allGroups.size(), totalVerifiedGroups);

        plan.reset();
        assertEquals(0, plan.bucketCount());
        assertEquals(0, plan.totalGroups());
        assertEquals(0, plan.totalSegments());

        Object texA = new Object();
        FakeGroup g1 = createGroup(3, Color.WHITE, null);
        FakeGroup g2 = createGroup(5, Color.CYAN, null);
        plan.addGroup(true, texA, g1, 3);
        plan.addGroup(false, texA, g2, 5);
        assertEquals(2, plan.buildOrderedBuckets());
        assertFalse(plan.orderedBucket(0).glow);
        assertSame(g2, plan.orderedBucket(0).groups[0]);
        assertTrue(plan.orderedBucket(1).glow);
        assertSame(g1, plan.orderedBucket(1).groups[0]);
    }

    @Test
    void parallelSlicedRecordingMatchesSerialBitwisePerBucket() {
        Random random = new Random(0x2026_1225L);
        ContrailBucketPlan plan = new ContrailBucketPlan();
        Object[] textures = {new Object(), new Object(), new Object()};

        for (int g = 0; g < 64; g++) {
            boolean glow = (g % 3) == 0;
            Object tex = textures[g % textures.length];
            Color color = new Color(random.nextInt(), true);
            Vector2f tail = random.nextBoolean() ? new Vector2f(g * 3f, -g * 2f) : null;
            FakeGroup group = createGroup(10 + random.nextInt(15), color, tail);
            plan.addGroup(glow, tex, group, group.segments.size());
        }

        int orderedCount = plan.buildOrderedBuckets();
        int sliceTarget = ContrailBatchHelper.computeSliceSegmentTarget(plan.totalSegments(), 4);
        int taskCount = plan.buildParallelTasks(sliceTarget);
        assertTrue(taskCount > orderedCount, "large buckets should be split into multiple tasks");

        for (int o = 0; o < orderedCount; o++) {
            ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
            int startSlot = plan.bucketTaskStart(o);
            int slotCount = plan.bucketTaskCount(o);
            int cursor = 0;
            for (int t = 0; t < slotCount; t++) {
                int idx = startSlot + t;
                assertSame(bucket, plan.taskBuckets()[idx]);
                assertEquals(cursor, plan.taskGroupStarts()[idx]);
                assertTrue(plan.taskGroupEnds()[idx] > cursor);
                cursor = plan.taskGroupEnds()[idx];
            }
            assertEquals(bucket.groupCount, cursor);
        }

        float alphaScale = 0.75f;
        ContrailTaskSlot[] slots = new ContrailTaskSlot[taskCount];
        for (int i = 0; i < taskCount; i++) {
            slots[i] = new ContrailTaskSlot();
        }
        ContrailDraw.CurrentColor sharedColor = new ContrailDraw.CurrentColor();
        ContrailBucketPlan.Bucket[] taskBuckets = plan.taskBuckets();
        int[] taskStarts = plan.taskGroupStarts();
        int[] taskEnds = plan.taskGroupEnds();

        SharedFrameWorkers.get().executeRanges(taskCount, 1, (lo, hi) -> {
            for (int t = lo; t < hi; t++) {
                ContrailTaskSlot slot = slots[t];
                slot.discardAll();
                try (ContrailRecorder rec = new ContrailRecorder(alphaScale, sharedColor, slot::addBatch)) {
                    ContrailGroupAccessor[] bucketGroups = taskBuckets[t].groups;
                    for (int g = taskStarts[t]; g < taskEnds[t]; g++) {
                        rec.capture(bucketGroups[g], bucketGroups[g].ssoptimizer$getSegments());
                    }
                    rec.flush();
                }
            }
        });

        for (int o = 0; o < orderedCount; o++) {
            ContrailBucketPlan.Bucket bucket = plan.orderedBucket(o);
            List<ContrailBatch> serialDraws = new ArrayList<>();
            List<ContrailBatch> parallelDraws = new ArrayList<>();
            try (ContrailRecorder serial = new ContrailRecorder(alphaScale, serialDraws::add)) {
                for (int g = 0; g < bucket.groupCount; g++) {
                    serial.capture(bucket.groups[g], bucket.groups[g].ssoptimizer$getSegments());
                }
                serial.flush();

                ContrailBatchHelper.drainMergedBucketBatches(
                        slots, plan.bucketTaskStart(o), plan.bucketTaskCount(o), parallelDraws::add);

                assertEquals(serialDraws.size(), parallelDraws.size());
                for (int i = 0; i < serialDraws.size(); i++) {
                    assertArrayEquals(
                            copyBytes(serialDraws.get(i).expand()),
                            copyBytes(parallelDraws.get(i).expand()),
                            "bucket " + o + " batch " + i
                    );
                }
            } finally {
                serialDraws.forEach(ContrailBatch::discard);
                parallelDraws.forEach(ContrailBatch::discard);
            }
        }
        plan.reset();
    }

    private static FakeGroup createGroup(int segmentCount, Color color, Vector2f tail) {
        FakeGroup group = new FakeGroup(new ContrailSegmentStore(), color, 1.0f, tail);
        for (int i = 0; i < segmentCount; i++) {
            group.segments.add(ContrailBatchEncodingTest.segment(
                    i * 4.5f, i * 2.5f, 0.8f, 0.6f, 6.0f + i * 0.25f,
                    1.0f, Math.min(1.0f, i * 0.05f), 0.9f, i * 0.15f
            ));
        }
        return group;
    }

    private static byte[] copyBytes(ByteBuffer buf) {
        byte[] bytes = new byte[buf.remaining()];
        buf.duplicate().get(bytes);
        return bytes;
    }
}
