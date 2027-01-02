package github.kasuminova.ssoptimizer.common.render.contrail;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailSegmentAccessor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContrailBoundsCullTest {

    @Test
    void isBoundsOutsideViewportRespectsHalfWidthAndPadding() {
        float viewMinX = 0.0f;
        float viewMinY = 0.0f;
        float viewMaxX = 1000.0f;
        float viewMaxY = 800.0f;
        float pad = ContrailBatchHelper.CULL_PADDING;

        // 完全在视口内。
        assertFalse(ContrailBatchHelper.isBoundsOutsideViewport(
                100f, 100f, 200f, 200f, 10f, viewMinX, viewMinY, viewMaxX, viewMaxY));

        // 坐标在视口外，但加上 halfWidth + CULL_PADDING 后正好接触边界，不可剔除。
        assertFalse(ContrailBatchHelper.isBoundsOutsideViewport(
                -200f, 100f, -(pad + 10.0f), 200f, 10.0f, viewMinX, viewMinY, viewMaxX, viewMaxY));

        // 超出边界 0.5 像素，可剔除。
        assertTrue(ContrailBatchHelper.isBoundsOutsideViewport(
                -200f, 100f, -(pad + 10.5f), 200f, 10.0f, viewMinX, viewMinY, viewMaxX, viewMaxY));

        // 右/上/下三个方向边界验证。
        assertTrue(ContrailBatchHelper.isBoundsOutsideViewport(
                viewMaxX + pad + 12.1f, 100f, viewMaxX + 500f, 200f, 12.0f, viewMinX, viewMinY, viewMaxX, viewMaxY));
        assertTrue(ContrailBatchHelper.isBoundsOutsideViewport(
                100f, viewMaxY + pad + 5.1f, 200f, viewMaxY + 200f, 5.0f, viewMinX, viewMinY, viewMaxX, viewMaxY));
        assertTrue(ContrailBatchHelper.isBoundsOutsideViewport(
                100f, -500f, 200f, -(pad + 5.1f), 5.0f, viewMinX, viewMinY, viewMaxX, viewMaxY));
    }

    @Test
    void advanceGroupComputesExactBoundsIncludingTailAndInvalidatesOnNan() {
        BoundedFakeGroup group = new BoundedFakeGroup(new ContrailSegmentStore());
        group.key = "g1";
        group.widthMode = ContrailEngine.ContrailWidthMode.CONSTANT;
        group.tail = new Vector2f(300f, -40f);
        group.segments.add(segment(10f, 20f, 0f, 0f, 16f, 2.0f, 0.2f, 10f));
        group.segments.add(segment(-50f, 90f, 0f, 0f, 24f, 2.0f, 0.2f, 15f));

        ContrailAdvanceHelper.advanceGroup(group, 0.1f, new ArrayList<>());

        assertTrue(group.boundsValid);
        assertEquals(-50f, group.minX);
        assertEquals(-40f, group.minY);
        assertEquals(300f, group.maxX);
        assertEquals(90f, group.maxY);
        assertEquals(12f, group.maxHalfWidth);

        // 模拟 addSegment 增量扩张。
        group.ssoptimizer$expandBounds(420f, -80f, 18f);
        assertEquals(-50f, group.minX);
        assertEquals(-80f, group.minY);
        assertEquals(420f, group.maxX);
        assertEquals(90f, group.maxY);
        assertEquals(18f, group.maxHalfWidth);

        // NaN 坐标必须使包围盒失效，防止视口剔除误裁。
        group.ssoptimizer$expandBounds(Float.NaN, 0f, 10f);
        assertFalse(group.boundsValid);

        BoundedFakeGroup nanGroup = new BoundedFakeGroup(new ContrailSegmentStore());
        nanGroup.key = "nan";
        nanGroup.widthMode = ContrailEngine.ContrailWidthMode.WIDEN;
        nanGroup.widthMultiplier = 1f;
        nanGroup.segments.add(segment(10f, 10f, 1f, 1f, 8f, 0.0f, 0.0f, 5f));
        ContrailAdvanceHelper.advanceGroup(nanGroup, 0.1f, new ArrayList<>());
        assertFalse(nanGroup.boundsValid);
    }

    @Test
    void batchHeadRemovalMatchesLinkedListReferenceBitwise() {
        Random random = new Random(0x1357_9BDF_2468_ACE0L);
        for (int trial = 0; trial < 300; trial++) {
            BoundedFakeGroup storeGroup = new BoundedFakeGroup(new ContrailSegmentStore());
            BoundedFakeGroup linkedGroup = new BoundedFakeGroup(new LinkedList<>());
            storeGroup.key = "k";
            linkedGroup.key = "k";
            storeGroup.totalLength = 100.0f;
            linkedGroup.totalLength = 100.0f;

            int count = random.nextInt(12);
            for (int i = 0; i < count; i++) {
                float maxAge = 0.5f + random.nextFloat() * 2.0f;
                float u = i < count / 2 && random.nextBoolean()
                        ? maxAge
                        : random.nextFloat() * (maxAge * 1.4f);
                float len = random.nextFloat() * 20.0f;
                storeGroup.segments.add(segment(i * 5f, i * 3f, 0f, 0f, 10f, maxAge, u, len));
                linkedGroup.segments.add(segment(i * 5f, i * 3f, 0f, 0f, 10f, maxAge, u, len));
            }

            ContrailAdvanceHelper.advanceGroup(storeGroup, 0.25f, new ArrayList<>());
            ContrailAdvanceHelper.advanceGroup(linkedGroup, 0.25f, new ArrayList<>());

            assertEquals(linkedGroup.segments.size(), storeGroup.segments.size(), "trial " + trial);
            assertEquals(
                    Float.floatToRawIntBits(linkedGroup.totalLength),
                    Float.floatToRawIntBits(storeGroup.totalLength),
                    "trial " + trial + " totalLength");
            for (int i = 0; i < linkedGroup.segments.size(); i++) {
                FakeSeg a = (FakeSeg) linkedGroup.segments.get(i);
                FakeSeg b = (FakeSeg) storeGroup.segments.get(i);
                assertEquals(Float.floatToRawIntBits(a.length), Float.floatToRawIntBits(b.length));
                assertEquals(Float.floatToRawIntBits(a.alphaMult), Float.floatToRawIntBits(b.alphaMult));
                assertEquals(Float.floatToRawIntBits(a.u), Float.floatToRawIntBits(b.u));
            }
        }
    }

    @Test
    void parallelAdvanceMatchesSerialBitwise() {
        Random random = new Random(0xBEEF_1234L);
        Map<Object, BoundedFakeGroup> serialMap = new HashMap<>();
        Map<Object, BoundedFakeGroup> parallelMap = new HashMap<>();
        for (int g = 0; g < 160; g++) {
            BoundedFakeGroup sGroup = new BoundedFakeGroup(new ContrailSegmentStore());
            BoundedFakeGroup pGroup = new BoundedFakeGroup(new ContrailSegmentStore());
            sGroup.key = g;
            pGroup.key = g;
            sGroup.ended = random.nextBoolean();
            pGroup.ended = sGroup.ended;
            sGroup.widthMode = ContrailEngine.ContrailWidthMode.WIDEN;
            pGroup.widthMode = sGroup.widthMode;
            sGroup.widthMultiplier = 1.5f;
            pGroup.widthMultiplier = 1.5f;
            int segCount = random.nextInt(8);
            for (int i = 0; i < segCount; i++) {
                float px = random.nextFloat() * 500f - 250f;
                float py = random.nextFloat() * 500f - 250f;
                float vx = random.nextFloat() * 4f - 2f;
                float vy = random.nextFloat() * 4f - 2f;
                float maxAge = 0.4f + random.nextFloat() * 2f;
                float u = random.nextFloat() * maxAge * 1.2f;
                float len = random.nextFloat() * 10f;
                sGroup.segments.add(segment(px, py, vx, vy, 8f, maxAge, u, len));
                pGroup.segments.add(segment(px, py, vx, vy, 8f, maxAge, u, len));
            }
            serialMap.put(g, sGroup);
            parallelMap.put(g, pGroup);
        }

        ContrailAdvanceHelper.advanceSerial(serialMap, 0.15f);
        ContrailAdvanceHelper.advanceParallel(parallelMap, 0.15f, SharedFrameWorkers.get());

        assertEquals(serialMap.keySet(), parallelMap.keySet());
        for (Object key : serialMap.keySet()) {
            BoundedFakeGroup sg = serialMap.get(key);
            BoundedFakeGroup pg = parallelMap.get(key);
            assertNotNull(sg);
            assertNotNull(pg);
            assertEquals(sg.segments.size(), pg.segments.size());
            assertEquals(sg.boundsValid, pg.boundsValid);
            if (sg.boundsValid) {
                assertEquals(Float.floatToRawIntBits(sg.minX), Float.floatToRawIntBits(pg.minX));
                assertEquals(Float.floatToRawIntBits(sg.minY), Float.floatToRawIntBits(pg.minY));
                assertEquals(Float.floatToRawIntBits(sg.maxX), Float.floatToRawIntBits(pg.maxX));
                assertEquals(Float.floatToRawIntBits(sg.maxY), Float.floatToRawIntBits(pg.maxY));
                assertEquals(Float.floatToRawIntBits(sg.maxHalfWidth), Float.floatToRawIntBits(pg.maxHalfWidth));
            }
            for (int i = 0; i < sg.segments.size(); i++) {
                FakeSeg a = (FakeSeg) sg.segments.get(i);
                FakeSeg b = (FakeSeg) pg.segments.get(i);
                assertEquals(Float.floatToRawIntBits(a.position.x), Float.floatToRawIntBits(b.position.x));
                assertEquals(Float.floatToRawIntBits(a.position.y), Float.floatToRawIntBits(b.position.y));
                assertEquals(Float.floatToRawIntBits(a.width), Float.floatToRawIntBits(b.width));
                assertEquals(Float.floatToRawIntBits(a.u), Float.floatToRawIntBits(b.u));
            }
        }
    }

    private static FakeSeg segment(float x, float y, float vx, float vy,
                                   float width, float maxAge, float u, float length) {
        FakeSeg seg = new FakeSeg();
        seg.position = new Vector2f(x, y);
        seg.vel = new Vector2f(vx, vy);
        seg.width = width;
        seg.baseWidth = width;
        seg.maxAge = maxAge;
        seg.u = u;
        seg.length = length;
        seg.alphaMult = 1.0f;
        return seg;
    }

    private static final class BoundedFakeGroup implements ContrailGroupAccessor, ContrailGroupBoundsBridge {

        final List<Object> segments;

        ContrailEngine.@Nullable ContrailWidthMode widthMode;

        Object key = new Object();

        @Nullable
        Vector2f tail;

        boolean ended;
        float   widthMultiplier;
        float   width;
        float   totalLength;

        float   minX;
        float   minY;
        float   maxX;
        float   maxY;
        float   maxHalfWidth;
        boolean boundsValid;

        BoundedFakeGroup(List<Object> segments) {
            this.segments = segments;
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
            return Color.WHITE;
        }

        @Override
        public EngineSlot.@Nullable BlendMode ssoptimizer$getBlendMode() {
            return null;
        }

        @Override
        public boolean ssoptimizer$getEnded() {
            return ended;
        }

        @Override
        public ContrailEngine.@Nullable ContrailWidthMode ssoptimizer$getWidthMode() {
            return widthMode;
        }

        @Override
        public float ssoptimizer$getWidthMultiplier() {
            return widthMultiplier;
        }

        @Override
        public float ssoptimizer$getSegmentDuration() {
            return 1.0f;
        }

        @Override
        public float ssoptimizer$getWidth() {
            return width;
        }

        @Override
        public float ssoptimizer$getTotalLength() {
            return totalLength;
        }

        @Override
        public void ssoptimizer$setTotalLength(float totalLength) {
            this.totalLength = totalLength;
        }

        @Override
        public Object ssoptimizer$getKey() {
            return key;
        }

        @Override
        public boolean ssoptimizer$removeExpiredSegment() {
            FakeSeg s0 = (FakeSeg) segments.get(0);
            FakeSeg s1 = (FakeSeg) segments.get(1);
            if (s0.u >= s0.maxAge && s1.u >= s1.maxAge) {
                segments.remove(0);
                totalLength -= s1.length;
                s1.length = 0.0f;
                return true;
            }
            s0.alphaMult = 0.0f;
            return false;
        }

        @Override
        public boolean ssoptimizer$isBoundsValid() {
            return boundsValid;
        }

        @Override
        public float ssoptimizer$getBoundsMinX() {
            return minX;
        }

        @Override
        public float ssoptimizer$getBoundsMinY() {
            return minY;
        }

        @Override
        public float ssoptimizer$getBoundsMaxX() {
            return maxX;
        }

        @Override
        public float ssoptimizer$getBoundsMaxY() {
            return maxY;
        }

        @Override
        public float ssoptimizer$getBoundsMaxHalfWidth() {
            return maxHalfWidth;
        }

        @Override
        public void ssoptimizer$setBounds(float minX, float minY, float maxX, float maxY, float maxHalfWidth) {
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxHalfWidth = maxHalfWidth;
            this.boundsValid = true;
        }

        @Override
        public void ssoptimizer$expandBounds(float x, float y, float halfWidth) {
            if (!boundsValid) {
                return;
            }
            if (Float.isNaN(x) || Float.isNaN(y) || Float.isNaN(halfWidth)) {
                boundsValid = false;
                return;
            }
            if (x < minX) {
                minX = x;
            } else if (x > maxX) {
                maxX = x;
            }
            if (y < minY) {
                minY = y;
            } else if (y > maxY) {
                maxY = y;
            }
            if (halfWidth > maxHalfWidth) {
                maxHalfWidth = halfWidth;
            }
        }

        @Override
        public void ssoptimizer$invalidateBounds() {
            this.boundsValid = false;
        }

    }

    private static final class FakeSeg implements ContrailSegmentAccessor {

        Vector2f position = new Vector2f();
        Vector2f vel      = new Vector2f();
        float    width;
        float    baseWidth;
        float    maxAge;
        float    progress;
        float    alphaMult;
        float    u;
        float    length;

        @Override
        public Vector2f ssoptimizer$getPosition() {
            return position;
        }

        @Override
        public @Nullable Vector2f ssoptimizer$getPerp() {
            return null;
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
            return length;
        }

        @Override
        public void ssoptimizer$setLength(float length) {
            this.length = length;
        }

        @Override
        public float ssoptimizer$getAge() {
            return u;
        }

        @Override
        public void ssoptimizer$setAge(float age) {
            this.u = age;
        }

        @Override
        public float ssoptimizer$getTextureOffset() {
            return 0f;
        }

    }

}
