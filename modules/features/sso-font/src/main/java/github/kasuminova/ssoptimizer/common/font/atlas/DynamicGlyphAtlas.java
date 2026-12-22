package github.kasuminova.ssoptimizer.common.font.atlas;

import github.kasuminova.ssoptimizer.bridge.draw.FontAtlasGl;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.font.NativeGlyphBitmap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DynamicGlyphAtlas {
    private static final Logger LOGGER = Logger.getLogger(DynamicGlyphAtlas.class);

    private static final int DEFAULT_PAGE_SIZE = 2048;
    private static final int DEFAULT_MAX_PAGES = 16;

    private final int pageSize;
    private final int maxPages;
    private final Map<GroupKey, Group> groups = new HashMap<>();
    private final Map<GroupKey, Integer> retained = new HashMap<>();
    private final List<PageEntry> activePages = new ArrayList<>();
    private final Map<GlyphAtlasPage, PageEntry> pageEntries = new HashMap<>();
    private final List<GlyphAtlasPage> recycledPages = new ArrayList<>();
    private final List<PageEntry> dirtyPages = new ArrayList<>();
    private final List<Integer> pendingDeleteTextures = new ArrayList<>();

    private long accessTick;
    private volatile boolean hasDirtyPages;
    private volatile int textureGeneration;
    private Thread directOwner;
    private org.lwjgl.opengl.ContextCapabilities directContext;
    private boolean nearestFilter;

    public DynamicGlyphAtlas() {
        this(DEFAULT_PAGE_SIZE, DEFAULT_MAX_PAGES);
    }

    public DynamicGlyphAtlas(final int pageSize, final int maxPages) {
        if (pageSize <= 0 || maxPages <= 0) {
            throw new IllegalArgumentException("图集页尺寸与页数上限必须为正: pageSize=" + pageSize + " maxPages=" + maxPages);
        }
        this.pageSize = pageSize;
        this.maxPages = maxPages;
    }

    public synchronized void setNearestFilter(final boolean nearestFilter) {
        this.nearestFilter = nearestFilter;
    }

    public synchronized void clearAll() {
        final boolean hadEntries = !groups.isEmpty() || !activePages.isEmpty();
        for (final PageEntry entry : activePages) {
            releasePageTexture(entry.page);
            entry.page.resetForReuse();
            entry.page.setNearestFilter(nearestFilter);
            if (recycledPages.size() < maxPages) {
                recycledPages.add(entry.page);
            }
        }
        activePages.clear();
        pageEntries.clear();
        dirtyPages.clear();
        hasDirtyPages = !pendingDeleteTextures.isEmpty();
        groups.clear();
        retained.clear();
        for (final GlyphAtlasPage page : recycledPages) {
            page.setNearestFilter(nearestFilter);
        }
        if (hadEntries) {
            textureGeneration++;
        }
    }

    public synchronized void beginDirectDraw() {
        final var context = org.lwjgl.opengl.GLContext.getCapabilities();
        if (directContext != null && directContext != context) {
            pendingDeleteTextures.clear();
            onContextRecreated();
        }
        directContext = context;
        directOwner = Thread.currentThread();
        if (!pendingDeleteTextures.isEmpty()) {
            for (final int texture : pendingDeleteTextures) {
                github.kasuminova.ssoptimizer.bridge.draw.FontAtlasGl.deleteTexture(texture);
            }
            pendingDeleteTextures.clear();
        }
    }

    public synchronized GlyphSlot request(
            final String faceKey,
            final int sizeBucketMillis,
            final int strokeBucketMillis,
            final int codePoint,
            final int baseline,
            final GlyphRasterizer rasterizer) {
        final GroupKey groupKey = new GroupKey(faceKey, sizeBucketMillis, strokeBucketMillis);
        Group group = groups.get(groupKey);
        if (group != null) {
            final GlyphSlot hit = group.slots.get(codePoint);
            if (hit != null) {
                FontAtlasDiagnostics.recordHit();
                final PageEntry entry = pageEntries.get(hit.page());
                if (entry != null) {
                    entry.lastUsedTick = ++accessTick;
                }
                if (hit.textureId() == 0 && hit.page().canAllocate()) {
                    hit.page().ensureTexture();
                    if (entry != null && hit.page().hasPendingDirty()) {
                        markDirtyLocked(entry);
                    }
                }
                return hit;
            }
        }

        FontAtlasDiagnostics.recordMiss();
        final NativeGlyphBitmap bitmap =
                rasterizer.rasterize(codePoint, baseline, strokeBucketMillis / 1000.0f);
        if (bitmap == null || !bitmap.hasImage()) {
            FontAtlasDiagnostics.recordRasterizeFailure();
            return null;
        }

        if (group == null) {
            group = new Group();
            groups.put(groupKey, group);
        }

        PageEntry targetEntry = null;
        int[] cell = null;

        // 优先尝试该组和同字体的最近活跃页，让同字体描边与填充尽量命中同一纹理。
        if (group.preferredPage != null && pageEntries.containsKey(group.preferredPage.page)) {
            cell = group.preferredPage.page.allocateCell(bitmap.width(), bitmap.height());
            if (cell != null) {
                targetEntry = group.preferredPage;
            }
        }
        if (cell == null) {
            for (int i = activePages.size() - 1; i >= 0; i--) {
                final PageEntry candidate = activePages.get(i);
                if (candidate == group.preferredPage) {
                    continue;
                }
                cell = candidate.page.allocateCell(bitmap.width(), bitmap.height());
                if (cell != null) {
                    targetEntry = candidate;
                    break;
                }
            }
        }
        if (cell == null) {
            targetEntry = acquirePageForAllocationLocked();
            cell = targetEntry.page.allocateCell(bitmap.width(), bitmap.height());
            if (cell == null) {
                if (group.slots.isEmpty()) {
                    groups.remove(groupKey);
                }
                LOGGER.warn("[SSOptimizer] 字形超出图集页尺寸无法入图集: face=" + faceKey
                        + " codePoint=" + codePoint + " size=" + bitmap.width() + "x" + bitmap.height()
                        + " pageSize=" + pageSize);
                return null;
            }
        }

        targetEntry.page.writeBitmap(cell[0], cell[1], bitmap);
        targetEntry.lastUsedTick = ++accessTick;
        markDirtyLocked(targetEntry);

        final int glyphX = cell[0] + 1;
        final int glyphY = cell[1] + 1;
        final float invSize = 1.0f / pageSize;
        final GlyphSlot slot = new GlyphSlot(
                targetEntry.page,
                glyphX, glyphY, bitmap.width(), bitmap.height(),
                bitmap.xOffset(), bitmap.yOffset(),
                glyphX * invSize, glyphY * invSize,
                bitmap.width() * invSize, bitmap.height() * invSize);
        group.slots.put(codePoint, slot);
        group.preferredPage = targetEntry;
        targetEntry.recordSlot(groupKey, codePoint);
        return slot;
    }

    public void flushDirty() {
        if (!hasDirtyPages) {
            return;
        }
        flushDirtyLocked();
    }

    private synchronized void flushDirtyLocked() {
        drainPendingDeletesLocked();
        if (dirtyPages.isEmpty()) {
            hasDirtyPages = !pendingDeleteTextures.isEmpty();
            return;
        }
        for (int i = dirtyPages.size() - 1; i >= 0; i--) {
            final PageEntry entry = dirtyPages.get(i);
            entry.page.flushDirty();
            if (!entry.page.hasPendingDirty()) {
                entry.dirtyQueued = false;
                dirtyPages.remove(i);
            }
        }
        hasDirtyPages = !dirtyPages.isEmpty() || !pendingDeleteTextures.isEmpty();
    }

    private void drainPendingDeletesLocked() {
        if (pendingDeleteTextures.isEmpty()) {
            return;
        }
        if (directOwner != null) {
            if (Thread.currentThread() != directOwner) {
                return;
            }
            for (final int texture : pendingDeleteTextures) {
                FontAtlasGl.deleteTexture(texture);
            }
            pendingDeleteTextures.clear();
            return;
        }
        if (!GlDispatch.isMainRecordingThread() && !GlDispatch.isRenderThread()) {
            return;
        }
        final int[] toDelete = new int[pendingDeleteTextures.size()];
        for (int i = 0; i < toDelete.length; i++) {
            toDelete[i] = pendingDeleteTextures.get(i);
        }
        pendingDeleteTextures.clear();
        GlDispatch.submit(() -> {
            for (final int texture : toDelete) {
                FontAtlasGl.deleteTexture(texture);
            }
        });
    }

    public synchronized Runnable retainForDraw(final String face, final int bucket, final int stroke) {
        final GroupKey key = new GroupKey(face, bucket, stroke);
        retained.merge(key, 1, Integer::sum);
        return () -> releaseAfterDraw(key);
    }

    private synchronized void releaseAfterDraw(final GroupKey key) {
        retained.compute(key, (k, count) -> count == null || count <= 1 ? null : count - 1);
        while (activePages.size() > maxPages) {
            final PageEntry victim = findEvictablePageLocked();
            if (victim == null) {
                break;
            }
            evictPageLocked(victim, true);
        }
    }

    public synchronized void onContextRecreated() {
        pendingDeleteTextures.clear();
        for (final PageEntry entry : activePages) {
            entry.page.onContextRecreated();
            if (entry.page.hasPendingDirty()) {
                markDirtyLocked(entry);
            }
        }
        textureGeneration++;
    }

    /** 整页淘汰或上下文重建时递增，供调用方失效槽位缓存与布局缓存。 */
    public int textureGeneration() {
        return textureGeneration;
    }

    public synchronized int pageCount() {
        return activePages.size();
    }

    public synchronized int groupCount() {
        return groups.size();
    }

    public synchronized int slotCount(final String faceKey, final int sizeBucketMillis, final int strokeBucketMillis) {
        final Group group = groups.get(new GroupKey(faceKey, sizeBucketMillis, strokeBucketMillis));
        return group == null ? 0 : group.slots.size();
    }

    synchronized List<GlyphAtlasPage> pagesOfGroup(final String faceKey, final int sizeBucketMillis, final int strokeBucketMillis) {
        final Group group = groups.get(new GroupKey(faceKey, sizeBucketMillis, strokeBucketMillis));
        if (group == null || group.slots.isEmpty()) {
            return List.of();
        }
        final Set<GlyphAtlasPage> pages = new LinkedHashSet<>();
        for (final GlyphSlot slot : group.slots.values()) {
            pages.add(slot.page());
        }
        return List.copyOf(pages);
    }

    private PageEntry acquirePageForAllocationLocked() {
        if (activePages.size() >= maxPages) {
            final PageEntry victim = findEvictablePageLocked();
            if (victim != null) {
                evictPageLocked(victim, false);
                return victim;
            }
        }

        final GlyphAtlasPage page;
        if (recycledPages.isEmpty()) {
            page = new GlyphAtlasPage(
                    pageSize,
                    directContext == null ? null : () -> Thread.currentThread() == directOwner,
                    nearestFilter);
        } else {
            page = recycledPages.remove(recycledPages.size() - 1);
            page.setNearestFilter(nearestFilter);
        }
        final PageEntry entry = new PageEntry(page);
        activePages.add(entry);
        pageEntries.put(page, entry);
        FontAtlasDiagnostics.recordPageCreated();
        return entry;
    }

    private PageEntry findEvictablePageLocked() {
        PageEntry victim = null;
        long oldestTick = Long.MAX_VALUE;
        for (int i = 0, count = activePages.size(); i < count; i++) {
            final PageEntry candidate = activePages.get(i);
            if (isPageRetainedLocked(candidate)) {
                continue;
            }
            if (candidate.lastUsedTick < oldestTick) {
                oldestTick = candidate.lastUsedTick;
                victim = candidate;
            }
        }
        return victim;
    }

    private boolean isPageRetainedLocked(final PageEntry entry) {
        if (retained.isEmpty()) {
            return false;
        }
        for (final GroupKey key : entry.groupsOnPage) {
            if (retained.containsKey(key)) {
                return true;
            }
        }
        return false;
    }

    private void evictPageLocked(final PageEntry victim, final boolean recycleAndRemove) {
        final int evictedSlots = victim.slotCodePoints.size();
        for (int i = 0; i < evictedSlots; i++) {
            final GroupKey groupKey = victim.slotGroups.get(i);
            final int cp = victim.slotCodePoints.getInt(i);
            final Group group = groups.get(groupKey);
            if (group != null) {
                group.slots.remove(cp);
                if (group.preferredPage == victim) {
                    group.preferredPage = null;
                }
                if (group.slots.isEmpty()) {
                    groups.remove(groupKey);
                }
            }
        }
        victim.clearSlots();
        if (victim.dirtyQueued) {
            dirtyPages.remove(victim);
            victim.dirtyQueued = false;
        }
        releasePageTexture(victim.page);
        hasDirtyPages = !dirtyPages.isEmpty() || !pendingDeleteTextures.isEmpty();
        victim.page.resetForReuse();
        victim.page.setNearestFilter(nearestFilter);
        victim.lastUsedTick = ++accessTick;

        if (recycleAndRemove) {
            activePages.remove(victim);
            pageEntries.remove(victim.page);
            if (recycledPages.size() < maxPages) {
                recycledPages.add(victim.page);
            }
        }
        FontAtlasDiagnostics.recordPageEvicted();
        textureGeneration++;
        if (FontAtlasDiagnostics.isEnabled()) {
            LOGGER.info("[SSOptimizer] Font atlas evicted shared page slots=" + evictedSlots
                    + " activePages=" + activePages.size());
        }
    }

    private void releasePageTexture(final GlyphAtlasPage page) {
        if (page.canAllocate()) {
            page.release();
        } else {
            final int detached = page.detachTextureForDeferredDelete();
            if (detached != 0) {
                pendingDeleteTextures.add(detached);
                hasDirtyPages = true;
            }
        }
    }

    private void markDirtyLocked(final PageEntry entry) {
        if (!entry.dirtyQueued) {
            entry.dirtyQueued = true;
            dirtyPages.add(entry);
        }
        hasDirtyPages = true;
    }

    private record GroupKey(String faceKey, int sizeBucketMillis, int strokeBucketMillis) {
    }

    private static final class Group {
        final Int2ObjectOpenHashMap<GlyphSlot> slots = new Int2ObjectOpenHashMap<>(64);
        PageEntry preferredPage;
    }

    private static final class PageEntry {
        final GlyphAtlasPage page;
        final List<GroupKey> slotGroups = new ArrayList<>();
        final IntArrayList slotCodePoints = new IntArrayList();
        final Set<GroupKey> groupsOnPage = new HashSet<>();
        long lastUsedTick;
        boolean dirtyQueued;

        PageEntry(final GlyphAtlasPage page) {
            this.page = page;
        }

        void recordSlot(final GroupKey groupKey, final int codePoint) {
            slotGroups.add(groupKey);
            slotCodePoints.add(codePoint);
            groupsOnPage.add(groupKey);
        }

        void clearSlots() {
            slotGroups.clear();
            slotCodePoints.clear();
            groupsOnPage.clear();
        }
    }
}
