package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import com.fs.graphics.font.FontGlyph;
import github.kasuminova.ssoptimizer.common.font.atlas.DynamicGlyphAtlas;
import github.kasuminova.ssoptimizer.common.font.atlas.GlyphSlot;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphMetrics;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.OutlineGlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.TextScaleBuckets;
import github.kasuminova.ssoptimizer.common.runtime.EffectiveScreenScale;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.apache.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class TtfGlyphProvider implements OutlineGlyphProvider {
    private static final Logger LOGGER = Logger.getLogger(TtfGlyphProvider.class);

    private static final int WARMUP_BATCH_SIZE = 256;
    private static final int SPACE_CODE_POINT = 32;
    private static final int ASCII_CACHE_SIZE = 128;
    private static final int SLOT_CACHE_MAX = 4096;
    private static final int KERNING_CACHE_MAX = 4096;
    private static final int KERNING_MISS_SENTINEL = Integer.MIN_VALUE;
    private static final float MIN_CJK_VISUAL_SCALE = 0.78f;
    private static final float MAX_CJK_VISUAL_SCALE = 1.20f;
    private static final float ROLE_BOLD_EMBOLDEN_LOGICAL_PX = 0.28f;
    private static final float ROLE_DISPLAY_EMBOLDEN_LOGICAL_PX = 0.14f;
    private static final LayoutEntry MISSING_LAYOUT = new LayoutEntry(null, 0f, true);

    private final BitmapFont baseFont;
    private final BitmapFontGlyphProvider baseBitmapMetrics;
    private final OriginalGameFontOverrides.FontOverrideSpec spec;
    private final Path fontDir;
    private final Supplier<DynamicGlyphAtlas> atlas;
    private final TtfRasterBackend backend;
    private final boolean victorFamily;
    private final boolean orbitronFamily;
    private final String faceKey;

    private final Object faceLock = new Object();
    private final Int2ObjectOpenHashMap<long[]> faces = new Int2ObjectOpenHashMap<>();
    private final AtomicBoolean warmupStarted = new AtomicBoolean();

    private volatile FontRenderProfile profile;
    private volatile int configRevision;
    private List<FontFaceRef> fontFaces;
    private boolean explicitCjkOverride;
    private float[] calibrationFactors;
    private boolean[] faceMayHaveKerning;
    private volatile boolean anyFaceMayHaveKerning;

    private int currentBucketMillis = TextScaleBuckets.bucketScaleMillis(1.0f);

    private final LayoutEntry[] asciiLayoutCache = new LayoutEntry[ASCII_CACHE_SIZE];
    private final Int2ObjectOpenHashMap<LayoutEntry> layoutCache = new Int2ObjectOpenHashMap<>(256);
    private final Long2IntOpenHashMap kerningCache = new Long2IntOpenHashMap(256);
    private final Long2ObjectOpenHashMap<GlyphMetrics> slotCache = new Long2ObjectOpenHashMap<>(512);
    private int cachedRevision = -1;
    private int slotCacheGeneration = -1;
    private FloatingView floatingView;

    public TtfGlyphProvider(final BitmapFont baseFont,
                            final OriginalGameFontOverrides.FontOverrideSpec spec,
                            final Path fontDir,
                            final DynamicGlyphAtlas atlas) {
        this(baseFont, spec, fontDir, () -> atlas, new NativeTtfRasterBackend(), FontRenderProfile.current());
    }

    TtfGlyphProvider(final BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final DynamicGlyphAtlas atlas,
                     final TtfRasterBackend backend) {
        this(baseFont, spec, fontDir, () -> atlas, backend, FontRenderProfile.current());
    }

    TtfGlyphProvider(final BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final Supplier<DynamicGlyphAtlas> atlas) {
        this(baseFont, spec, fontDir, atlas, new NativeTtfRasterBackend(), FontRenderProfile.current());
    }

    TtfGlyphProvider(final BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final Supplier<DynamicGlyphAtlas> atlas,
                     final TtfRasterBackend backend,
                     final FontRenderProfile initialProfile) {
        this.baseFont = baseFont;
        this.baseBitmapMetrics = new BitmapFontGlyphProvider(baseFont);
        this.spec = spec;
        this.fontDir = fontDir;
        this.atlas = atlas;
        this.backend = backend;
        this.faceKey = spec.normalizedOriginalFontPath();
        this.victorFamily = OriginalGameFontOverrides.isVictorManagedFontPath(faceKey);
        this.orbitronFamily = faceKey.toLowerCase(Locale.ROOT).startsWith("graphics/fonts/orbitron");
        this.profile = initialProfile;
        this.kerningCache.defaultReturnValue(KERNING_MISS_SENTINEL);
        final ResolvedFaceChain chain = resolveFontFaces(spec, fontDir, initialProfile, victorFamily, orbitronFamily);
        applyFaceChainLocked(chain);
    }

    void reload(final FontRenderProfile nextProfile) {
        synchronized (faceLock) {
            final ResolvedFaceChain nextChain = resolveFontFaces(spec, fontDir, nextProfile, victorFamily, orbitronFamily);
            destroyAllFacesLocked();
            this.profile = nextProfile;
            applyFaceChainLocked(nextChain);
            this.configRevision++;
            this.warmupStarted.set(false);
        }
    }

    private void applyFaceChainLocked(final ResolvedFaceChain chain) {
        this.fontFaces = chain.faces();
        this.explicitCjkOverride = chain.explicitCjkOverride();
        final int faceCount = this.fontFaces.size();
        this.calibrationFactors = new float[faceCount];
        Arrays.fill(this.calibrationFactors, -1f);
        this.faceMayHaveKerning = new boolean[faceCount];
        boolean anyKerning = false;
        for (int i = 0; i < faceCount; i++) {
            final boolean mayKern = backend.mayHaveKerning(this.fontFaces.get(i));
            this.faceMayHaveKerning[i] = mayKern;
            anyKerning |= mayKern;
        }
        this.anyFaceMayHaveKerning = anyKerning;
    }

    @Override
    public GlyphMetrics glyph(final int codePoint) {
        final LayoutEntry layout = layoutEntry(codePoint);
        if (layout == null) {
            return null;
        }
        if (layout.blank()) {
            return layout.blankGlyphMetrics();
        }
        return cachedSlotMetrics(codePoint, layout, 0);
    }

    @Override
    public GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
        return strokedGlyphForBucket(codePoint, strokeWidthLogicalPx, currentBucketMillis);
    }

    private GlyphMetrics strokedGlyphForBucket(final int codePoint,
                                               final float strokeWidthLogicalPx,
                                               final int bucketMillis) {
        final LayoutEntry layout = layoutEntry(codePoint);
        if (layout == null || layout.blank()) {
            return null;
        }
        final float bucketScale = bucketMillis / 1000.0f;
        final int strokeBucketMillis = Math.round(
                TextScaleBuckets.quantizeStrokeDevicePx(strokeWidthLogicalPx, bucketScale) * 1000f);
        if (strokeBucketMillis <= 0) {
            return null;
        }
        return cachedSlotMetrics(codePoint, layout, strokeBucketMillis, bucketMillis);
    }

    public BitmapGlyph layoutGlyph(final int codePoint) {
        final LayoutEntry entry = layoutEntry(codePoint);
        return entry == null ? null : entry.bitmapGlyph();
    }

    public FontGlyph layoutKerning(final int prevCodePoint, final int codePoint) {
        final int amount = kerningAmount(prevCodePoint, codePoint);
        if (amount == 0) {
            return null;
        }
        return new FontGlyph() {
            @Override
            public int getId() {
                return amount;
            }
        };
    }

    BitmapGlyph missingGlyphMetrics(final int codePoint) {
        return layoutGlyph(codePoint);
    }

    @Override
    public Integer kerning(final int prevCodePoint, final int codePoint) {
        final int amount = kerningAmount(prevCodePoint, codePoint);
        return amount == 0 ? null : amount;
    }

    @Override
    public int kerningAmount(final int prevCodePoint, final int codePoint) {
        syncRevisionOnMainThread();
        if (!anyFaceMayHaveKerning
                || prevCodePoint <= 0
                || codePoint <= 0
                || isCjkCodePoint(prevCodePoint)
                || isCjkCodePoint(codePoint)) {
            return 0;
        }
        final long key = (((long) prevCodePoint) << 32) | (codePoint & 0xFFFFFFFFL);
        final int cached = kerningCache.get(key);
        if (cached != KERNING_MISS_SENTINEL) {
            return cached;
        }
        final int leftCp = victorFamily ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(prevCodePoint) : prevCodePoint;
        final int rightCp = victorFamily ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(codePoint) : codePoint;
        final int amount;
        synchronized (faceLock) {
            final long[] chain = faceChainForBucketLocked(1000);
            final int leftIdx = faceIndexForGlyphLocked(chain, 1000, leftCp);
            final int rightIdx = faceIndexForGlyphLocked(chain, 1000, rightCp);
            if (leftIdx >= 0 && leftIdx == rightIdx && faceMayHaveKerning[leftIdx]) {
                amount = backend.getKerning(chain[leftIdx], leftCp, rightCp);
            } else {
                amount = 0;
            }
        }
        if (kerningCache.size() >= KERNING_CACHE_MAX) {
            kerningCache.clear();
        }
        kerningCache.put(key, amount);
        return amount;
    }

    @Override
    public int nominalFontSize() {
        return baseBitmapMetrics.nominalFontSize();
    }

    @Override
    public int lineHeight() {
        return baseBitmapMetrics.lineHeight();
    }

    @Override
    public GlyphProvider forScale(final float scale) {
        currentBucketMillis = TextScaleBuckets.bucketScaleMillis(scale * EffectiveScreenScale.current());
        return this;
    }

    @Override
    public long layoutEpoch(final float scale) {
        final int bucketMillis = TextScaleBuckets.bucketScaleMillis(scale * EffectiveScreenScale.current());
        return packLayoutEpoch(configRevision, atlas.get().textureGeneration(), bucketMillis);
    }

    private static long packLayoutEpoch(final int revision, final int atlasGeneration, final int bucketMillis) {
        return (((long) (revision & 0xFFFFFF)) << 40)
                | (((long) (atlasGeneration & 0xFFFFFF)) << 16)
                | (bucketMillis & 0xFFFFL);
    }

    public GlyphProvider floatingTextGlyphs() {
        if (floatingView == null) {
            floatingView = new FloatingView();
        }
        return floatingView;
    }

    NativeGlyphBitmap floatingBitmap(final int cp, final int bucket, final float logicalStroke) {
        final float scale = bucket / 1000f;
        final float stroke = TextScaleBuckets.quantizeStrokeDevicePx(logicalStroke, scale);
        final int rasterCp = victorFamily ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(cp) : cp;
        synchronized (faceLock) {
            final long[] chain = faceChainForBucketLocked(bucket);
            final int faceIdx = faceIndexForGlyphLocked(chain, bucket, rasterCp);
            if (faceIdx < 0) {
                return null;
            }
            return backend.rasterize(chain[faceIdx], rasterCp, baselineForBucket(bucket), stroke);
        }
    }

    @Override
    public void flushPendingUploads() {
        atlas.get().flushDirty();
    }

    @Override
    public boolean usesAtlasTexture() {
        return true;
    }

    @Override
    public boolean synthesizesOutline() {
        return true;
    }

    @Override
    public float currentBucketScale() {
        return currentBucketMillis / 1000.0f;
    }

    @Override
    public float borderStrokeWidthLogicalPx() {
        return profile.outlineWidthPx();
    }

    @Override
    public float borderAlphaScale() {
        return profile.outlineAlphaScale();
    }

    float verticalOffsetPx() {
        return profile.verticalOffsetPx();
    }

    String fontFileName() {
        synchronized (faceLock) {
            return fontFaces.getFirst().path().getFileName().toString();
        }
    }

    float calibratedPixelSize(final Path fontFile, final int bucketMillis) {
        synchronized (faceLock) {
            final Path normalized = fontFile.toAbsolutePath().normalize();
            for (int i = 0; i < fontFaces.size(); i++) {
                if (fontFaces.get(i).path().equals(normalized)) {
                    return computeFacePixelSizeLocked(i, bucketMillis);
                }
            }
            throw new IllegalArgumentException("fontFile 不在 provider 字体链中: " + fontFile);
        }
    }

    public void startWarmup() {
        if (warmupStarted.get() || !warmupStarted.compareAndSet(false, true)) {
            return;
        }
        final int expectedRevision = configRevision;
        Thread.ofVirtual()
                .name("SSOptimizer-FontWarmup-" + faceKey.substring(faceKey.lastIndexOf('/') + 1))
                .start(() -> warmupCommonGlyphs(expectedRevision));
    }

    private void warmupCommonGlyphs(final int expectedRevision) {
        final long startNanos = System.nanoTime();
        try {
            final int bucketMillis = currentBucketMillis;
            final List<Integer> codePoints = collectWarmupCodePoints();
            int rasterized = 0;
            for (int from = 0; from < codePoints.size(); from += WARMUP_BATCH_SIZE) {
                if (configRevision != expectedRevision) {
                    return;
                }
                final int to = Math.min(codePoints.size(), from + WARMUP_BATCH_SIZE);
                rasterized += warmupBatch(codePoints.subList(from, to), bucketMillis, expectedRevision);
            }
            LOGGER.debug("[SSOptimizer] TTF 字形源预热完成: " + faceKey
                    + " glyphs=" + rasterized + "/" + codePoints.size()
                    + " bucket=" + TextScaleBuckets.bucketLabel(bucketMillis)
                    + " elapsed=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos) + "ms");
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] TTF 字形源预热失败（不影响运行，字形将按需栅格化）: " + faceKey, e);
        }
    }

    private List<Integer> collectWarmupCodePoints() {
        final List<Integer> codePoints = new ArrayList<>();
        final BitmapGlyph[] glyphs = baseFont.getGlyphs();
        for (int cp = 0; cp < glyphs.length; cp++) {
            final BitmapGlyph glyph = glyphs[cp];
            if (glyph == null || glyph.getWidth() == 0 || glyph.getHeight() == 0) {
                continue;
            }
            if (!isWarmupCodePoint(cp)) {
                continue;
            }
            codePoints.add(cp);
        }
        return codePoints;
    }

    private static boolean isWarmupCodePoint(final int codePoint) {
        return (codePoint >= 33 && codePoint <= 126 && !OriginalGameFontOverrides.shouldTreatAsSpaceGlyph(codePoint))
                || (codePoint >= 0x2E80 && codePoint <= 0x9FFF)
                || (codePoint >= 0x3000 && codePoint <= 0x303F)
                || (codePoint >= 0xFF00 && codePoint <= 0xFFEF);
    }

    private int warmupBatch(final List<Integer> batch, final int bucketMillis, final int expectedRevision) {
        final int[] rasterCodePoints = new int[batch.size()];
        for (int i = 0; i < batch.size(); i++) {
            final int cp = batch.get(i);
            rasterCodePoints[i] = victorFamily ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(cp) : cp;
        }
        final int baseline = baselineForBucket(bucketMillis);
        final NativeGlyphBitmap[] bitmaps = new NativeGlyphBitmap[batch.size()];
        synchronized (faceLock) {
            if (configRevision != expectedRevision) {
                return 0;
            }
            final long[] chain = faceChainForBucketLocked(bucketMillis);
            final Map<Long, List<Integer>> indicesByFace = new HashMap<>();
            for (int i = 0; i < rasterCodePoints.length; i++) {
                final int faceIdx = faceIndexForGlyphLocked(chain, bucketMillis, rasterCodePoints[i]);
                if (faceIdx >= 0) {
                    indicesByFace.computeIfAbsent(chain[faceIdx], key -> new ArrayList<>()).add(i);
                }
            }
            if (indicesByFace.isEmpty()) {
                return 0;
            }
            for (final Map.Entry<Long, List<Integer>> entry : indicesByFace.entrySet()) {
                final List<Integer> indices = entry.getValue();
                final int[] codePoints = new int[indices.size()];
                for (int i = 0; i < indices.size(); i++) {
                    codePoints[i] = rasterCodePoints[indices.get(i)];
                }
                final NativeGlyphBitmap[] partial =
                        backend.rasterizeBatch(entry.getKey(), codePoints, baseline, 0f);
                if (partial == null) {
                    LOGGER.warn("[SSOptimizer] TTF 预热批量栅格化失败: " + faceKey + " bucket=" + bucketMillis);
                    continue;
                }
                for (int i = 0; i < indices.size(); i++) {
                    bitmaps[indices.get(i)] = partial[i];
                }
            }
            if (configRevision != expectedRevision) {
                return 0;
            }
            int stored = 0;
            final DynamicGlyphAtlas targetAtlas = atlas.get();
            for (int i = 0; i < batch.size(); i++) {
                final NativeGlyphBitmap bitmap = bitmaps[i];
                if (bitmap == null || !bitmap.hasImage()) {
                    continue;
                }
                final GlyphSlot slot = targetAtlas.request(faceKey, bucketMillis, 0, batch.get(i), baseline,
                        (cp, bl, stroke) -> bitmap);
                if (slot != null) {
                    stored++;
                }
            }
            return stored;
        }
    }

    private void syncRevisionOnMainThread() {
        final int revision = configRevision;
        if (cachedRevision != revision) {
            Arrays.fill(asciiLayoutCache, null);
            layoutCache.clear();
            kerningCache.clear();
            slotCache.clear();
            cachedRevision = revision;
            slotCacheGeneration = -1;
        }
    }

    private LayoutEntry layoutEntry(final int codePoint) {
        if (!Character.isValidCodePoint(codePoint)
                || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)) {
            return null;
        }
        syncRevisionOnMainThread();
        if (codePoint < ASCII_CACHE_SIZE) {
            final LayoutEntry cached = asciiLayoutCache[codePoint];
            if (cached != null) {
                return cached == MISSING_LAYOUT ? null : cached;
            }
            final LayoutEntry computed = computeLayoutEntry(codePoint);
            asciiLayoutCache[codePoint] = computed == null ? MISSING_LAYOUT : computed;
            return computed;
        }
        final LayoutEntry cached = layoutCache.get(codePoint);
        if (cached != null) {
            return cached == MISSING_LAYOUT ? null : cached;
        }
        final LayoutEntry computed = computeLayoutEntry(codePoint);
        if (layoutCache.size() >= SLOT_CACHE_MAX) {
            layoutCache.clear();
        }
        layoutCache.put(codePoint, computed == null ? MISSING_LAYOUT : computed);
        return computed;
    }

    private LayoutEntry computeLayoutEntry(final int codePoint) {
        if (OriginalGameFontOverrides.shouldTreatAsSpaceGlyph(codePoint)) {
            final float spaceAdvance = resolveSpaceAdvance();
            final BitmapGlyph glyph = createLayoutBitmapGlyph(codePoint, 0, 0, 0, 0, Math.round(spaceAdvance));
            return LayoutEntry.blank(glyph, spaceAdvance);
        }
        final BitmapGlyph original = baseFont.getGlyph(codePoint);
        if (OriginalGameFontOverrides.shouldPreserveControlGlyph(codePoint)) {
            if (original == null) {
                return null;
            }
            final float advance = original.getXOffset() + original.getXAdvance();
            return LayoutEntry.blank(original, advance);
        }
        if (original != null
                && !Character.isIdeographic(codePoint)
                && codePoint != SPACE_CODE_POINT
                && OriginalGameFontOverrides.shouldPreserveSourceSpecialGlyph(original.getWidth(), original.getHeight())) {
            final float advance = original.getXOffset() + original.getXAdvance();
            return LayoutEntry.blank(original, advance);
        }

        final int rasterCp = victorFamily ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(codePoint) : codePoint;
        final NativeGlyphMetrics measured;
        final FontRenderProfile activeProfile;
        synchronized (faceLock) {
            activeProfile = this.profile;
            final long[] chain = faceChainForBucketLocked(1000);
            final int faceIdx = faceIndexForGlyphLocked(chain, 1000, rasterCp);
            if (faceIdx < 0) {
                return null;
            }
            measured = backend.measureGlyph(chain[faceIdx], rasterCp, baseFont.getBase());
        }
        if (measured == null) {
            return null;
        }

        final int letterSpacingPx = Math.round(activeProfile.letterSpacingPx());
        final float verticalOffset = activeProfile.verticalOffsetPx();
        final int logicalAdvance = Math.max(1, measured.xAdvance() + letterSpacingPx);
        final int encodedXAdvance = logicalAdvance - measured.xOffset();
        final int layoutBearingY = Math.round(measured.yOffset() + verticalOffset);
        final BitmapGlyph layoutGlyph = createLayoutBitmapGlyph(
                codePoint,
                measured.width(),
                measured.height(),
                measured.xOffset(),
                layoutBearingY,
                encodedXAdvance
        );
        if (measured.width() <= 0 || measured.height() <= 0) {
            return LayoutEntry.blank(layoutGlyph, logicalAdvance);
        }
        return LayoutEntry.visible(layoutGlyph, logicalAdvance);
    }

    private float resolveSpaceAdvance() {
        final LayoutEntry space = asciiLayoutCache[SPACE_CODE_POINT];
        if (space != null && space != MISSING_LAYOUT) {
            return space.logicalAdvance();
        }
        final NativeGlyphMetrics measured;
        final FontRenderProfile activeProfile;
        synchronized (faceLock) {
            activeProfile = this.profile;
            final long[] chain = faceChainForBucketLocked(1000);
            final int faceIdx = faceIndexForGlyphLocked(chain, 1000, SPACE_CODE_POINT);
            measured = faceIdx >= 0 ? backend.measureGlyph(chain[faceIdx], SPACE_CODE_POINT, baseFont.getBase()) : null;
        }
        if (measured != null && measured.xAdvance() > 0) {
            return Math.max(1, measured.xAdvance() + Math.round(activeProfile.letterSpacingPx()));
        }
        final GlyphMetrics fallbackSpace = baseBitmapMetrics.glyph(SPACE_CODE_POINT);
        return fallbackSpace != null ? Math.max(1.0f, fallbackSpace.xOffset() + fallbackSpace.xAdvance()) : 4.0f;
    }

    private static BitmapGlyph createLayoutBitmapGlyph(final int codePoint,
                                                       final int width,
                                                       final int height,
                                                       final int xOffset,
                                                       final int bearingY,
                                                       final int encodedXAdvance) {
        final BitmapGlyph glyph = new BitmapGlyph();
        glyph.setGlyphId(codePoint);
        glyph.setWidth(Math.max(0, width));
        glyph.setHeight(Math.max(0, height));
        glyph.setXOffset(xOffset);
        glyph.setBearingY(bearingY);
        glyph.setXAdvance(encodedXAdvance);
        return glyph;
    }

    private GlyphMetrics cachedSlotMetrics(final int rasterCodePoint,
                                           final LayoutEntry layout,
                                           final int strokeBucketMillis) {
        return cachedSlotMetrics(rasterCodePoint, layout, strokeBucketMillis, currentBucketMillis);
    }

    private GlyphMetrics cachedSlotMetrics(final int rasterCodePoint,
                                           final LayoutEntry layout,
                                           final int strokeBucketMillis,
                                           final int bucket) {
        syncRevisionOnMainThread();
        final int generation = atlas.get().textureGeneration();
        if (generation != slotCacheGeneration) {
            slotCache.clear();
            slotCacheGeneration = generation;
        }
        final long key = ((long) bucket << 41)
                | ((long) strokeBucketMillis << 21) | (rasterCodePoint & 0x1FFFFFL);
        final GlyphMetrics cached = slotCache.get(key);
        if (cached != null) {
            return cached;
        }
        final GlyphSlot slot = requestSlot(rasterCodePoint, strokeBucketMillis, bucket);
        if (slot == null) {
            return null;
        }
        final GlyphMetrics result = slotMetrics(layout, slot, bucket / 1000f, profile.verticalOffsetPx());
        if (result.textureId() != 0) {
            if (slotCache.size() >= SLOT_CACHE_MAX) {
                slotCache.clear();
            }
            slotCache.put(key, result);
        }
        return result;
    }

    private GlyphSlot requestSlot(final int rasterCodePoint,
                                  final int strokeBucketMillis,
                                  final int bucket) {
        final int baseline = baselineForBucket(bucket);
        synchronized (faceLock) {
            final long[] chain = faceChainForBucketLocked(bucket);
            return atlas.get().request(faceKey, bucket, strokeBucketMillis, rasterCodePoint, baseline,
                    (cp, bl, stroke) -> {
                        final int rasterCp = victorFamily
                                ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(cp)
                                : cp;
                        final int faceIdx = faceIndexForGlyphLocked(chain, bucket, rasterCp);
                        if (faceIdx < 0) {
                            return null;
                        }
                        return backend.rasterize(chain[faceIdx], rasterCp, bl, stroke);
                    });
        }
    }

    private long[] faceChainForBucketLocked(final int bucketMillis) {
        long[] chain = faces.get(bucketMillis);
        if (chain == null) {
            chain = new long[fontFaces.size()];
            Arrays.fill(chain, -1L);
            faces.put(bucketMillis, chain);
        }
        return chain;
    }

    private long faceAtLocked(final long[] chain, final int index, final int bucketMillis) {
        long face = chain[index];
        if (face == -1L) {
            final float pixelSize = computeFacePixelSizeLocked(index, bucketMillis);
            final FontFaceRef ref = fontFaces.get(index);
            final float logicalWeight = Math.max(0.0f,
                    profile.weightPx() + roleEmboldenLogicalPx(faceKey, ref.path()));
            final float emboldenDevicePx = logicalWeight * (bucketMillis / 1000.0f);
            face = backend.createFace(ref, pixelSize, profile.gamma(), emboldenDevicePx);
            chain[index] = face;
        }
        return face;
    }

    private float computeFacePixelSizeLocked(final int index, final int bucketMillis) {
        final FontFaceRef ref = fontFaces.get(index);
        final float userScale;
        if (victorFamily) {
            userScale = profile.smallSizeScale();
        } else if (ref.cjkRole()) {
            userScale = profile.sizeScale() * profile.cjkSizeScale();
        } else {
            userScale = profile.sizeScale();
        }
        return Math.max(1f, nominalFontSize() * calibrationFactorLocked(index) * userScale * (bucketMillis / 1000.0f));
    }

    private int faceIndexForGlyphLocked(final long[] chain, final int bucketMillis, final int codePoint) {
        if (explicitCjkOverride && isCjkCodePoint(codePoint)) {
            for (int i = 0; i < chain.length; i++) {
                if (!fontFaces.get(i).cjkRole()) {
                    continue;
                }
                final long face = faceAtLocked(chain, i, bucketMillis);
                if (face != 0L && backend.hasGlyph(face, codePoint)) {
                    return i;
                }
            }
        }
        for (int i = 0; i < chain.length; i++) {
            final long face = faceAtLocked(chain, i, bucketMillis);
            if (face != 0L && backend.hasGlyph(face, codePoint)) {
                return i;
            }
        }
        return -1;
    }

    private float calibrationFactorLocked(final int index) {
        final float cached = calibrationFactors[index];
        if (cached > 0f) {
            return cached;
        }
        float factor = 1f;
        final FontFaceRef ref = fontFaces.get(index);
        final float nominal = nominalFontSize();
        final long probe = backend.createFace(ref, nominal, 1.0f, 0.0f);
        if (probe == 0L) {
            LOGGER.warn("[SSOptimizer] TTF 校准探针 face 创建失败，按因子 1.0 处理: "
                    + ref.path() + " face=" + faceKey);
        } else {
            try {
                factor = ref.cjkRole()
                        ? cjkCalibrationFactorLocked(probe)
                        : primaryCalibrationFactorLocked(probe);
                if (factor != 1f) {
                    LOGGER.debug("[SSOptimizer] TTF 运行期校准: " + ref.path().getFileName()
                            + " face=" + faceKey + " factor=" + factor);
                }
            } finally {
                backend.destroyFace(probe);
            }
        }
        calibrationFactors[index] = factor;
        return factor;
    }

    private float primaryCalibrationFactorLocked(final long probe) {
        final float fntAvg = averageFntAdvance(OriginalGameFontOverrides.PRIMARY_ADVANCE_SAMPLE);
        final float nativeAvg = averageProbeAdvance(probe, OriginalGameFontOverrides.PRIMARY_ADVANCE_SAMPLE);
        if (fntAvg <= 0f || nativeAvg <= 0f) {
            return 1f;
        }
        final float raw = fntAvg / nativeAvg;
        if (Math.abs(raw - 1.0f) < 0.02f) {
            return 1f;
        }
        return Math.max(OriginalGameFontOverrides.MIN_PRIMARY_ADVANCE_SCALE,
                Math.min(OriginalGameFontOverrides.MAX_PRIMARY_ADVANCE_SCALE, raw));
    }

    private float cjkCalibrationFactorLocked(final long probe) {
        final float fntHeight = averageFntHeight(OriginalGameFontOverrides.FALLBACK_VISUAL_SAMPLE);
        final float nativeHeight = averageProbeHeight(probe, OriginalGameFontOverrides.FALLBACK_VISUAL_SAMPLE);
        if (fntHeight > 0f && nativeHeight > 0f) {
            final float raw = fntHeight / nativeHeight;
            final float lineHeightCap = lineHeight() > 0 && nominalFontSize() > 0
                    ? Math.max(1.0f, (lineHeight() * 1.04f) / nominalFontSize())
                    : MAX_CJK_VISUAL_SCALE;
            final float upper = Math.min(MAX_CJK_VISUAL_SCALE, lineHeightCap);
            final float clamped = Math.max(MIN_CJK_VISUAL_SCALE, Math.min(upper, raw));
            return Math.abs(clamped - 1.0f) < 0.02f ? 1f : clamped;
        }
        final float fntFallbackAvg = averageFntAdvance(OriginalGameFontOverrides.FALLBACK_VISUAL_SAMPLE);
        final float nativeFallbackAvg = averageProbeAdvance(probe, OriginalGameFontOverrides.FALLBACK_VISUAL_SAMPLE);
        if (fntFallbackAvg <= 0f || nativeFallbackAvg <= 0f) {
            return 1f;
        }
        final float raw = fntFallbackAvg / nativeFallbackAvg;
        final float clamped = Math.max(MIN_CJK_VISUAL_SCALE, Math.min(MAX_CJK_VISUAL_SCALE, raw));
        return Math.abs(clamped - 1.0f) < 0.02f ? 1f : clamped;
    }

    private float averageFntAdvance(final String sample) {
        float sum = 0f;
        int count = 0;
        for (final int cp : sample.codePoints().toArray()) {
            final GlyphMetrics gm = baseBitmapMetrics.glyph(cp);
            if (gm == null || gm.xAdvance() <= 0f) {
                continue;
            }
            sum += gm.xOffset() + gm.xAdvance();
            count++;
        }
        return count == 0 ? 0f : sum / count;
    }

    private float averageFntHeight(final String sample) {
        float sum = 0f;
        int count = 0;
        for (final int cp : sample.codePoints().toArray()) {
            final GlyphMetrics gm = baseBitmapMetrics.glyph(cp);
            if (gm == null || gm.height() <= 1f) {
                continue;
            }
            sum += gm.height();
            count++;
        }
        return count == 0 ? 0f : sum / count;
    }

    private float averageProbeAdvance(final long face, final String sample) {
        float sum = 0f;
        int count = 0;
        for (final int cp : sample.codePoints().toArray()) {
            if (!backend.hasGlyph(face, cp)) {
                continue;
            }
            final NativeGlyphMetrics measured = backend.measureGlyph(face, cp, baseFont.getBase());
            final float advance = measured != null ? measured.xAdvance() : backend.probeAdvance(face, cp);
            if (advance <= 0f) {
                continue;
            }
            sum += advance;
            count++;
        }
        return count == 0 ? 0f : sum / count;
    }

    private float averageProbeHeight(final long face, final String sample) {
        float sum = 0f;
        int count = 0;
        for (final int cp : sample.codePoints().toArray()) {
            if (!backend.hasGlyph(face, cp)) {
                continue;
            }
            final NativeGlyphMetrics measured = backend.measureGlyph(face, cp, baseFont.getBase());
            if (measured == null || measured.height() <= 1) {
                continue;
            }
            sum += measured.height();
            count++;
        }
        return count == 0 ? 0f : sum / count;
    }

    private void destroyAllFacesLocked() {
        for (final long[] chain : faces.values()) {
            for (final long handle : chain) {
                if (handle > 0L) {
                    backend.destroyFace(handle);
                }
            }
        }
        faces.clear();
    }

    private int baselineForBucket(final int bucketMillis) {
        return Math.round(baseFont.getBase() * (bucketMillis / 1000.0f));
    }

    private static GlyphMetrics slotMetrics(final LayoutEntry layout,
                                            final GlyphSlot slot,
                                            final float bucketScale,
                                            final float verticalOffsetPx) {
        final float invBucket = 1.0f / bucketScale;
        final float xOffset = slot.originX() * invBucket;
        final float logicalAdvance = layout.logicalAdvance();
        return new GlyphMetrics(
                xOffset,
                logicalAdvance - xOffset,
                slot.originY() * invBucket + verticalOffsetPx,
                slot.width() * invBucket,
                slot.height() * invBucket,
                slot.texX(), slot.texY(), slot.texWidth(), slot.texHeight(),
                slot.textureId());
    }

    static float roleEmboldenLogicalPx(final String normalizedFaceKey, final Path fontPath) {
        if (normalizedFaceKey == null || normalizedFaceKey.isEmpty()) {
            return 0.0f;
        }
        final String key = normalizedFaceKey.toLowerCase(Locale.ROOT);
        final float targetWeight;
        final boolean displayTier;
        if (key.endsWith("bold.fnt")) {
            targetWeight = ROLE_BOLD_EMBOLDEN_LOGICAL_PX;
            displayTier = false;
        } else if (isDisplayWeightFace(key)) {
            targetWeight = ROLE_DISPLAY_EMBOLDEN_LOGICAL_PX;
            displayTier = true;
        } else {
            return 0.0f;
        }
        final Path fileNamePath = fontPath != null ? fontPath.getFileName() : null;
        if (fileNamePath != null) {
            final String fileName = fileNamePath.toString().toLowerCase(Locale.ROOT);
            if (isHeavyFontFileName(fileName)) {
                return 0.0f;
            }
            if (displayTier && isMediumOrSemiBoldFontFileName(fileName)) {
                return 0.0f;
            }
        }
        return targetWeight;
    }

    private static boolean isDisplayWeightFace(final String lowerFaceKey) {
        return lowerFaceKey.equals("graphics/fonts/orbitron20aa.fnt")
                || lowerFaceKey.equals("graphics/fonts/orbitron24aa.fnt")
                || lowerFaceKey.equals("graphics/fonts/insignia21ltaa.fnt")
                || lowerFaceKey.equals("graphics/fonts/insignia25ltaa.fnt");
    }

    private static boolean isHeavyFontFileName(final String lowerFileName) {
        return (lowerFileName.contains("bold")
                && !lowerFileName.contains("semibold")
                && !lowerFileName.contains("demibold"))
                || lowerFileName.contains("black")
                || lowerFileName.contains("heavy");
    }

    private static boolean isMediumOrSemiBoldFontFileName(final String lowerFileName) {
        return lowerFileName.contains("semibold")
                || lowerFileName.contains("demibold")
                || lowerFileName.contains("medium");
    }

    static boolean isCjkCodePoint(final int codePoint) {
        if (Character.isIdeographic(codePoint)) {
            return true;
        }
        return (codePoint >= 0x2E80 && codePoint <= 0x9FFF)
                || (codePoint >= 0x3000 && codePoint <= 0x30FF)
                || (codePoint >= 0xAC00 && codePoint <= 0xD7AF)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF)
                || (codePoint >= 0xFE30 && codePoint <= 0xFE4F)
                || (codePoint >= 0xFF00 && codePoint <= 0xFFEF)
                || codePoint == 0x2014
                || (codePoint >= 0x2018 && codePoint <= 0x201F)
                || codePoint == 0x2026;
    }

    static ResolvedFaceChain resolveFontFaces(final OriginalGameFontOverrides.FontOverrideSpec spec,
                                              final Path fontDir,
                                              final FontRenderProfile profile,
                                              final boolean victorFamily,
                                              final boolean orbitronFamily) {
        final List<FontFaceRef> resolved = new ArrayList<>();
        final String primaryOverrideId;
        if (victorFamily) {
            primaryOverrideId = profile.monoFontId();
        } else if (orbitronFamily) {
            primaryOverrideId = !FontLibraryImpl.isDefaultFontId(profile.titleFontId())
                    ? profile.titleFontId()
                    : profile.uiFontId();
        } else {
            primaryOverrideId = profile.uiFontId();
        }

        if (!FontLibraryImpl.isDefaultFontId(primaryOverrideId)) {
            final FontFaceRef customPrimary = FontLibraryImpl.resolveFaceRef(primaryOverrideId, fontDir, false);
            if (customPrimary != null) {
                addFaceUnique(resolved, customPrimary);
            }
        }
        for (final String candidate : spec.primaryFontCandidates()) {
            final Path path = spec.resolveCandidate(fontDir, candidate);
            if (Files.isRegularFile(path)) {
                addFaceUnique(resolved, new FontFaceRef(path, 0, false));
                break;
            }
        }

        boolean explicitCjkOverride = false;
        if (!FontLibraryImpl.isDefaultFontId(profile.cjkFontId())) {
            final FontFaceRef customCjk = FontLibraryImpl.resolveFaceRef(profile.cjkFontId(), fontDir, true);
            if (customCjk != null) {
                explicitCjkOverride = true;
                addFaceUnique(resolved, customCjk);
            }
        }
        for (final String candidate : spec.fallbackFontCandidates()) {
            final Path path = spec.resolveCandidate(fontDir, candidate);
            if (Files.isRegularFile(path)) {
                addFaceUnique(resolved, new FontFaceRef(path, 0, true));
            }
        }

        if (resolved.isEmpty()) {
            throw new IllegalStateException("[SSOptimizer] TTF 字形源找不到字体文件: spec="
                    + spec.normalizedOriginalFontPath() + " fontDir=" + fontDir
                    + " candidates=" + spec.allFontCandidates());
        }
        return new ResolvedFaceChain(List.copyOf(resolved), explicitCjkOverride);
    }

    private static void addFaceUnique(final List<FontFaceRef> list, final FontFaceRef candidate) {
        for (final FontFaceRef existing : list) {
            if (existing.sameFace(candidate)) {
                return;
            }
        }
        list.add(candidate);
    }

    record ResolvedFaceChain(List<FontFaceRef> faces, boolean explicitCjkOverride) {
    }

    private record LayoutEntry(BitmapGlyph bitmapGlyph,
                               float logicalAdvance,
                               boolean blank) {
        static LayoutEntry blank(final BitmapGlyph glyph, final float logicalAdvance) {
            return new LayoutEntry(glyph, logicalAdvance, true);
        }

        static LayoutEntry visible(final BitmapGlyph glyph, final float logicalAdvance) {
            return new LayoutEntry(glyph, logicalAdvance, false);
        }

        GlyphMetrics blankGlyphMetrics() {
            return new GlyphMetrics(0f, logicalAdvance, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0);
        }
    }

    /** 飘字视图使用 3 档粗桶与顶点缩放直接复用共享页 DynamicGlyphAtlas，禁用像素网格吸附以保证平滑平移。 */
    private final class FloatingView implements OutlineGlyphProvider {
        private int bucket = 1000;

        @Override
        public GlyphProvider forScale(final float scale) {
            bucket = TextScaleBuckets.floatingBucketScaleMillis(scale * EffectiveScreenScale.current());
            return this;
        }

        @Override
        public long layoutEpoch(final float scale) {
            final int floatingBucket = TextScaleBuckets.floatingBucketScaleMillis(scale * EffectiveScreenScale.current());
            return packLayoutEpoch(configRevision, atlas.get().textureGeneration(), floatingBucket);
        }

        @Override
        public GlyphMetrics glyph(final int cp) {
            final LayoutEntry layout = layoutEntry(cp);
            if (layout == null) {
                return null;
            }
            if (layout.blank()) {
                return layout.blankGlyphMetrics();
            }
            return cachedSlotMetrics(cp, layout, 0, bucket);
        }

        @Override
        public GlyphMetrics strokedGlyph(final int cp, final float stroke) {
            return strokedGlyphForBucket(cp, stroke, bucket);
        }

        @Override
        public Integer kerning(final int prev, final int cp) {
            return TtfGlyphProvider.this.kerning(prev, cp);
        }

        @Override
        public int kerningAmount(final int prev, final int cp) {
            return TtfGlyphProvider.this.kerningAmount(prev, cp);
        }

        @Override
        public int nominalFontSize() {
            return TtfGlyphProvider.this.nominalFontSize();
        }

        @Override
        public int lineHeight() {
            return TtfGlyphProvider.this.lineHeight();
        }

        @Override
        public boolean synthesizesOutline() {
            return true;
        }

        @Override
        public boolean snapToDeviceGrid() {
            return false;
        }

        @Override
        public boolean usesAtlasTexture() {
            return true;
        }

        @Override
        public float currentBucketScale() {
            return bucket / 1000f;
        }

        @Override
        public float borderStrokeWidthLogicalPx() {
            return TtfGlyphProvider.this.borderStrokeWidthLogicalPx();
        }

        @Override
        public float borderAlphaScale() {
            return TtfGlyphProvider.this.borderAlphaScale();
        }

        @Override
        public void flushPendingUploads() {
            atlas.get().flushDirty();
        }
    }

    /** 所有后端调用必须由调用方在 faceLock 内串行化。 */
    interface TtfRasterBackend {
        long createFace(Path fontFile, float pixelSize);

        default long createFace(final FontFaceRef ref,
                                final float pixelSize,
                                final float gamma,
                                final float emboldenPx) {
            return createFace(ref.path(), pixelSize);
        }

        default boolean mayHaveKerning(final FontFaceRef ref) {
            return true;
        }

        boolean hasGlyph(long face, int codePoint);

        default NativeGlyphMetrics measureGlyph(final long face, final int codePoint, final int baseline) {
            final NativeGlyphBitmap bitmap = rasterize(face, codePoint, baseline, 0f);
            if (bitmap == null) {
                return null;
            }
            return new NativeGlyphMetrics(
                    bitmap.width(), bitmap.height(), bitmap.xOffset(), bitmap.yOffset(), bitmap.xAdvance());
        }

        default int getKerning(final long face, final int leftCodePoint, final int rightCodePoint) {
            return 0;
        }

        float probeAdvance(long face, int codePoint);

        NativeGlyphBitmap rasterize(long face, int codePoint, int baseline, float strokeWidthPx);

        NativeGlyphBitmap[] rasterizeBatch(long face, int[] codePoints, int baseline, float strokeWidthPx);

        void destroyFace(long face);
    }

    private static final class NativeTtfRasterBackend implements TtfRasterBackend {
        @Override
        public long createFace(final Path fontFile, final float pixelSize) {
            return NativeFontRasterizer.createFace(fontFile, pixelSize, true);
        }

        @Override
        public long createFace(final FontFaceRef ref,
                               final float pixelSize,
                               final float gamma,
                               final float emboldenPx) {
            return NativeFontRasterizer.createFace(ref.path(), ref.faceIndex(), pixelSize, true, gamma, emboldenPx);
        }

        @Override
        public boolean mayHaveKerning(final FontFaceRef ref) {
            return SfntKerningTable.mayHaveKernTable(ref.path(), ref.faceIndex());
        }

        @Override
        public boolean hasGlyph(final long face, final int codePoint) {
            return NativeFontRasterizer.hasGlyph(face, codePoint);
        }

        @Override
        public NativeGlyphMetrics measureGlyph(final long face, final int codePoint, final int baseline) {
            return NativeFontRasterizer.measureGlyph(face, codePoint, baseline);
        }

        @Override
        public int getKerning(final long face, final int leftCodePoint, final int rightCodePoint) {
            return NativeFontRasterizer.getKerning(face, leftCodePoint, rightCodePoint);
        }

        @Override
        public float probeAdvance(final long face, final int codePoint) {
            final NativeGlyphMetrics measured = NativeFontRasterizer.measureGlyph(face, codePoint, 0);
            return measured == null ? 0f : measured.xAdvance();
        }

        @Override
        public NativeGlyphBitmap rasterize(final long face, final int codePoint,
                                           final int baseline, final float strokeWidthPx) {
            return strokeWidthPx > 0f
                    ? NativeFontRasterizer.rasterizeGlyphStroked(face, codePoint, baseline, strokeWidthPx)
                    : NativeFontRasterizer.rasterizeGlyph(face, codePoint, baseline);
        }

        @Override
        public NativeGlyphBitmap[] rasterizeBatch(final long face, final int[] codePoints,
                                                  final int baseline, final float strokeWidthPx) {
            return NativeFontRasterizer.rasterizeGlyphs(face, codePoints, baseline, strokeWidthPx);
        }

        @Override
        public void destroyFace(final long face) {
            NativeFontRasterizer.destroyFace(face);
        }
    }
}
