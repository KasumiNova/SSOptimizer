package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.font.atlas.GlyphAtlasPage;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphMetrics;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import org.apache.log4j.Logger;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

final class FloatingGlyphAtlas {
    private static final Logger LOG = Logger.getLogger(FloatingGlyphAtlas.class);
    private static final int SIZE = 1024;
    private static final int MAX_PAGES = 4;
    private static final int MAX_READY = 8192;
    private static final int MAX_JOBS = 48;
    private static final int MAX_DEMAND = 2048;

    private static final class Holder {
        static final FloatingGlyphAtlas ATLAS = new FloatingGlyphAtlas();
    }

    static FloatingGlyphAtlas shared() {
        return Holder.ATLAS;
    }

    record Shape(TtfGlyphProvider font, int cp, float stroke) {}
    record Key(Shape shape, int bucket) {}
    record Choice(GlyphMetrics glyph, boolean original) {}

    private static final Choice COLD = new Choice(null, false);
    private static final Choice ORIGINAL = new Choice(null, true);

    private record Ticket(Key key, GlyphMetrics base, int epoch) {}
    private record Cell(GlyphAtlasPage page, int x, int y) {}

    private final Map<Shape, NavigableMap<Integer, Choice>> ready = new HashMap<>();
    private final HashSet<Key> pending = new HashSet<>();
    private final FloatingGlyphDemand<Key> demand = new FloatingGlyphDemand<>(MAX_DEMAND);
    private final ArrayList<GlyphAtlasPage> pages = new ArrayList<>();
    private int epoch;
    private int entries;

    private FloatingGlyphAtlas() {
        GlDispatch.registerContextRecreatedListener(this::invalidate);
    }

    private synchronized void invalidate() {
        epoch++;
        pending.clear();
        ready.clear();
        demand.invalidate();
        pages.clear();
        entries = 0;
    }

    void resetForConfigChange() {
        final List<GlyphAtlasPage> pagesToRelease;
        synchronized (this) {
            pagesToRelease = new ArrayList<>(pages);
            epoch++;
            pending.clear();
            ready.clear();
            demand.invalidate();
            pages.clear();
            entries = 0;
        }
        if (!pagesToRelease.isEmpty()) {
            GlDispatch.submit(() -> {
                for (final GlyphAtlasPage page : pagesToRelease) {
                    page.release();
                }
            });
        }
    }

    synchronized int epoch() {
        return epoch;
    }

    synchronized Choice lookup(final Shape shape, final int bucket, final GlyphMetrics base) {
        final var sizes = ready.get(shape);
        final var best = sizes == null ? null : FloatingGlyphDemand.nearest(sizes, bucket);
        if (best != null && best.getKey() == bucket) {
            return best.getValue();
        }
        if (request(new Key(shape, bucket), base, best == null) == FloatingGlyphDemand.Action.ORIGINAL) {
            return ORIGINAL;
        }
        return best == null ? COLD : best.getValue();
    }

    synchronized void prewarm(final Shape shape, final int bucket, final GlyphMetrics base) {
        final var sizes = ready.get(shape);
        if (sizes == null || !sizes.containsKey(bucket)) {
            request(new Key(shape, bucket), base, true);
        }
    }

    private FloatingGlyphDemand.Action request(final Key key, final GlyphMetrics base, final boolean immediate) {
        final var action = demand.plan(key, immediate, pending.contains(key), pending.size() >= MAX_JOBS);
        if (action != FloatingGlyphDemand.Action.ENQUEUE) {
            return action;
        }
        pending.add(key);
        final Ticket ticket = new Ticket(key, base, epoch);
        VtWorkers.submit(() -> rasterize(ticket));
        return action;
    }

    private void rasterize(final Ticket job) {
        try {
            synchronized (this) {
                if (epoch != job.epoch() || demand.full()) {
                    finish(job, false);
                    return;
                }
            }
            final Key key = job.key();
            final NativeGlyphBitmap ink = key.shape().font()
                    .floatingBitmap(key.shape().cp(), key.bucket(), key.shape().stroke());
            if (ink == null || !ink.hasImage() || ink.width() > SIZE - 2 || ink.height() > SIZE - 2) {
                finish(job, true);
                return;
            }
            GlDispatch.submit(() -> upload(job, ink));
        } catch (RuntimeException ex) {
            finish(job, true);
            LOG.warn("飘字字形准备失败: " + job.key(), ex);
        }
    }

    static ByteBuffer paddedAlpha(final NativeGlyphBitmap ink) {
        final int stride = ink.width() + 2;
        final ByteBuffer data = ByteBuffer.allocateDirect(stride * (ink.height() + 2));
        final int[] pixels = ink.argbPixels();
        for (int y = 0; y < ink.height(); y++) {
            final int start = (ink.height() - y) * stride + 1;
            for (int x = 0; x < ink.width(); x++) {
                data.put(start + x, (byte) (pixels[y * ink.width() + x] >>> 24));
            }
        }
        return data.asReadOnlyBuffer();
    }

    private Cell reserve(final int w, final int h) {
        for (final GlyphAtlasPage page : pages) {
            final int[] cell = page.allocateCell(w, h);
            if (cell != null) {
                return new Cell(page, cell[0], cell[1]);
            }
        }
        if (pages.size() == MAX_PAGES) {
            return null;
        }
        final GlyphAtlasPage page = new GlyphAtlasPage(SIZE, () -> true);
        pages.add(page);
        final int[] cell = page.allocateCell(w, h);
        return cell == null ? null : new Cell(page, cell[0], cell[1]);
    }

    private void upload(final Ticket job, final NativeGlyphBitmap ink) {
        boolean failed = true;
        try {
            final int w = ink.width();
            final int h = ink.height();
            final Cell cell;
            synchronized (this) {
                if (job.epoch() != epoch || entries >= MAX_READY) {
                    return;
                }
                cell = reserve(w, h);
                if (cell == null) {
                    demand.filled();
                }
            }
            if (cell == null) {
                return;
            }
            final GlyphAtlasPage page = cell.page();
            page.writeBitmap(cell.x(), cell.y(), ink);
            page.flushDirty();
            final int textureId = page.textureId();
            if (textureId == 0) {
                throw new IllegalStateException("飘字纹理创建返回 0");
            }
            final Key key = job.key();
            final float scale = key.bucket() / 1000f;
            final float verticalOffsetPx = key.shape().font().verticalOffsetPx();
            final GlyphMetrics glyph = geometryFromInk(job.base(), ink.xOffset(), ink.yOffset(), w, h,
                    scale, verticalOffsetPx,
                    (cell.x() + 1f) / SIZE, (cell.y() + 1f) / SIZE,
                    (float) w / SIZE, (float) h / SIZE, textureId);
            synchronized (this) {
                if (job.epoch() != epoch) {
                    return;
                }
                ready.computeIfAbsent(key.shape(), k -> new TreeMap<>()).put(key.bucket(), new Choice(glyph, false));
                entries++;
                if (entries == MAX_READY) {
                    demand.filled();
                }
            }
            failed = false;
        } catch (RuntimeException ex) {
            LOG.warn("飘字纹理上传失败: " + job.key(), ex);
        } finally {
            finish(job, failed);
        }
    }

    private synchronized void finish(final Ticket job, final boolean failed) {
        if (job.epoch() == epoch) {
            pending.remove(job.key());
            if (failed) {
                demand.failed(job.key());
            }
        }
    }

    static GlyphMetrics geometry(final GlyphMetrics base, final float stroke,
                                 final float u, final float v, final float uw, final float vh, final int texture) {
        return new GlyphMetrics(base.xOffset() - stroke, base.xAdvance() + stroke, base.bearingY() - stroke,
                base.width() + 2 * stroke, base.height() + 2 * stroke, u, v, uw, vh, texture);
    }

    static GlyphMetrics geometryFromInk(final GlyphMetrics base, final int originX, final int originY,
                                        final int width, final int height,
                                        final float bucketScale, final float verticalOffsetPx,
                                        final float u, final float v, final float uw, final float vh,
                                        final int texture) {
        final float inv = 1.0f / Math.max(0.1f, bucketScale);
        final float xOffset = originX * inv;
        final float logicalAdvance = base.xOffset() + base.xAdvance();
        return new GlyphMetrics(xOffset, logicalAdvance - xOffset, originY * inv + verticalOffsetPx,
                width * inv, height * inv, u, v, uw, vh, texture);
    }
}
