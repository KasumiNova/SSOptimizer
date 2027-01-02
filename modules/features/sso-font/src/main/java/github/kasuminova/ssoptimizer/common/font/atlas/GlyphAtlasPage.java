package github.kasuminova.ssoptimizer.common.font.atlas;

import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.font.NativeGlyphBitmap;
import github.kasuminova.ssoptimizer.common.font.gl.FontAtlasGl;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public final class GlyphAtlasPage {

    private static final int MERGE_WASTE_BUDGET_BYTES = 2048;
    private static final int MAX_MERGED_RECT_HEIGHT   = 256;

    private static final Comparator<int[]> RECT_ORDER = Comparator
            .<int[]>comparingInt(r -> r[1])
            .thenComparingInt(r -> r[0]);

    private static final class StagingSlot {

        final DirectBufferLease lease;
        final ByteBuffer        buffer;
        final AtomicInteger     refs = new AtomicInteger(1);

        StagingSlot(final int bytes) {
            final DirectBufferLease borrowed = DirectBufferPool.global().borrow(bytes);
            try {
                final ByteBuffer buf = borrowed.buffer();
                buf.clear().limit(bytes);
                zeroBuffer(buf, bytes);
                this.lease = borrowed;
                this.buffer = buf;
            } catch (RuntimeException | Error failure) {
                borrowed.close();
                throw failure;
            }
        }

        void retain() {
            refs.incrementAndGet();
        }

        void release() {
            if (refs.decrementAndGet() == 0) {
                lease.close();
            }
        }

        private static void zeroBuffer(final ByteBuffer buf, final int bytes) {
            final ByteBuffer view = buf.duplicate();
            view.position(0).limit(bytes);
            final byte[] zeros = new byte[8192];
            while (view.hasRemaining()) {
                view.put(zeros, 0, Math.min(zeros.length, view.remaining()));
            }
        }

    }

    private final int size;

    private @Nullable StagingSlot stagingSlot;
    private @Nullable ByteBuffer  staging;

    private final List<int[]> dirtyRects = new ArrayList<>();
    private final List<Shelf> shelves    = new ArrayList<>();

    private int nextShelfY;
    private int usedHeight;

    private byte[] rowScratch = new byte[128];
    private byte[] zeroRow    = new byte[128];

    private final @Nullable BooleanSupplier directOwner;

    private volatile int     textureId;
    private volatile boolean nearestFilter;

    public GlyphAtlasPage(final int size) {
        this(size, null, false);
    }

    public GlyphAtlasPage(final int size, final @Nullable BooleanSupplier directOwner) {
        this(size, directOwner, false);
    }

    GlyphAtlasPage(final int size, final @Nullable BooleanSupplier directOwner, final boolean nearestFilter) {
        if (size <= 0) {
            throw new IllegalArgumentException("图集页尺寸必须为正: " + size);
        }
        this.size = size;
        this.directOwner = directOwner;
        this.nearestFilter = nearestFilter;
        this.stagingSlot = new StagingSlot(size * size);
        this.staging = this.stagingSlot.buffer;
    }

    synchronized void setNearestFilter(final boolean nearestFilter) {
        this.nearestFilter = nearestFilter;
    }

    public int size() {
        return size;
    }

    public int textureId() {
        return textureId;
    }

    public synchronized int usedHeight() {
        return usedHeight;
    }

    synchronized boolean hasPendingDirty() {
        return !dirtyRects.isEmpty();
    }

    synchronized List<int[]> pendingDirtyRectsSnapshot() {
        final List<int[]> copy = new ArrayList<>(dirtyRects.size());
        for (final int[] rect : dirtyRects) {
            copy.add(rect.clone());
        }
        return copy;
    }

    synchronized byte[] stagingSnapshot() {
        if (staging == null) {
            throw new IllegalStateException("GlyphAtlasPage 已释放，无法读取 staging 快照");
        }
        final int logicalBytes = size * size;
        final ByteBuffer view = staging.duplicate();
        view.position(0).limit(logicalBytes);
        final byte[] snapshot = new byte[logicalBytes];
        view.get(snapshot);
        return snapshot;
    }

    /**
     * 为字形分配带四周 1px 透明边界的单元，返回包络区域左上角（GL 行序左下角）坐标。
     * 实际字形像素写入 {@code (x + 1, y + 1)}，尺寸为 {@code (width, height)}。
     */
    public synchronized int @Nullable [] allocateCell(final int width, final int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        final int allocW = width + 2;
        final int allocH = height + 2;
        if (allocW > size || allocH > size) {
            return null;
        }

        final int maxShelfH = allocH + Math.max(4, allocH >>> 1);
        Shelf bestShelf = null;
        int bestWaste = Integer.MAX_VALUE;
        for (int i = 0, count = shelves.size(); i < count; i++) {
            final Shelf shelf = shelves.get(i);
            if (shelf.height >= allocH && shelf.height <= maxShelfH && shelf.x + allocW <= size) {
                final int waste = shelf.height - allocH;
                if (waste < bestWaste) {
                    bestWaste = waste;
                    bestShelf = shelf;
                    if (waste == 0) {
                        break;
                    }
                }
            }
        }
        if (bestShelf != null) {
            final int cellX = bestShelf.x;
            final int cellY = bestShelf.y;
            bestShelf.x += allocW;
            usedHeight = Math.max(usedHeight, cellY + allocH);
            return new int[] {cellX, cellY};
        }

        if (nextShelfY + allocH > size) {
            return null;
        }
        final int bucketH = quantizeShelfHeight(allocH);
        final int shelfH = nextShelfY + bucketH <= size ? bucketH : allocH;
        final Shelf created = new Shelf(nextShelfY, shelfH, allocW);
        shelves.add(created);
        nextShelfY += shelfH;
        usedHeight = Math.max(usedHeight, created.y + allocH);
        return new int[] {0, created.y};
    }

    /**
     * staging 使用 GL 行序，字形像素写入 (x + 1, y + 1) 且四周 1px 显式填 0。
     */
    public synchronized void writeBitmap(final int x, final int y, final NativeGlyphBitmap bitmap) {
        if (staging == null) {
            throw new IllegalStateException("GlyphAtlasPage 已释放，无法写入字形位图");
        }
        final int w = bitmap.width();
        final int h = bitmap.height();
        final int paddedW = w + 2;
        final int paddedH = h + 2;
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + paddedW > size || y + paddedH > size) {
            throw new IllegalArgumentException("字形写入越界: pos=" + x + "," + y
                    + " glyph=" + w + "x" + h + " pageSize=" + size);
        }
        if (canAllocate()) {
            ensureTexture();
        }
        ensureRowBuffers(paddedW);
        final int[] argb = bitmap.argbPixels();
        if (argb == null || argb.length < w * h) {
            throw new IllegalArgumentException("字形位图像素数组缺失或长度不足: glyph=" + w + "x" + h);
        }
        staging.put(y * size + x, zeroRow, 0, paddedW);
        for (int row = 0; row < h; row++) {
            final int srcRow = row * w;
            rowScratch[0] = 0;
            for (int col = 0; col < w; col++) {
                rowScratch[col + 1] = (byte) (argb[srcRow + col] >>> 24);
            }
            rowScratch[w + 1] = 0;
            staging.put((y + h - row) * size + x, rowScratch, 0, paddedW);
        }
        staging.put((y + h + 1) * size + x, zeroRow, 0, paddedW);
        usedHeight = Math.max(usedHeight, y + paddedH);
        dirtyRects.add(new int[] {x, y, paddedW, paddedH});
    }

    boolean canAllocate() {
        return directOwner == null ? GlDispatch.isMainRecordingThread() : directOwner.getAsBoolean();
    }

    public synchronized void flushDirty() {
        if (staging == null || stagingSlot == null) {
            return;
        }
        if (!canAllocate() && (directOwner != null || !GlDispatch.isRenderThread())) {
            return;
        }
        ensureTexture();
        if (dirtyRects.isEmpty()) {
            return;
        }

        final int texture = textureId;
        final List<int[]> rects = mergeDirtyRects(dirtyRects);
        dirtyRects.clear();
        final int logicalBytes = size * size;
        final List<ByteBuffer> payloads = new ArrayList<>(rects.size());
        long bytes = 0;
        for (final int[] rect : rects) {
            final ByteBuffer view = staging.duplicate();
            view.position(rect[1] * size + rect[0]);
            view.limit(logicalBytes);
            payloads.add(view);
            bytes += (long) rect[2] * rect[3];
        }
        FontAtlasDiagnostics.recordUpload(bytes, rects.size());
        if (directOwner != null) {
            FontAtlasGl.uploadAlphaRects(texture, size, rects, payloads);
        } else {
            final StagingSlot slot = stagingSlot;
            slot.retain();
            final DiscardableGlCommand uploadCommand = new DiscardableGlCommand() {

                private final AtomicBoolean released = new AtomicBoolean();

                private void releaseOnce() {
                    if (released.compareAndSet(false, true)) {
                        slot.release();
                    }
                }

                @Override
                public void execute() {
                    try {
                        FontAtlasGl.uploadAlphaRects(texture, size, rects, payloads);
                    } finally {
                        releaseOnce();
                    }
                }

                @Override
                public void discard() {
                    releaseOnce();
                }

            };
            try {
                // FontAtlasGl.withUnpackState 完整保存并还原纹理绑定与 pixel store 状态。
                GlDispatch.submit(uploadCommand, GlDispatch.STATE_IMPACT_NONE);
            } catch (RuntimeException | Error ex) {
                uploadCommand.discard();
                throw ex;
            }
        }
    }

    public synchronized void onContextRecreated() {
        textureId = 0;
        dirtyRects.clear();
        if (usedHeight > 0) {
            dirtyRects.add(new int[] {0, 0, size, Math.min(size, usedHeight)});
        }
    }

    public synchronized void release() {
        final int texture = textureId;
        textureId = 0;
        dirtyRects.clear();
        if (texture != 0) {
            if (directOwner != null) {
                if (!canAllocate()) {
                    throw new IllegalStateException("字体纹理释放时当前线程没有 GL 上下文");
                }
                FontAtlasGl.deleteTexture(texture);
            } else {
                GlDispatch.submit(() -> FontAtlasGl.deleteTexture(texture));
            }
        }
        final StagingSlot slot = stagingSlot;
        stagingSlot = null;
        staging = null;
        if (slot != null) {
            slot.release();
        }
    }

    synchronized int detachTextureForDeferredDelete() {
        final int texture = textureId;
        textureId = 0;
        dirtyRects.clear();
        return texture;
    }

    /**
     * 复用前清零已使用过的 staging 区域，避免旧像素残留到新字形间隙。
     */
    synchronized void resetForReuse() {
        final int previousUsedHeight = Math.min(size, usedHeight);
        shelves.clear();
        nextShelfY = 0;
        usedHeight = 0;
        dirtyRects.clear();
        if (staging == null || stagingSlot == null || stagingSlot.refs.get() > 1) {
            final StagingSlot previous = stagingSlot;
            stagingSlot = new StagingSlot(size * size);
            staging = stagingSlot.buffer;
            if (previous != null) {
                previous.release();
            }
            return;
        }
        if (previousUsedHeight <= 0) {
            return;
        }
        final ByteBuffer view = staging.duplicate();
        view.position(0);
        view.limit(previousUsedHeight * size);
        final byte[] zeros = new byte[8192];
        while (view.hasRemaining()) {
            view.put(zeros, 0, Math.min(zeros.length, view.remaining()));
        }
    }

    /**
     * 仅主录制线程或渲染线程可调用，只创建空纹理并保留既有增量脏矩形。
     */
    public synchronized void ensureTexture() {
        if (textureId != 0) {
            return;
        }
        if (directOwner != null && !canAllocate()) {
            throw new IllegalStateException("字体纹理创建时当前线程没有 GL 上下文");
        }
        textureId = directOwner == null ? GlDispatch.allocate(this::createTexture) : createTexture();
    }

    static List<int[]> mergeDirtyRects(final List<int[]> source) {
        final int count = source.size();
        if (count <= 1) {
            return new ArrayList<>(source);
        }
        final List<int[]> sorted = new ArrayList<>(source);
        sorted.sort(RECT_ORDER);
        final List<int[]> merged = new ArrayList<>(Math.min(count, 16));
        for (int i = 0; i < count; i++) {
            final int[] rect = sorted.get(i);
            boolean combined = false;
            for (int j = merged.size() - 1; j >= 0; j--) {
                final int[] existing = merged.get(j);
                final int ux = Math.min(existing[0], rect[0]);
                final int uy = Math.min(existing[1], rect[1]);
                final int ux2 = Math.max(existing[0] + existing[2], rect[0] + rect[2]);
                final int uy2 = Math.max(existing[1] + existing[3], rect[1] + rect[3]);
                final int uw = ux2 - ux;
                final int uh = uy2 - uy;
                if (uh > MAX_MERGED_RECT_HEIGHT) {
                    continue;
                }
                final long unionArea = (long) uw * uh;
                final long sumArea = (long) existing[2] * existing[3] + (long) rect[2] * rect[3];
                if (unionArea <= sumArea + MERGE_WASTE_BUDGET_BYTES) {
                    existing[0] = ux;
                    existing[1] = uy;
                    existing[2] = uw;
                    existing[3] = uh;
                    combined = true;
                    break;
                }
            }
            if (!combined) {
                merged.add(new int[] {rect[0], rect[1], rect[2], rect[3]});
            }
        }
        return merged;
    }

    private static int quantizeShelfHeight(final int allocH) {
        if (allocH <= 8) {
            return allocH;
        }
        if (allocH <= 24) {
            return (allocH + 3) & ~3;
        }
        if (allocH <= 48) {
            return (allocH + 7) & ~7;
        }
        if (allocH <= 96) {
            return (allocH + 15) & ~15;
        }
        return (allocH + 31) & ~31;
    }

    private void ensureRowBuffers(final int requiredWidth) {
        if (rowScratch.length < requiredWidth) {
            final int next = Math.max(requiredWidth, rowScratch.length << 1);
            rowScratch = new byte[next];
            zeroRow = new byte[next];
        }
    }

    private int createTexture() {
        return FontAtlasGl.createAlphaTexture(size, nearestFilter);
    }

    private static final class Shelf {

        final int y;
        final int height;
        int       x;

        Shelf(final int y, final int height, final int x) {
            this.y = y;
            this.height = height;
            this.x = x;
        }

    }

}
