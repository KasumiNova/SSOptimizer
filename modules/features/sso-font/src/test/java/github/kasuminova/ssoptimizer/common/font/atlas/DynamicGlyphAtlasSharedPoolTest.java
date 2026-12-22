package github.kasuminova.ssoptimizer.common.font.atlas;

import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.common.font.NativeGlyphBitmap;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import github.kasuminova.ssoptimizer.common.render.queue.RenderQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicGlyphAtlasSharedPoolTest {

    private static final String FACE_A = "graphics/fonts/insignia15LTaa.fnt";
    private static final String FACE_B = "graphics/fonts/orbitron20aa.fnt";

    private RecordingQueue queue;

    @BeforeEach
    void setUp() {
        queue = new RecordingQueue();
        GL11.install(queue);
    }

    @AfterEach
    void tearDown() {
        GL11.uninstall();
    }

    private static NativeGlyphBitmap bitmap(final int w, final int h, final int alphaByte) {
        final int[] pixels = new int[w * h];
        Arrays.fill(pixels, (alphaByte & 0xFF) << 24 | 0x00FFFFFF);
        return new NativeGlyphBitmap(w, h, pixels, 1, 2, w + 1);
    }

    private static GlyphRasterizer rasterizer(final int w, final int h, final int alphaByte) {
        return (cp, baseline, stroke) -> bitmap(w, h, alphaByte);
    }

    @Test
    void paddingWritesOnePixelZeroBorderAndPointsUvToInnerGlyph() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(32, 4);
        final int[] pixels = {
                0x11000000, 0x22000000,
                0x33000000, 0x44000000
        };
        final GlyphSlot slot = atlas.request(FACE_A, 1000, 0, 'A', 10,
                (cp, bl, stroke) -> new NativeGlyphBitmap(2, 2, pixels, 0, 0, 3));

        assertNotNull(slot);
        assertEquals(1, slot.x());
        assertEquals(1, slot.y());
        assertEquals(1f / 32f, slot.texX(), 1e-6f);
        assertEquals(1f / 32f, slot.texY(), 1e-6f);
        assertEquals(2f / 32f, slot.texWidth(), 1e-6f);
        assertEquals(2f / 32f, slot.texHeight(), 1e-6f);

        final byte[] staging = slot.page().stagingSnapshot();
        for (int gx = 0; gx < 4; gx++) {
            assertEquals(0, staging[gx], "底边 padding 必须为 0");
            assertEquals(0, staging[3 * 32 + gx], "顶边 padding 必须为 0");
        }
        assertEquals(0, staging[32]);
        assertEquals(0x33, staging[32 + 1]);
        assertEquals(0x44, staging[32 + 2]);
        assertEquals(0, staging[32 + 3]);

        assertEquals(0, staging[2 * 32]);
        assertEquals(0x11, staging[2 * 32 + 1]);
        assertEquals(0x22, staging[2 * 32 + 2]);
        assertEquals(0, staging[2 * 32 + 3]);
    }

    @Test
    void shelfBucketingSharesPageAcrossGroupsAndBucketsByHeight() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 4);

        final GlyphSlot fill = atlas.request(FACE_A, 1000, 0, 'A', 12, rasterizer(10, 12, 0xFF));
        final GlyphSlot stroke = atlas.request(FACE_A, 1000, 1000, 'A', 12, rasterizer(12, 14, 0xFF));
        final GlyphSlot otherFace = atlas.request(FACE_B, 1500, 0, 'B', 18, rasterizer(14, 30, 0xFF));

        assertSame(fill.page(), stroke.page(), "同字体填充与描边应共用同页纹理");
        assertSame(fill.page(), otherFace.page(), "跨字体不同档位应共享同一页池");
        assertEquals(1, atlas.pageCount());
        assertEquals(3, atlas.groupCount());
        assertEquals(fill.y(), stroke.y(), "高度相近的描边与填充应装入同一高度档位 shelf");
        assertTrue(otherFace.y() > fill.y(), "显著更高的字形应分配到新的 shelf 行");
    }

    @Test
    void ensureTextureSkipsFullPageUploadAndContextRecreateUploadsUsedHeightOnly() {
        final GlyphAtlasPage page = new GlyphAtlasPage(64);
        final int[] cell = page.allocateCell(4, 6);
        assertNotNull(cell);
        page.writeBitmap(cell[0], cell[1], bitmap(4, 6, 0xCC));

        final List<int[]> beforeFlush = page.pendingDirtyRectsSnapshot();
        assertEquals(1, beforeFlush.size());
        assertArrayEquals(new int[]{0, 0, 6, 8}, beforeFlush.getFirst(),
                "首次创建纹理不得标脏整页 64x64，只保留实际字形包络矩形");

        page.flushDirty();
        assertTrue(page.pendingDirtyRectsSnapshot().isEmpty());

        page.onContextRecreated();
        final List<int[]> afterRecreate = page.pendingDirtyRectsSnapshot();
        assertEquals(1, afterRecreate.size());
        assertArrayEquals(new int[]{0, 0, 64, 8}, afterRecreate.getFirst(),
                "上下文重建仅应标脏已使用高度 [0, 0, size, usedHeight]");
    }

    @Test
    void mergeDirtyRectsCoalescesSameShelfNeighborsWithoutMergingDistantRows() {
        final List<int[]> input = List.of(
                new int[]{0, 0, 12, 16},
                new int[]{12, 0, 14, 16},
                new int[]{26, 0, 10, 16},
                new int[]{0, 512, 12, 16}
        );

        final List<int[]> merged = GlyphAtlasPage.mergeDirtyRects(input);

        assertEquals(2, merged.size());
        assertArrayEquals(new int[]{0, 0, 36, 16}, merged.get(0));
        assertArrayEquals(new int[]{0, 512, 12, 16}, merged.get(1));
    }

    @Test
    void pagePoolEvictsLeastRecentlyUsedPageAndIncrementsGeneration() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(12, 2);

        final GlyphSlot s0 = atlas.request(FACE_A, 1000, 0, 'A', 10, rasterizer(4, 4, 0xFF));
        final GlyphSlot s1 = atlas.request(FACE_A, 1000, 0, 'B', 10, rasterizer(4, 4, 0xFF));
        final GlyphSlot s2 = atlas.request(FACE_A, 1000, 0, 'C', 10, rasterizer(4, 4, 0xFF));
        final GlyphSlot s3 = atlas.request(FACE_A, 1000, 0, 'D', 10, rasterizer(4, 4, 0xFF));
        assertEquals(1, atlas.pageCount(), "4 个 6x6 cell 恰好填满 12x12 第 1 页");
        assertSame(s0.page(), s3.page());

        final GlyphSlot page2Slot = atlas.request(FACE_B, 1000, 0, 'E', 10, rasterizer(4, 4, 0xFF));
        assertEquals(2, atlas.pageCount());
        assertNotSame(s0.page(), page2Slot.page());
        final int genBeforeEvict = atlas.textureGeneration();

        assertSame(s0, atlas.request(FACE_A, 1000, 0, 'A', 10, rasterizer(4, 4, 0xFF)));
        atlas.request(FACE_B, 1000, 0, 'F', 10, rasterizer(4, 4, 0xFF));
        atlas.request(FACE_B, 1000, 0, 'G', 10, rasterizer(4, 4, 0xFF));
        atlas.request(FACE_B, 1000, 0, 'H', 10, rasterizer(4, 4, 0xFF));
        assertSame(s1, atlas.request(FACE_A, 1000, 0, 'B', 10, rasterizer(4, 4, 0xFF)));

        final GlyphSlot afterEvict = atlas.request(FACE_A, 1500, 0, 'Z', 10, rasterizer(4, 4, 0xFF));
        assertNotNull(afterEvict);
        assertEquals(2, atlas.pageCount());
        assertEquals(genBeforeEvict + 1, atlas.textureGeneration(), "淘汰整页必须递增全局代数");
        assertEquals(4, atlas.slotCount(FACE_A, 1000, 0), "最近命中的第 1 页槽位应保留");
        assertEquals(0, atlas.slotCount(FACE_B, 1000, 0), "最久未用的第 2 页槽位应被清空");
        assertEquals(1, atlas.slotCount(FACE_A, 1500, 0));
    }

    @Test
    void dirtyFlagShortCircuitsCleanFlushAndPreservesWarmupDirtyRects() throws Exception {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 4);
        atlas.flushDirty();
        assertEquals(0, queue.submitted.size());

        final GlyphSlot[] warmed = new GlyphSlot[1];
        final Thread worker = new Thread(() ->
                warmed[0] = atlas.request(FACE_A, 1000, 0, 'W', 12, rasterizer(6, 6, 0xEE)));
        worker.start();
        worker.join();

        assertNotNull(warmed[0]);
        assertEquals(0, warmed[0].textureId(), "非主线程写入不得分配纹理");
        assertEquals(0, queue.allocateCalls.get());

        final GlyphSlot mainHit = atlas.request(FACE_A, 1000, 0, 'W', 12, rasterizer(6, 6, 0xEE));
        assertSame(warmed[0], mainHit);
        assertNotEquals(0, mainHit.textureId());
        assertEquals(1, queue.allocateCalls.get());

        atlas.flushDirty();
        assertEquals(1, queue.submitted.size(), "主线程补建纹理后应上传预热期保留的脏矩形");

        atlas.flushDirty();
        assertEquals(1, queue.submitted.size(), "无脏页时二次 flush 应 O(1) 短路返回");
    }

    private static final class RecordingQueue implements RenderQueue {
        final List<GlCommand> submitted = new ArrayList<>();
        final AtomicInteger nextTextureId = new AtomicInteger(100);
        final AtomicInteger allocateCalls = new AtomicInteger();
        private final RenderFrame frame = new RenderFrame();

        @Override
        public RenderFrame currentFrame() {
            return frame;
        }

        @Override
        public void submit(final GlCommand command) {
            submitted.add(command);
            frame.add(command);
        }

        @Override
        public void swapFrames() {
        }

        @Override
        public void swapFramesAndSync() {
        }

        @Override
        public <T> T get(final Callable<T> getter) {
            throw new UnsupportedOperationException();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getUncounted(final Callable<T> getter) {
            allocateCalls.incrementAndGet();
            return (T) Integer.valueOf(nextTextureId.getAndIncrement());
        }

        @Override
        public void wait(final Runnable task) {
        }

        @Override
        public boolean isRenderThread() {
            return false;
        }
    }
}
