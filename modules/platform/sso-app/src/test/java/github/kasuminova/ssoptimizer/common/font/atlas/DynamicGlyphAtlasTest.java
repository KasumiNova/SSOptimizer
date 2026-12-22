package github.kasuminova.ssoptimizer.common.font.atlas;

import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.common.font.NativeGlyphBitmap;
import github.kasuminova.ssoptimizer.common.font.StubRenderQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DynamicGlyphAtlasTest {

    private static final String FACE = "graphics/fonts/insignia15LTaa.fnt";

    private StubRenderQueue queue;

    @BeforeEach
    void setUp() {
        queue = new StubRenderQueue();
        GL11.install(queue);
    }

    @AfterEach
    void tearDown() {
        GL11.uninstall();
    }

    private static GlyphRasterizer solid4x4() {
        return solid4x4(new AtomicInteger());
    }

    private static GlyphRasterizer solid4x4(final AtomicInteger callCount) {
        return (codePoint, baseline, strokeWidthPx) -> {
            callCount.incrementAndGet();
            final int[] pixels = new int[16];
            Arrays.fill(pixels, 0xFFFFFFFF);
            return new NativeGlyphBitmap(4, 4, pixels, 0, 0, 0);
        };
    }

    @Test
    void shelfAllocationAdvancesWithOnePixelBorderPadding() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final GlyphSlot first = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        final GlyphSlot second = atlas.request(FACE, 1000, 0, 0x4E01, 13, solid4x4());

        assertEquals(1, first.x());
        assertEquals(1, first.y());
        assertEquals(7, second.x(), "每个 4x4 字形带四周 1px 透明边界共占 6x6");
        assertEquals(1, second.y());
        assertEquals(7f / 64f, second.texX(), 1e-6f);
        assertEquals(4f / 64f, second.texWidth(), 1e-6f);
        assertSame(first.page(), second.page());
    }

    @Test
    void rowFullStartsNewShelf() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(18, 16);
        final GlyphSlot[] slots = new GlyphSlot[4];
        for (int i = 0; i < 4; i++) {
            slots[i] = atlas.request(FACE, 1000, 0, 0x4E00 + i, 13, solid4x4());
        }
        assertEquals(13, slots[2].x());
        assertEquals(1, slots[2].y());
        assertEquals(1, slots[3].x());
        assertEquals(7, slots[3].y(), "行满换 shelf，shelf 间带 1px 透明边界");
        assertEquals(1, atlas.pageCount());
    }

    @Test
    void pageFullOpensNewPage() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(12, 16);
        final GlyphSlot first = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        for (int i = 1; i < 4; i++) {
            assertSame(first.page(), atlas.request(FACE, 1000, 0, 0x4E00 + i, 13, solid4x4()).page(),
                    "前 4 个 6x6 槽位同页");
        }
        final GlyphSlot fifth = atlas.request(FACE, 1000, 0, 0x4E04, 13, solid4x4());

        assertEquals(2, atlas.pageCount(), "页满开新页");
        assertNotSame(first.page(), fifth.page());
        assertEquals(1, fifth.x());
        assertEquals(1, fifth.y(), "新页从 (1,1) 内部像素开始分配");
    }

    @Test
    void cacheHitSkipsRasterizationAndReturnsSameSlot() {
        final AtomicInteger calls = new AtomicInteger();
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final GlyphSlot first = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4(calls));
        final GlyphSlot second = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4(calls));

        assertEquals(1, calls.get(), "命中不重复栅格化");
        assertSame(first, second);
    }

    @Test
    void rasterizeFailureReturnsNullAndIsNotCached() {
        final AtomicInteger calls = new AtomicInteger();
        final GlyphRasterizer failing = (codePoint, baseline, strokeWidthPx) -> {
            calls.incrementAndGet();
            return null;
        };
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);

        assertNull(atlas.request(FACE, 1000, 0, 0x4E00, 13, failing));
        assertNull(atlas.request(FACE, 1000, 0, 0x4E00, 13, failing));
        assertEquals(2, calls.get(), "失败不留缓存，下次重试栅格化");
    }

    @Test
    void differentBucketsAreDistinctSlots() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final GlyphSlot fill = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        final GlyphSlot stroked = atlas.request(FACE, 1000, 500, 0x4E00, 13, solid4x4());
        final GlyphSlot otherSize = atlas.request(FACE, 2000, 0, 0x4E00, 26, solid4x4());

        assertNotSame(fill, stroked);
        assertNotSame(fill, otherSize);
        assertEquals(3, atlas.groupCount(), "同 face 不同 (bucket, stroke) 各占一组");
    }

    @Test
    void lruEvictsLeastRecentlyUsedPageAndReleasesTexture() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(12, 2);
        for (int i = 0; i < 8; i++) {
            atlas.request(FACE, 1000, 0, 0x4E00 + i, 13, solid4x4());
        }
        assertEquals(2, atlas.pageCount());
        final int commandsBeforeEvict = queue.submitted.size();

        atlas.request(FACE, 1250, 0, 0x4E00, 13, solid4x4());

        assertEquals(4, atlas.slotCount(FACE, 1000, 0), "较早写满的第 1 页被整页淘汰，第 2 页 4 个槽位保留");
        assertEquals(2, atlas.groupCount());
        assertEquals(2, atlas.pageCount());
        assertEquals(1, queue.submitted.size() - commandsBeforeEvict,
                "被淘汰页提交一条纹理删除命令");
    }

    @Test
    void recentlyTouchedPageSurvivesEviction() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(6, 2);
        atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        atlas.request(FACE, 1250, 0, 0x4E00, 13, solid4x4());
        atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());

        atlas.request("graphics/fonts/orbitron20aa.fnt", 1000, 0, 0x4E00, 13, solid4x4());

        assertEquals(1, atlas.slotCount(FACE, 1000, 0), "最近命中的页保留");
        assertEquals(0, atlas.slotCount(FACE, 1250, 0), "最久未用的页被淘汰");
        assertEquals(2, atlas.groupCount());
    }

    @Test
    void evictedPagesAreRecycledForNewAllocations() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(12, 2);
        for (int i = 0; i < 8; i++) {
            atlas.request(FACE, 1000, 0, 0x4E00 + i, 13, solid4x4());
        }
        assertEquals(2, atlas.pageCount());
        final List<GlyphAtlasPage> initialPages = new ArrayList<>(atlas.pagesOfGroup(FACE, 1000, 0));

        final GlyphSlot slot = atlas.request("graphics/fonts/orbitron20aa.fnt", 1000, 0, 0x4E00, 13, solid4x4());
        assertTrue(initialPages.contains(slot.page()), "新分配复用被淘汰的页对象与 direct staging");
        assertEquals(1, slot.x());
        assertEquals(1, slot.y(), "复用页的 shelf 分配游标已重置");
    }

    @Test
    void flushDirtyUploadsOnceAndClears() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());

        atlas.flushDirty();
        final int afterFirstFlush = queue.submitted.size();
        assertEquals(1, afterFirstFlush, "首 flush 提交一条上传命令");

        atlas.flushDirty();
        assertEquals(afterFirstFlush, queue.submitted.size(), "脏队列已清空，二次 flush 无操作");
    }

    @Test
    void contextRecreatedResetsTextureIdAndKeepsSlots() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final GlyphSlot slot = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        final int originalTexture = slot.textureId();
        assertTrue(originalTexture != 0, "首写即创建纹理（布局期烘焙 textureId 的前提）");

        atlas.onContextRecreated();
        assertEquals(0, slot.textureId(), "上下文重建后纹理 id 归零");

        atlas.flushDirty();
        final int rebuiltTexture = slot.textureId();
        assertTrue(rebuiltTexture != 0 && rebuiltTexture != originalTexture,
                "flush 重建新纹理");
        final GlyphSlot hit = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        assertSame(slot, hit, "槽位保留（staging 数据仍在，不重新栅格化）");
        assertEquals(rebuiltTexture, hit.textureId());
    }

    @Test
    void cacheHitWithZeroTextureIdRecreatesTextureOnMainThread() {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final GlyphSlot slot = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        final int allocatesBefore = queue.allocateCalls.get();
        atlas.onContextRecreated();
        assertEquals(0, slot.textureId(), "上下文重建后纹理 id 归零");

        final GlyphSlot hit = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());

        assertSame(slot, hit, "命中路径不重新栅格化");
        assertTrue(hit.textureId() != 0,
                "主录制线程命中零 id 槽位时就地重建纹理（否则本帧 quad 烘焙到 0 号纹理）");
        assertEquals(allocatesBefore + 1, queue.allocateCalls.get(), "命中路径补一次 allocate");
    }

    @Test
    void requestOnNonMainRecordingThreadNeverAllocatesTexture() throws Exception {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final GlyphSlot[] slot = new GlyphSlot[1];
        final Throwable[] failure = new Throwable[1];
        final Thread warmupLike = new Thread(() -> {
            try {
                slot[0] = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
                atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
            } catch (Throwable t) {
                failure[0] = t;
            }
        }, "DynamicGlyphAtlasTest-warmupLike");
        warmupLike.start();
        warmupLike.join();
        if (failure[0] != null) {
            throw new AssertionError("非主录制线程侧执行失败", failure[0]);
        }

        assertNotNull(slot[0]);
        assertEquals(0, slot[0].textureId(), "非主录制线程建槽不建纹理");
        assertEquals(0, queue.allocateCalls.get(), "全程零 allocate");

        final GlyphSlot hit = atlas.request(FACE, 1000, 0, 0x4E00, 13, solid4x4());
        assertTrue(hit.textureId() != 0, "主录制线程命中补齐纹理");
        assertEquals(1, queue.allocateCalls.get());
    }
}
