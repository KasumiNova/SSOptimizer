package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailSegmentAccessor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContrailBatchEncodingTest {

    private record Vertex(float x, float y, float u, float v, int r, int g, int b, int a) {
    }

    @Test
    void flatArrayExpandMatchesFormulaAcrossStoreRandomAccessAndLinkedList() {
        Random random = new Random(0x5EED_CAFE_1234L);
        float[] durations = {0.0f, -0.5f, 0.05f, 0.25f, 1.0f, 4.0f};

        for (int trial = 0; trial < 60; trial++) {
            float alphaScale = random.nextFloat() * 2.0f;
            List<ContrailBatch> storeDraws = new ArrayList<>();
            List<ContrailBatch> arrayDraws = new ArrayList<>();
            List<ContrailBatch> linkedDraws = new ArrayList<>();
            List<Vertex> expected = new ArrayList<>();

            try (ContrailRecorder storeRec = new ContrailRecorder(alphaScale, storeDraws::add);
                 ContrailRecorder arrayRec = new ContrailRecorder(alphaScale, arrayDraws::add);
                 ContrailRecorder linkedRec = new ContrailRecorder(alphaScale, linkedDraws::add)) {
                for (int g = 0; g < 6; g++) {
                    Color color = new Color(random.nextInt(), true);
                    float duration = durations[(trial + g) % durations.length];
                    Vector2f tail = random.nextBoolean()
                            ? new Vector2f(random.nextFloat() * 200f, random.nextFloat() * 200f)
                            : null;

                    FakeGroup storeGroup = new FakeGroup(new ContrailSegmentStore(), color, duration, tail);
                    FakeGroup arrayGroup = new FakeGroup(new ArrayList<>(), color, duration, tail);
                    FakeGroup linkedGroup = new FakeGroup(new LinkedList<>(), color, duration, tail);

                    int count = 1 + random.nextInt(32);
                    boolean groupHasValid = false;
                    FakeSegment lastValid = null;
                    List<Vertex> groupVertices = new ArrayList<>();

                    for (int i = 0; i < count; i++) {
                        FakeSegment seg;
                        if (random.nextInt(8) == 0) {
                            seg = new FakeSegment();
                        } else {
                            seg = segment(
                                    random.nextFloat() * 300f - 150f,
                                    random.nextFloat() * 300f - 150f,
                                    random.nextFloat() * 2f - 1f,
                                    random.nextFloat() * 2f - 1f,
                                    random.nextFloat() * 12f,
                                    duration,
                                    random.nextFloat() * 1.4f,
                                    random.nextFloat() * 1.4f,
                                    random.nextFloat() * 4f
                            );
                            float fadeWindow = duration <= 0.0f ? 0.5f : Math.min(0.5f, 0.05f / duration);
                            float brightness = seg.progress < fadeWindow
                                    ? seg.progress * 10.0f
                                    : (1.0f - seg.progress) / (1.0f - fadeWindow);
                            int alpha = Math.clamp((int) (color.getAlpha() * seg.alphaMult * (brightness * alphaScale)), 0, 255);
                            Vector2f pos = seg.position;
                            if (pos != null) {
                                groupVertices.add(expectedVertex(seg, color, pos, -0.5f, alpha));
                                groupVertices.add(expectedVertex(seg, color, pos, 0.5f, alpha));
                            }
                            groupHasValid = true;
                            lastValid = seg;
                        }
                        storeGroup.segments.add(seg);
                        arrayGroup.segments.add(seg);
                        linkedGroup.segments.add(seg);
                    }

                    if (groupHasValid) {
                        if (!expected.isEmpty()) {
                            expected.add(expected.getLast());
                            expected.add(groupVertices.getFirst());
                        }
                        expected.addAll(groupVertices);
                        if (tail != null && lastValid != null) {
                            expected.add(expectedVertex(lastValid, color, tail, -0.25f, 0));
                            expected.add(expectedVertex(lastValid, color, tail, 0.25f, 0));
                        }
                    }

                    storeRec.capture(storeGroup, storeGroup.segments);
                    arrayRec.capture(arrayGroup, arrayGroup.segments);
                    linkedRec.capture(linkedGroup, linkedGroup.segments);
                }

                storeRec.flush();
                arrayRec.flush();
                linkedRec.flush();

                if (expected.isEmpty()) {
                    assertEquals(0, storeDraws.size());
                    assertEquals(0, arrayDraws.size());
                    assertEquals(0, linkedDraws.size());
                    continue;
                }

                assertEquals(1, storeDraws.size());
                assertEquals(1, arrayDraws.size());
                assertEquals(1, linkedDraws.size());

                byte[] storeBytes = copyBytes(storeDraws.getFirst().expand());
                byte[] arrayBytes = copyBytes(arrayDraws.getFirst().expand());
                byte[] linkedBytes = copyBytes(linkedDraws.getFirst().expand());

                assertArrayEquals(storeBytes, arrayBytes, "trial " + trial + " array vs store");
                assertArrayEquals(storeBytes, linkedBytes, "trial " + trial + " linked vs store");

                ByteBuffer expanded = ByteBuffer.wrap(storeBytes).order(storeDraws.getFirst().expand().order());
                assertEquals(expected.size() * 20, expanded.remaining());
                for (int i = 0; i < expected.size(); i++) {
                    assertEquals(expected.get(i), vertex(expanded, i), "trial " + trial + " vertex " + i);
                }

                int offset = 40;
                ByteBuffer directPage = ByteBuffer.allocate(offset + storeBytes.length).order(ByteOrder.nativeOrder());
                int lastRgba = storeDraws.getFirst().expandInto(directPage, offset);
                assertEquals(0, directPage.position());
                byte[] directSlice = new byte[storeBytes.length];
                directPage.slice(offset, storeBytes.length).get(directSlice);
                assertArrayEquals(storeBytes, directSlice, "trial " + trial + " expandInto non-zero offset");
                Vertex lastExpected = expected.getLast();
                int expectedLastRgba = (lastExpected.r << 24) | (lastExpected.g << 16)
                        | (lastExpected.b << 8) | lastExpected.a;
                assertEquals(expectedLastRgba, lastRgba, "trial " + trial + " lastRgba");
            } finally {
                storeDraws.forEach(ContrailBatch::discard);
                arrayDraws.forEach(ContrailBatch::discard);
                linkedDraws.forEach(ContrailBatch::discard);
            }
        }
    }

    @Test
    void stripLimitSplitsSegmentsAndStandaloneTailWithoutDanglingConnectors() {
        int maxSegmentsPerBatch = 131_072;
        FakeSegment repeated = segment(10f, 20f, 1f, 0f, 4f, 1f, 0.5f, 1f, 0.25f);
        Vector2f tailPos = new Vector2f(50f, 60f);
        FakeGroup fullWithTail = new FakeGroup(new ArrayList<>(), new Color(255, 128, 64, 200), 1.0f, tailPos);
        List<Object> fullSegments = Collections.nCopies(maxSegmentsPerBatch, repeated);
        List<ContrailBatch> draws = new ArrayList<>();

        try (ContrailRecorder recorder = new ContrailRecorder(1.0f, draws::add)) {
            recorder.capture(fullWithTail, fullSegments);
            assertEquals(1, draws.size());
            assertEquals(maxSegmentsPerBatch * 2, draws.getFirst().vertexCount());

            recorder.flush();
            assertEquals(2, draws.size());
            ByteBuffer tailBuf = draws.get(1).expand();
            assertEquals(2 * 20, tailBuf.remaining());
            assertEquals(new Vertex(49f, 60f, 0.25f, 0.01f, 255, 128, 64, 0), vertex(tailBuf, 0));
            assertEquals(new Vertex(51f, 60f, 0.25f, 0.99f, 255, 128, 64, 0), vertex(tailBuf, 1));
        } finally {
            draws.forEach(ContrailBatch::discard);
        }

        List<ContrailBatch> nearFullDraws = new ArrayList<>();
        List<Object> almostFull = Collections.nCopies(maxSegmentsPerBatch - 1, repeated);
        FakeGroup first = new FakeGroup(new ArrayList<>(), new Color(255, 128, 64, 200), 1.0f, null);
        FakeGroup second = new FakeGroup(new ArrayList<>(), new Color(10, 20, 30, 255), 1.0f, null);
        second.segments.add(segment(100f, 10f, 0f, 1f, 2f, 1f, 0.5f, 1f, 0.75f));

        try (ContrailRecorder recorder = new ContrailRecorder(1.0f, nearFullDraws::add)) {
            recorder.capture(first, almostFull);
            assertEquals(0, nearFullDraws.size());

            recorder.capture(second, second.segments);
            assertEquals(1, nearFullDraws.size());
            assertEquals((maxSegmentsPerBatch - 1) * 2, nearFullDraws.getFirst().vertexCount());

            recorder.flush();
            assertEquals(2, nearFullDraws.size());
            ByteBuffer secondBuf = nearFullDraws.get(1).expand();
            assertEquals(2 * 20, secondBuf.remaining());
            assertEquals(new Vertex(100f, 9f, 0.75f, 0.01f, 10, 20, 30, 134), vertex(secondBuf, 0));
        } finally {
            nearFullDraws.forEach(ContrailBatch::discard);
        }
    }

    @Test
    void appendFromAndDrainMergedBucketBatchesMatchSerialAndRespectStripLimit() {
        Random random = new Random(0xABCD_EF01L);
        List<FakeGroup> groups = new ArrayList<>();
        for (int g = 0; g < 12; g++) {
            Color color = new Color(random.nextInt(), true);
            Vector2f tail = random.nextBoolean() ? new Vector2f(g * 10f, g * 5f) : null;
            FakeGroup group = new FakeGroup(new ContrailSegmentStore(), color, 0.5f + g * 0.2f, tail);
            for (int i = 0; i < 10; i++) {
                group.segments.add(segment(
                        g * 20f + i, g * 15f - i, 0.6f, 0.8f, 4f + i * 0.5f,
                        group.segmentDuration, i * 0.09f, 1.0f, i * 0.1f
                ));
            }
            groups.add(group);
        }

        List<ContrailBatch> serialDraws = new ArrayList<>();
        byte[] serialBytes;
        try (ContrailRecorder serial = new ContrailRecorder(0.85f, serialDraws::add)) {
            for (FakeGroup group : groups) {
                serial.capture(group, group.segments);
            }
            serial.flush();
            assertEquals(1, serialDraws.size());
            serialBytes = copyBytes(serialDraws.getFirst().expand());
        } finally {
            serialDraws.forEach(ContrailBatch::discard);
        }

        List<List<ContrailBatch>> slicedLists = new ArrayList<>(3);
        ContrailDraw.CurrentColor sharedColor = new ContrailDraw.CurrentColor();
        for (int s = 0; s < 3; s++) {
            List<ContrailBatch> list = new ArrayList<>();
            try (ContrailRecorder rec = new ContrailRecorder(0.85f, sharedColor, list::add)) {
                for (int g = s * 4; g < (s + 1) * 4; g++) {
                    rec.capture(groups.get(g), groups.get(g).segments);
                }
                rec.flush();
            }
            slicedLists.add(list);
        }

        List<ContrailBatch> mergedDraws = new ArrayList<>();
        try (ContrailBatchHelper.BucketBatchMerger merger = new ContrailBatchHelper.BucketBatchMerger()) {
            for (List<ContrailBatch> list : slicedLists) {
                for (ContrailBatch batch : list) {
                    merger.accept(batch, mergedDraws::add);
                }
            }
            merger.flush(mergedDraws::add);
            assertEquals(1, mergedDraws.size());
            assertArrayEquals(serialBytes, copyBytes(mergedDraws.getFirst().expand()));
        } finally {
            mergedDraws.forEach(ContrailBatch::discard);
        }

        FakeSegment repeated = segment(1f, 2f, 1f, 0f, 2f, 1f, 0.5f, 1f, 0.5f);
        FakeGroup large = new FakeGroup(new ArrayList<>(), Color.WHITE, 1.0f, null);
        List<Object> halfPlus = Collections.nCopies(70_000, repeated);
        List<ContrailBatch> overflowBatches = new ArrayList<>(2);
        for (int s = 0; s < 2; s++) {
            try (ContrailRecorder rec = new ContrailRecorder(1.0f, overflowBatches::add)) {
                rec.capture(large, halfPlus);
                rec.flush();
            }
        }
        List<Integer> vertexCounts = new ArrayList<>();
        try (ContrailBatchHelper.BucketBatchMerger merger = new ContrailBatchHelper.BucketBatchMerger()) {
            for (ContrailBatch batch : overflowBatches) {
                merger.accept(batch, ready -> {
                    try {
                        vertexCounts.add(ready.vertexCount());
                    } finally {
                        ready.discard();
                    }
                });
            }
            merger.flush(ready -> {
                try {
                    vertexCounts.add(ready.vertexCount());
                } finally {
                    ready.discard();
                }
            });
        }
        assertEquals(List.of(140_000, 140_000), vertexCounts);

        ContrailBatch.drainPoolForTest();
        List<ContrailBatch> failingBatches = new ArrayList<>(2);
        List<Object> nearLimit = Collections.nCopies(131_070, repeated);
        try (ContrailRecorder rec = new ContrailRecorder(1.0f, failingBatches::add)) {
            rec.capture(large, nearLimit);
            rec.flush();
        }
        try (ContrailRecorder rec = new ContrailRecorder(1.0f, failingBatches::add)) {
            rec.capture(groups.getFirst(), groups.getFirst().segments);
            rec.flush();
        }
        assertThrows(IllegalStateException.class, () -> {
            try (ContrailBatchHelper.BucketBatchMerger merger = new ContrailBatchHelper.BucketBatchMerger()) {
                for (ContrailBatch batch : failingBatches) {
                    merger.accept(batch, ready -> {
                        ready.discard();
                        throw new IllegalStateException("simulated failure");
                    });
                }
            }
        });
        assertTrue(ContrailBatch.pooledCount() >= 1);
    }

    @Test
    void lockFreePoolEnforcesBoundsAndDropsOversizedBatches() throws Exception {
        ContrailBatch.drainPoolForTest();

        ContrailBatch oversized = ContrailBatch.acquire(1.0f, new ContrailDraw.CurrentColor());
        int oversizedSegments = (ContrailBatch.MAX_POOLED_FLOATS / ContrailBatch.SEGMENT_FLOATS) + 32;
        oversized.prepareGroupFloats(oversizedSegments, false);
        assertTrue(oversized.floatCapacity() > ContrailBatch.MAX_POOLED_FLOATS);
        oversized.discard();
        assertEquals(0, ContrailBatch.pooledCount());

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    List<ContrailBatch> held = new ArrayList<>(24);
                    ContrailDraw.CurrentColor cc = new ContrailDraw.CurrentColor();
                    for (int round = 0; round < 150; round++) {
                        ContrailBatch batch = ContrailBatch.acquire(1.0f, cc);
                        float[] data = batch.prepareGroupFloats(2, false);
                        int fp = batch.floatUsed();
                        data[fp] = round;
                        data[fp + 1] = 1f;
                        data[fp + 2] = 1f;
                        data[fp + 3] = 0f;
                        data[fp + 4] = 4f;
                        data[fp + 5] = 0.5f;
                        data[fp + 6] = 0.5f;
                        data[fp + 7] = 1f;
                        batch.commitGroup(fp + ContrailBatch.SEGMENT_FLOATS, 1, false, 0xFFFFFFFF, 1.0f);
                        held.add(batch);
                        if (held.size() == 20) {
                            for (ContrailBatch item : held) {
                                item.discard();
                            }
                            held.clear();
                        }
                    }
                    for (ContrailBatch item : held) {
                        item.discard();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(ContrailBatch.pooledCount() <= ContrailBatch.POOL_CAPACITY);
    }

    private static Vertex vertex(ByteBuffer strip, int index) {
        int offset = index * 20;
        return new Vertex(
                strip.getFloat(offset),
                strip.getFloat(offset + 4),
                strip.getFloat(offset + 8),
                strip.getFloat(offset + 12),
                strip.get(offset + 16) & 255,
                strip.get(offset + 17) & 255,
                strip.get(offset + 18) & 255,
                strip.get(offset + 19) & 255
        );
    }

    private static Vertex expectedVertex(FakeSegment seg, Color color, Vector2f center, float widthScale, int alpha) {
        Vector2f perp = seg.perp;
        assertNotNull(perp);
        float w = seg.width * widthScale;
        return new Vertex(
                center.x + perp.x * w,
                center.y + perp.y * w,
                seg.textureOffset,
                widthScale < 0 ? 0.01f : 0.99f,
                color.getRed(),
                color.getGreen(),
                color.getBlue(),
                alpha
        );
    }

    private static byte[] copyBytes(ByteBuffer buf) {
        byte[] bytes = new byte[buf.remaining()];
        buf.duplicate().get(bytes);
        return bytes;
    }

    static FakeSegment segment(float posX, float posY, float nX, float nY,
                               float width, float maxAge, float progress,
                               float alphaMult, float textureOffset) {
        FakeSegment seg = new FakeSegment();
        seg.position = new Vector2f(posX, posY);
        seg.perp = new Vector2f(nX, nY);
        seg.width = width;
        seg.maxAge = maxAge;
        seg.progress = progress;
        seg.alphaMult = alphaMult;
        seg.age = maxAge * progress;
        seg.textureOffset = textureOffset;
        return seg;
    }

    static final class FakeGroup implements ContrailGroupAccessor, ContrailGroupBoundsBridge {

        final List<Object> segments;

        Color color;
        float segmentDuration;
        int   cachedArgb;

        @Nullable
        Vector2f tail;
        @Nullable
        Color    cachedColor;

        FakeGroup(List<Object> segments, Color color, float segmentDuration, @Nullable Vector2f tail) {
            this.segments = segments;
            this.color = color;
            this.segmentDuration = segmentDuration;
            this.tail = tail;
        }

        @Override
        public List<Object> ssoptimizer$getSegments() {
            return segments;
        }

        @Override
        public @Nullable TextureObject ssoptimizer$getTexture() {
            return null;
        }

        @Override
        public @Nullable Vector2f ssoptimizer$getTail() {
            return tail;
        }

        @Override
        public Color ssoptimizer$getColor() {
            return color;
        }

        @Override
        public EngineSlot.@Nullable BlendMode ssoptimizer$getBlendMode() {
            return null;
        }

        @Override
        public boolean ssoptimizer$getEnded() {
            return false;
        }

        @Override
        public ContrailEngine.@Nullable ContrailWidthMode ssoptimizer$getWidthMode() {
            return null;
        }

        @Override
        public float ssoptimizer$getWidthMultiplier() {
            return 0f;
        }

        @Override
        public float ssoptimizer$getSegmentDuration() {
            return segmentDuration;
        }

        @Override
        public float ssoptimizer$getWidth() {
            return 0f;
        }

        @Override
        public float ssoptimizer$getTotalLength() {
            return 0f;
        }

        @Override
        public void ssoptimizer$setTotalLength(float totalLength) {
        }

        @Override
        public Object ssoptimizer$getKey() {
            return this;
        }

        @Override
        public boolean ssoptimizer$removeExpiredSegment() {
            return false;
        }

        @Override
        public boolean ssoptimizer$isBoundsValid() {
            return false;
        }

        @Override
        public float ssoptimizer$getBoundsMinX() {
            return 0f;
        }

        @Override
        public float ssoptimizer$getBoundsMinY() {
            return 0f;
        }

        @Override
        public float ssoptimizer$getBoundsMaxX() {
            return 0f;
        }

        @Override
        public float ssoptimizer$getBoundsMaxY() {
            return 0f;
        }

        @Override
        public float ssoptimizer$getBoundsMaxHalfWidth() {
            return 0f;
        }

        @Override
        public void ssoptimizer$setBounds(float minX, float minY, float maxX, float maxY, float maxHalfWidth) {
        }

        @Override
        public void ssoptimizer$expandBounds(float x, float y, float halfWidth) {
        }

        @Override
        public void ssoptimizer$invalidateBounds() {
        }

        @Override
        public int ssoptimizer$packColorArgb(Color c) {
            if (c == cachedColor) {
                return cachedArgb;
            }
            cachedColor = c;
            cachedArgb = (c.getAlpha() << 24) | (c.getRed() << 16) | (c.getGreen() << 8) | c.getBlue();
            return cachedArgb;
        }

    }

    static final class FakeSegment implements ContrailSegmentAccessor {

        @Nullable
        Vector2f position;
        @Nullable
        Vector2f perp;

        Vector2f vel = new Vector2f();
        float    width;
        float    baseWidth;
        float    maxAge;
        float    progress;
        float    alphaMult;
        float    age;
        float    textureOffset;

        @Override
        public @Nullable Vector2f ssoptimizer$getPosition() {
            return position;
        }

        @Override
        public @Nullable Vector2f ssoptimizer$getPerp() {
            return perp;
        }

        @Override
        public Vector2f ssoptimizer$getVel() {
            return vel;
        }

        @Override
        public float ssoptimizer$getWidth() {
            return width;
        }

        @Override
        public void ssoptimizer$setWidth(float width) {
            this.width = width;
        }

        @Override
        public float ssoptimizer$getBaseWidth() {
            return baseWidth;
        }

        @Override
        public float ssoptimizer$getMaxAge() {
            return maxAge;
        }

        @Override
        public float ssoptimizer$getProgress() {
            return progress;
        }

        @Override
        public void ssoptimizer$setProgress(float progress) {
            this.progress = progress;
        }

        @Override
        public float ssoptimizer$getAlphaMult() {
            return alphaMult;
        }

        @Override
        public void ssoptimizer$setAlphaMult(float alphaMult) {
            this.alphaMult = alphaMult;
        }

        @Override
        public float ssoptimizer$getLength() {
            return 0f;
        }

        @Override
        public void ssoptimizer$setLength(float length) {
        }

        @Override
        public float ssoptimizer$getAge() {
            return age;
        }

        @Override
        public void ssoptimizer$setAge(float age) {
            this.age = age;
        }

        @Override
        public float ssoptimizer$getTextureOffset() {
            return textureOffset;
        }

    }

}
