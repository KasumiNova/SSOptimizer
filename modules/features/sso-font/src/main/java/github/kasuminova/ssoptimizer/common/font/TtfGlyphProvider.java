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
import org.jspecify.annotations.Nullable;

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
import java.util.function.Function;
import java.util.function.Supplier;

public final class TtfGlyphProvider implements OutlineGlyphProvider {

    private static final Logger LOGGER = Logger.getLogger(TtfGlyphProvider.class);

    private static final int WARMUP_BATCH_SIZE        = 256;
    private static final int ASCII_CACHE_SIZE         = 128;
    private static final int SLOT_CACHE_MAX           = 4096;
    private static final int KERNING_CACHE_MAX        = 4096;
    private static final int MAX_CACHED_SCALE_BUCKETS = 32;

    private static final int SPACE_CODE_POINT      = 32;
    private static final int KERNING_MISS_SENTINEL = Integer.MIN_VALUE;
    private static final int RASTER_BASELINE       = 0;

    private static final int IDEOGRAPHIC_SPACE_CODE_POINT = 0x3000;
    private static final int REFERENCE_CJK_CODE_POINT     = 0x6C49;

    private static final float  PROBE_PIXEL_SIZE      = 64.0f;
    private static final String PRIMARY_HEIGHT_SAMPLE = "HNMUI";
    private static final String CJK_HEIGHT_SAMPLE     = "汉界测港";

    private static final float MIN_PRIMARY_VISUAL_SCALE    = 0.76f;
    private static final float MAX_PRIMARY_VISUAL_SCALE    = 1.18f;
    private static final float MIN_VICTOR_PRIMARY_SCALE    = 0.85f;
    private static final float MAX_VICTOR_PRIMARY_SCALE    = 1.15f;
    private static final float MIN_CJK_VISUAL_SCALE        = 0.76f;
    private static final float MAX_CJK_VISUAL_SCALE        = 1.30f;
    private static final float LARGE_TIER_BASE_SCALE       = 0.90f;
    private static final float VICTOR_PRIMARY_LINE_RATIO   = 0.78f;
    private static final float VICTOR_CJK_LINE_RATIO       = 0.96f;
    private static final float STANDARD_CJK_LINE_CAP_RATIO = 0.90f;
    private static final float STANDARD_CJK_CAP_RATIO      = 1.32f;
    private static final float CALIBRATION_DEADBAND        = 0.02f;
    private static final float DEFAULT_SPACE_ADVANCE_RATIO = 0.28f;

    private static final float ROLE_BOLD_EMBOLDEN_LOGICAL_PX    = 0.28f;
    private static final float ROLE_DISPLAY_EMBOLDEN_LOGICAL_PX = 0.14f;

    private static final LayoutEntry MISSING_LAYOUT = new LayoutEntry(null, 0f, true);

    private final @Nullable BitmapFont baseFont;

    private final FntSpecialGlyphMap specialGlyphs;
    private final TtfRasterBackend   backend;

    private final OriginalGameFontOverrides.FontOverrideSpec spec;
    private final Function<Boolean, DynamicGlyphAtlas>       atlasSelector;
    private final OriginalGameFontOverrides.FontSizeTier     sizeTier;

    private final Path    fontDir;
    private final boolean victorFamily;
    private final String  faceKey;

    private final Object faceLock = new Object();

    private final Int2ObjectOpenHashMap<long[]> faces = new Int2ObjectOpenHashMap<>();

    private final AtomicBoolean warmupStarted = new AtomicBoolean();

    private volatile FontRenderProfile.RenderStyle roleStyle;

    private volatile FontRenderProfile profile;

    private volatile @Nullable DynamicGlyphAtlas cachedAtlas;

    private volatile int configRevision;

    private List<FontFaceRef> fontFaces;
    private float[]           calibrationFactors;
    private boolean[]         faceMayHaveKerning;
    private volatile boolean  anyFaceMayHaveKerning;

    private volatile int currentBucketMillis = TextScaleBuckets.bucketScaleMillis(1.0f);
    private float        currentDeviceScale  = 1.0f;

    private final @Nullable LayoutEntry[] asciiLayoutCache = new @Nullable LayoutEntry[ASCII_CACHE_SIZE];

    private final Long2IntOpenHashMap kerningCache = new Long2IntOpenHashMap(256);

    private final Int2ObjectOpenHashMap<LayoutEntry>   layoutCache = new Int2ObjectOpenHashMap<>(256);
    private final Long2ObjectOpenHashMap<GlyphMetrics> slotCache   = new Long2ObjectOpenHashMap<>(512);

    private int cachedRevision      = -1;
    private int slotCacheGeneration = -1;

    private @Nullable FloatingView floatingView;

    public TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                            final OriginalGameFontOverrides.FontOverrideSpec spec,
                            final Path fontDir,
                            final DynamicGlyphAtlas atlas) {
        this(baseFont, spec, fontDir, () -> atlas, new NativeTtfRasterBackend(), FontRenderProfile.current());
    }

    TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final DynamicGlyphAtlas atlas,
                     final TtfRasterBackend backend) {
        this(baseFont, spec, fontDir, () -> atlas, backend, FontRenderProfile.current());
    }

    TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final Supplier<DynamicGlyphAtlas> atlas) {
        this(baseFont, spec, fontDir, atlas, new NativeTtfRasterBackend(), FontRenderProfile.current());
    }

    TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final Function<Boolean, DynamicGlyphAtlas> atlasSelector,
                     final FontRenderProfile initialProfile) {
        this(baseFont, spec, fontDir, atlasSelector, new NativeTtfRasterBackend(), initialProfile);
    }

    TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final Supplier<DynamicGlyphAtlas> atlas,
                     final FontRenderProfile initialProfile) {
        this(baseFont, spec, fontDir, ignored -> atlas.get(), new NativeTtfRasterBackend(), initialProfile);
    }

    TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                     final OriginalGameFontOverrides.FontOverrideSpec spec,
                     final Path fontDir,
                     final Supplier<DynamicGlyphAtlas> atlas,
                     final TtfRasterBackend backend,
                     final FontRenderProfile initialProfile) {
        this(baseFont, spec, fontDir, ignored -> atlas.get(), backend, initialProfile);
    }

    private TtfGlyphProvider(final @Nullable BitmapFont baseFont,
                             final OriginalGameFontOverrides.FontOverrideSpec spec,
                             final Path fontDir,
                             final Function<Boolean, DynamicGlyphAtlas> atlasSelector,
                             final TtfRasterBackend backend,
                             final FontRenderProfile initialProfile) {
        this.baseFont = baseFont;
        this.specialGlyphs = FntSpecialGlyphMap.extract(baseFont);
        this.spec = spec;
        this.fontDir = fontDir;
        this.atlasSelector = atlasSelector;
        this.backend = backend;
        this.faceKey = spec.normalizedOriginalFontPath();
        this.sizeTier = spec.sizeTier();
        this.victorFamily = spec.family() == OriginalGameFontOverrides.FontFamily.VICTOR;
        this.profile = initialProfile;
        this.roleStyle = initialProfile.styleFor(spec.role());
        this.kerningCache.defaultReturnValue(KERNING_MISS_SENTINEL);
        final List<FontFaceRef> chain = resolveFontFaces(spec, fontDir, initialProfile);
        applyFaceChainLocked(chain);
    }

    private DynamicGlyphAtlas activeAtlas() {
        DynamicGlyphAtlas atlas = cachedAtlas;
        if (atlas != null) {
            return atlas;
        }
        synchronized (faceLock) {
            atlas = cachedAtlas;
            if (atlas == null) {
                atlas = atlasSelector.apply(roleStyle.useNearestFilter());
                cachedAtlas = atlas;
            }
            return atlas;
        }
    }

    void reload(final FontRenderProfile nextProfile) {
        synchronized (faceLock) {
            final List<FontFaceRef> nextChain = resolveFontFaces(spec, fontDir, nextProfile);
            destroyAllFacesLocked();
            this.profile = nextProfile;
            this.roleStyle = nextProfile.styleFor(spec.role());
            this.cachedAtlas = null;
            applyFaceChainLocked(nextChain);
            this.configRevision++;
            this.warmupStarted.set(false);
        }
    }

    private void applyFaceChainLocked(final List<FontFaceRef> chain) {
        this.fontFaces = chain;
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
    public @Nullable GlyphMetrics glyph(final int codePoint) {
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
    public @Nullable GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
        return strokedGlyphForBucket(codePoint, strokeWidthLogicalPx, currentBucketMillis);
    }

    private @Nullable GlyphMetrics strokedGlyphForBucket(final int codePoint,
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

    public @Nullable BitmapGlyph layoutGlyph(final int codePoint) {
        final LayoutEntry entry = layoutEntry(codePoint);
        return entry == null ? null : entry.bitmapGlyph();
    }

    public @Nullable FontGlyph layoutKerning(final int prevCodePoint, final int codePoint) {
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

    @Nullable
    BitmapGlyph missingGlyphMetrics(final int codePoint) {
        return layoutGlyph(codePoint);
    }

    @Override
    public @Nullable Integer kerning(final int prevCodePoint, final int codePoint) {
        final int amount = kerningAmount(prevCodePoint, codePoint);
        return amount == 0 ? null : amount;
    }

    @Override
    public int kerningAmount(final int prevCodePoint, final int codePoint) {
        syncRevisionOnMainThread();
        if (!anyFaceMayHaveKerning
                || prevCodePoint <= 0
                || codePoint <= 0
                || specialGlyphs.isBlank(prevCodePoint)
                || specialGlyphs.isBlank(codePoint)
                || isCjkCodePoint(prevCodePoint)
                || isCjkCodePoint(codePoint)) {
            return 0;
        }
        final long key = (((long) prevCodePoint) << 32) | (codePoint & 0xFFFFFFFFL);
        final int cached = kerningCache.get(key);
        if (cached != KERNING_MISS_SENTINEL) {
            return cached;
        }
        final int leftCp = resolveRasterCodePoint(prevCodePoint);
        final int rightCp = resolveRasterCodePoint(codePoint);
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
        return spec.nominalFontSize();
    }

    @Override
    public int lineHeight() {
        return spec.lineHeight();
    }

    @Override
    public GlyphProvider forScale(final float scale) {
        final float deviceScale = EffectiveScreenScale.current();
        currentDeviceScale = deviceScale;
        currentBucketMillis = TextScaleBuckets.bucketScaleMillis(scale * deviceScale);
        return this;
    }

    @Override
    public long layoutEpoch(final float scale) {
        final float deviceScale = EffectiveScreenScale.current();
        final int bucketMillis = TextScaleBuckets.bucketScaleMillis(scale * deviceScale);
        final int deviceScaleMillis = Math.min(4095, Math.max(1, Math.round(deviceScale * 1000.0f)));
        return packLayoutEpoch(configRevision, activeAtlas().textureGeneration(), bucketMillis, deviceScaleMillis);
    }

    private static long packLayoutEpoch(final int revision,
                                        final int atlasGeneration,
                                        final int bucketMillis,
                                        final int deviceScaleMillis) {
        return (((long) (revision & 0xFFFFF)) << 44)
                | (((long) (atlasGeneration & 0xFFFFF)) << 24)
                | (((long) (bucketMillis & 0xFFF)) << 12)
                | (deviceScaleMillis & 0xFFFL);
    }

    public GlyphProvider floatingTextGlyphs() {
        if (floatingView == null) {
            floatingView = new FloatingView();
        }
        return floatingView;
    }

    @Override
    public void flushPendingUploads() {
        activeAtlas().flushDirty();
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
    public float devicePixelScale() {
        return currentDeviceScale;
    }

    @Override
    public float baselineLogicalPx() {
        return spec.base() + roleStyle.verticalOffsetPx();
    }

    @Override
    public float borderStrokeWidthLogicalPx() {
        return roleStyle.outlineWidthPx();
    }

    @Override
    public float borderAlphaScale() {
        return roleStyle.outlineAlphaScale();
    }

    float verticalOffsetPx() {
        return roleStyle.verticalOffsetPx();
    }

    String fontFileName() {
        synchronized (faceLock) {
            final Path path = fontFaces.getFirst().path();
            final Path fileName = path.getFileName();
            return fileName != null ? fileName.toString() : path.toString();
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

    float calibratedPixelSize(final Path fontFile, final boolean cjkRole, final int bucketMillis) {
        synchronized (faceLock) {
            final Path normalized = fontFile.toAbsolutePath().normalize();
            for (int i = 0; i < fontFaces.size(); i++) {
                final FontFaceRef ref = fontFaces.get(i);
                if (ref.path().equals(normalized) && ref.cjkRole() == cjkRole) {
                    return computeFacePixelSizeLocked(i, bucketMillis);
                }
            }
            throw new IllegalArgumentException("fontFile 不在 provider 字体链中: " + fontFile + " cjkRole=" + cjkRole);
        }
    }

    public void startWarmup() {
        if (warmupStarted.get() || !warmupStarted.compareAndSet(false, true)) {
            return;
        }
        final int expectedRevision = configRevision;
        final int bucketMillis = currentBucketMillis;
        Thread.ofVirtual()
                .name("SSOptimizer-FontWarmup-" + faceKey.substring(faceKey.lastIndexOf('/') + 1))
                .start(() -> warmupCommonGlyphs(expectedRevision, bucketMillis));
    }

    private void warmupCommonGlyphs(final int expectedRevision, final int bucketMillis) {
        final long startNanos = System.nanoTime();
        try {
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
        final List<Integer> codePoints = new ArrayList<>(128);
        for (int cp = 33; cp <= 126; cp++) {
            if (!specialGlyphs.isBlank(cp)) {
                codePoints.add(cp);
            }
        }
        if (baseFont == null) {
            return codePoints;
        }
        final BitmapGlyph[] glyphs = baseFont.getGlyphs();
        if (glyphs == null) {
            return codePoints;
        }
        for (int cp = 128; cp < glyphs.length; cp++) {
            if (glyphs[cp] == null || !isWarmupCjkCodePoint(cp) || specialGlyphs.isBlank(cp)) {
                continue;
            }
            codePoints.add(cp);
        }
        return codePoints;
    }

    private static boolean isWarmupCjkCodePoint(final int codePoint) {
        return (codePoint >= 0x2E80 && codePoint <= 0x9FFF)
                || (codePoint >= 0x3000 && codePoint <= 0x303F)
                || (codePoint >= 0xFF00 && codePoint <= 0xFFEF);
    }

    private int warmupBatch(final List<Integer> batch, final int bucketMillis, final int expectedRevision) {
        final int[] rasterCodePoints = new int[batch.size()];
        for (int i = 0; i < batch.size(); i++) {
            rasterCodePoints[i] = resolveRasterCodePoint(batch.get(i));
        }
        final @Nullable NativeGlyphBitmap[] bitmaps = new @Nullable NativeGlyphBitmap[batch.size()];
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
                final @Nullable NativeGlyphBitmap[] partial = backend.rasterizeBatch(entry.getKey(), codePoints, RASTER_BASELINE, 0f);
                if (partial == null) {
                    LOGGER.warn("[SSOptimizer] TTF 预热批量栅格化失败: " + faceKey + " bucket=" + bucketMillis);
                    continue;
                }
                for (int i = 0; i < indices.size() && i < partial.length; i++) {
                    bitmaps[indices.get(i)] = partial[i];
                }
            }
            if (configRevision != expectedRevision) {
                return 0;
            }
            int stored = 0;
            final DynamicGlyphAtlas targetAtlas = activeAtlas();
            for (int i = 0; i < batch.size(); i++) {
                final NativeGlyphBitmap bitmap = bitmaps[i];
                if (bitmap == null || !bitmap.hasImage()) {
                    continue;
                }
                final GlyphSlot slot = targetAtlas.request(faceKey, bucketMillis, 0, batch.get(i), RASTER_BASELINE,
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

    private @Nullable LayoutEntry layoutEntry(final int codePoint) {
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

    private @Nullable LayoutEntry computeLayoutEntry(final int codePoint) {
        final int special = specialGlyphs.resolve(codePoint);
        if (special == FntSpecialGlyphMap.ACTION_ZERO_WIDTH) {
            final BitmapGlyph glyph = createLayoutBitmapGlyph(codePoint, 0, 0, 0, 0, 0);
            return LayoutEntry.blank(glyph, 0f);
        }
        if (special == FntSpecialGlyphMap.ACTION_SPACE) {
            final float spaceAdvance = resolveSpaceAdvance();
            final BitmapGlyph glyph = createLayoutBitmapGlyph(codePoint, 0, 0, 0, 0, Math.round(spaceAdvance));
            return LayoutEntry.blank(glyph, spaceAdvance);
        }
        if (special == FntSpecialGlyphMap.ACTION_FULLWIDTH_SPACE) {
            final float fullwidthAdvance = resolveFullwidthSpaceAdvance();
            final BitmapGlyph glyph = createLayoutBitmapGlyph(codePoint, 0, 0, 0, 0, Math.round(fullwidthAdvance));
            return LayoutEntry.blank(glyph, fullwidthAdvance);
        }
        if (special == FntSpecialGlyphMap.ACTION_CONTROL_ADVANCE) {
            final int advance = specialGlyphs.controlAdvance(codePoint);
            final BitmapGlyph glyph = createLayoutBitmapGlyph(codePoint, 0, 0, 0, 0, advance);
            return LayoutEntry.blank(glyph, advance);
        }
        if (codePoint < SPACE_CODE_POINT || codePoint == 127) {
            return null;
        }
        if (codePoint == SPACE_CODE_POINT) {
            final float spaceAdvance = measureSpaceAdvanceDirect();
            final BitmapGlyph glyph = createLayoutBitmapGlyph(codePoint, 0, 0, 0, 0, Math.round(spaceAdvance));
            return LayoutEntry.blank(glyph, spaceAdvance);
        }

        final int rasterCp = resolveRasterCodePoint(codePoint);
        final NativeGlyphMetrics measured;
        final FontRenderProfile.RenderStyle activeStyle;
        synchronized (faceLock) {
            activeStyle = this.roleStyle;
            final long[] chain = faceChainForBucketLocked(1000);
            final int faceIdx = faceIndexForGlyphLocked(chain, 1000, rasterCp);
            if (faceIdx < 0) {
                return null;
            }
            measured = backend.measureGlyph(chain[faceIdx], rasterCp, RASTER_BASELINE);
        }
        if (measured == null) {
            return null;
        }

        final int letterSpacingPx = Math.round(activeStyle.letterSpacingPx());
        final float verticalOffset = activeStyle.verticalOffsetPx();
        final int logicalAdvance = Math.max(1, measured.xAdvance() + letterSpacingPx);
        final int encodedXAdvance = logicalAdvance - measured.xOffset();
        final int layoutBearingY = Math.round(spec.base() + measured.yOffset() + verticalOffset);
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

    private int resolveRasterCodePoint(final int codePoint) {
        final int special = specialGlyphs.resolve(codePoint);
        final int mapped = special > 0 ? special : codePoint;
        return victorFamily ? OriginalGameFontOverrides.substituteVictorLowercaseCodePoint(mapped) : mapped;
    }

    private float resolveSpaceAdvance() {
        final LayoutEntry space = asciiLayoutCache[SPACE_CODE_POINT];
        if (space != null && space != MISSING_LAYOUT) {
            return space.logicalAdvance();
        }
        return measureSpaceAdvanceDirect();
    }

    private float measureSpaceAdvanceDirect() {
        final NativeGlyphMetrics measured;
        final FontRenderProfile.RenderStyle activeStyle;
        synchronized (faceLock) {
            activeStyle = this.roleStyle;
            final long[] chain = faceChainForBucketLocked(1000);
            final int faceIdx = faceIndexForGlyphLocked(chain, 1000, SPACE_CODE_POINT);
            measured = faceIdx >= 0 ? backend.measureGlyph(chain[faceIdx], SPACE_CODE_POINT, RASTER_BASELINE) : null;
        }
        if (measured != null && measured.xAdvance() > 0) {
            return Math.max(1, measured.xAdvance() + Math.round(activeStyle.letterSpacingPx()));
        }
        return Math.max(1.0f, Math.round(spec.nominalFontSize() * DEFAULT_SPACE_ADVANCE_RATIO));
    }

    private float resolveFullwidthSpaceAdvance() {
        final NativeGlyphMetrics measured;
        final FontRenderProfile.RenderStyle activeStyle;
        synchronized (faceLock) {
            activeStyle = this.roleStyle;
            final long[] chain = faceChainForBucketLocked(1000);
            int faceIdx = faceIndexForGlyphLocked(chain, 1000, IDEOGRAPHIC_SPACE_CODE_POINT);
            int sampleCp = IDEOGRAPHIC_SPACE_CODE_POINT;
            if (faceIdx < 0) {
                faceIdx = faceIndexForGlyphLocked(chain, 1000, REFERENCE_CJK_CODE_POINT);
                sampleCp = REFERENCE_CJK_CODE_POINT;
            }
            measured = faceIdx >= 0 ? backend.measureGlyph(chain[faceIdx], sampleCp, RASTER_BASELINE) : null;
        }
        if (measured != null && measured.xAdvance() > 0) {
            return Math.max(1, measured.xAdvance() + Math.round(activeStyle.letterSpacingPx()));
        }
        return resolveSpaceAdvance() * 2.0f;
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

    private @Nullable GlyphMetrics cachedSlotMetrics(final int codePoint,
                                                     final LayoutEntry layout,
                                                     final int strokeBucketMillis) {
        return cachedSlotMetrics(codePoint, layout, strokeBucketMillis, currentBucketMillis);
    }

    private @Nullable GlyphMetrics cachedSlotMetrics(final int codePoint,
                                                     final LayoutEntry layout,
                                                     final int strokeBucketMillis,
                                                     final int bucket) {
        syncRevisionOnMainThread();
        final int generation = activeAtlas().textureGeneration();
        if (generation != slotCacheGeneration) {
            slotCache.clear();
            slotCacheGeneration = generation;
        }
        final long key = ((long) bucket << 41)
                | ((long) strokeBucketMillis << 21) | (codePoint & 0x1FFFFFL);
        final GlyphMetrics cached = slotCache.get(key);
        if (cached != null) {
            return cached;
        }
        final GlyphSlot slot = requestSlot(codePoint, strokeBucketMillis, bucket);
        if (slot == null) {
            return null;
        }
        final GlyphMetrics result = slotMetrics(layout, slot, bucket / 1000f, spec.base(), roleStyle.verticalOffsetPx());
        if (result.textureId() != 0) {
            if (slotCache.size() >= SLOT_CACHE_MAX) {
                slotCache.clear();
            }
            slotCache.put(key, result);
        }
        return result;
    }

    private @Nullable GlyphSlot requestSlot(final int codePoint,
                                            final int strokeBucketMillis,
                                            final int bucket) {
        synchronized (faceLock) {
            final long[] chain = faceChainForBucketLocked(bucket);
            return activeAtlas().request(faceKey, bucket, strokeBucketMillis, codePoint, RASTER_BASELINE,
                    (cp, bl, stroke) -> {
                        final int rasterCp = resolveRasterCodePoint(cp);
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
            if (faces.size() >= MAX_CACHED_SCALE_BUCKETS) {
                evictNonIdentityFaceBucketsLocked();
            }
            chain = new long[fontFaces.size()];
            Arrays.fill(chain, -1L);
            faces.put(bucketMillis, chain);
        }
        return chain;
    }

    private void evictNonIdentityFaceBucketsLocked() {
        final long[] identityChain = faces.remove(1000);
        destroyAllFacesLocked();
        if (identityChain != null) {
            faces.put(1000, identityChain);
        }
    }

    private long faceAtLocked(final long[] chain, final int index, final int bucketMillis) {
        long face = chain[index];
        if (face == -1L) {
            final float pixelSize = computeFacePixelSizeLocked(index, bucketMillis);
            final FontFaceRef ref = fontFaces.get(index);
            final FontRenderProfile.RenderStyle activeStyle = this.roleStyle;
            final WeightPlan weightPlan = resolveWeightPlan(
                    faceKey,
                    spec.defaultBold(),
                    profile.targetWeightFor(spec.role()),
                    activeStyle.weightPx(),
                    ref
            );
            final float emboldenDevicePx = weightPlan.emboldenLogicalPx() * (bucketMillis / 1000.0f);
            face = backend.createFace(
                    ref,
                    weightPlan.variableWeightOverride(),
                    pixelSize,
                    activeStyle.gamma(),
                    emboldenDevicePx,
                    activeStyle.hinting()
            );
            chain[index] = face;
        }
        return face;
    }

    record WeightPlan(int variableWeightOverride, float emboldenLogicalPx) {
    }

    static WeightPlan resolveWeightPlan(final String normalizedFaceKey,
                                        final boolean specDefaultBold,
                                        final int roleTargetWeight,
                                        final float globalEmboldenPx,
                                        final FontFaceRef ref) {
        final float baseEmbolden = Math.max(0.0f, globalEmboldenPx);
        final int effectiveTargetWeight;
        if (ref.weightOverride() > 0) {
            effectiveTargetWeight = ref.weightOverride();
        } else if (roleTargetWeight > 0) {
            effectiveTargetWeight = roleTargetWeight;
        } else if (specDefaultBold) {
            effectiveTargetWeight = 700;
        } else {
            effectiveTargetWeight = 0;
        }

        if (ref.variableFont() && effectiveTargetWeight > 0) {
            return new WeightPlan(effectiveTargetWeight, baseEmbolden);
        }

        if (ref.weightOverride() > 0 || roleTargetWeight > 0) {
            final int delta = effectiveTargetWeight - ref.intrinsicWeightClass();
            final float synthetic = delta > 0
                    ? Math.min(0.65f, (delta / 1000.0f) * 0.95f)
                    : 0.0f;
            return new WeightPlan(0, baseEmbolden + synthetic);
        }

        if (ref.intrinsicWeightClass() >= 600) {
            return new WeightPlan(0, baseEmbolden);
        }
        return new WeightPlan(0, baseEmbolden + roleEmboldenLogicalPx(normalizedFaceKey, ref.path()));
    }

    private float computeFacePixelSizeLocked(final int index, final int bucketMillis) {
        final FontFaceRef ref = fontFaces.get(index);
        final float roleScale = profile.sizeScaleFor(spec.role());
        final float userScale = ref.cjkRole() && sizeTier != OriginalGameFontOverrides.FontSizeTier.SMALL
                ? roleScale * roleStyle.cjkSizeScale()
                : roleScale;
        return Math.max(1f, spec.nominalFontSize() * calibrationFactorLocked(index) * userScale * (bucketMillis / 1000.0f));
    }

    private int faceIndexForGlyphLocked(final long[] chain, final int bucketMillis, final int codePoint) {
        final boolean cjk = isCjkCodePoint(codePoint);
        for (int i = 0; i < chain.length; i++) {
            final FontFaceRef current = fontFaces.get(i);
            // 同一用户字体兼含西文与中文时，CJK 码点直接跳过紧邻的西文孪生条目，改走 CJK 校准与缩放。
            if (cjk && !current.cjkRole()
                    && i + 1 < chain.length
                    && fontFaces.get(i + 1).cjkRole()
                    && current.sameFace(fontFaces.get(i + 1))) {
                continue;
            }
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
        final long probe = backend.createFace(ref, PROBE_PIXEL_SIZE, 1.0f, 0.0f);
        if (probe == 0L) {
            LOGGER.warn("[SSOptimizer] TTF 校准探针 face 创建失败，按因子 1.0 处理: "
                    + ref.path() + " face=" + faceKey);
        } else {
            try {
                final String sample = ref.cjkRole() ? CJK_HEIGHT_SAMPLE : PRIMARY_HEIGHT_SAMPLE;
                final float measuredHeight = averageProbeHeight(probe, sample);
                factor = computeCalibrationFactor(
                        ref.cjkRole(),
                        sizeTier,
                        spec.nominalFontSize(),
                        spec.lineHeight(),
                        spec.targetCapHeight(),
                        PROBE_PIXEL_SIZE,
                        measuredHeight);
                if (factor != 1f) {
                    LOGGER.debug("[SSOptimizer] TTF 自主校准: " + ref.path().getFileName()
                            + " face=" + faceKey + " factor=" + factor);
                }
            } finally {
                backend.destroyFace(probe);
            }
        }
        calibrationFactors[index] = factor;
        return factor;
    }

    static float computeCalibrationFactor(final boolean cjkRole,
                                          final OriginalGameFontOverrides.FontSizeTier sizeTier,
                                          final int nominalFontSize,
                                          final int lineHeight,
                                          final float targetCapHeight,
                                          final float probePixelSize,
                                          final float measuredHeight) {
        if (nominalFontSize <= 0 || lineHeight <= 0 || !(probePixelSize > 0f) || !(measuredHeight > 0f)) {
            return 1.0f;
        }
        final float measuredRatio = measuredHeight / probePixelSize;
        if (!(measuredRatio > 0f)) {
            return 1.0f;
        }
        final boolean smallTier = sizeTier == OriginalGameFontOverrides.FontSizeTier.SMALL;
        final float tierBaseScale = sizeTier == OriginalGameFontOverrides.FontSizeTier.LARGE ? LARGE_TIER_BASE_SCALE : 1.0f;
        final float targetHeight;
        final float minScale;
        final float maxScale;
        if (cjkRole) {
            targetHeight = smallTier
                    ? lineHeight * VICTOR_CJK_LINE_RATIO
                    : Math.min(lineHeight * STANDARD_CJK_LINE_CAP_RATIO, targetCapHeight * STANDARD_CJK_CAP_RATIO) * tierBaseScale;
            minScale = MIN_CJK_VISUAL_SCALE;
            maxScale = MAX_CJK_VISUAL_SCALE;
        } else {
            targetHeight = smallTier
                    ? lineHeight * VICTOR_PRIMARY_LINE_RATIO
                    : targetCapHeight * tierBaseScale;
            minScale = smallTier ? MIN_VICTOR_PRIMARY_SCALE : MIN_PRIMARY_VISUAL_SCALE;
            maxScale = smallTier ? MAX_VICTOR_PRIMARY_SCALE : MAX_PRIMARY_VISUAL_SCALE;
        }
        if (!(targetHeight > 0f)) {
            return 1.0f;
        }
        final float raw = (targetHeight / nominalFontSize) / measuredRatio;
        final float clamped = Math.max(minScale, Math.min(maxScale, raw));
        return Math.abs(clamped - 1.0f) < CALIBRATION_DEADBAND ? 1.0f : clamped;
    }

    private float averageProbeHeight(final long face, final String sample) {
        float sum = 0f;
        int count = 0;
        for (final int cp : sample.codePoints().toArray()) {
            if (!backend.hasGlyph(face, cp)) {
                continue;
            }
            final NativeGlyphMetrics measured = backend.measureGlyph(face, cp, RASTER_BASELINE);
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

    static GlyphMetrics slotMetrics(final LayoutEntry layout,
                                    final GlyphSlot slot,
                                    final float bucketScale,
                                    final float canonicalBase,
                                    final float verticalOffsetPx) {
        final float invBucket = 1.0f / bucketScale;
        final float xOffset = slot.originX() * invBucket;
        final float logicalAdvance = layout.logicalAdvance();
        return new GlyphMetrics(
                xOffset,
                logicalAdvance - xOffset,
                canonicalBase + slot.originY() * invBucket + verticalOffsetPx,
                slot.width() * invBucket,
                slot.height() * invBucket,
                slot.texX(), slot.texY(), slot.texWidth(), slot.texHeight(),
                slot.textureId());
    }

    static float roleEmboldenLogicalPx(final @Nullable String normalizedFaceKey, final @Nullable Path fontPath) {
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

    static List<FontFaceRef> resolveFontFaces(final OriginalGameFontOverrides.FontOverrideSpec spec,
                                              final Path fontDir,
                                              final FontRenderProfile profile) {
        final List<FontFaceRef> resolved = new ArrayList<>();
        final List<String> configuredChain = profile.effectiveChainFor(spec.role());
        for (final String fontId : configuredChain) {
            final FontFaceRef custom = FontLibraryImpl.resolveFaceRef(fontId, fontDir, false);
            if (custom != null) {
                if (custom.cjkRole()) {
                    // 同时支持西文与中文的字体拆分为西文/中文孪生条目，确保 cjkSizeScale 只缩放中文。
                    addFaceUnique(resolved, new FontFaceRef(
                            custom.path(), custom.faceIndex(), custom.namedInstanceIndex(),
                            custom.weightOverride(), custom.intrinsicWeightClass(), custom.variableFont(), false));
                    addFaceUnique(resolved, custom);
                } else {
                    addFaceUnique(resolved, custom);
                }
            }
        }
        for (final String candidate : spec.primaryFontCandidates()) {
            final Path path = spec.resolveCandidate(fontDir, candidate);
            if (Files.isRegularFile(path)) {
                addFaceUnique(resolved, FontLibraryImpl.resolveBuiltInFaceRef(path, false));
                break;
            }
        }
        for (final String candidate : spec.fallbackFontCandidates()) {
            final Path path = spec.resolveCandidate(fontDir, candidate);
            if (Files.isRegularFile(path)) {
                addFaceUnique(resolved, FontLibraryImpl.resolveBuiltInFaceRef(path, true));
            }
        }

        if (resolved.isEmpty()) {
            throw new IllegalStateException("[SSOptimizer] TTF 字形源找不到字体文件: spec="
                    + spec.normalizedOriginalFontPath() + " fontDir=" + fontDir
                    + " candidates=" + spec.allFontCandidates());
        }
        return List.copyOf(resolved);
    }

    private static void addFaceUnique(final List<FontFaceRef> list, final FontFaceRef candidate) {
        for (final FontFaceRef existing : list) {
            if (existing.sameFace(candidate) && existing.cjkRole() == candidate.cjkRole()) {
                return;
            }
        }
        list.add(candidate);
    }

    record LayoutEntry(
            @Nullable BitmapGlyph bitmapGlyph,
            float logicalAdvance,
            boolean blank
    ) {

        static LayoutEntry blank(final @Nullable BitmapGlyph glyph, final float logicalAdvance) {
            return new LayoutEntry(glyph, logicalAdvance, true);
        }

        static LayoutEntry visible(final @Nullable BitmapGlyph glyph, final float logicalAdvance) {
            return new LayoutEntry(glyph, logicalAdvance, false);
        }

        GlyphMetrics blankGlyphMetrics() {
            return new GlyphMetrics(0f, logicalAdvance, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0);
        }

    }

    /**
     * 飘字视图使用 3 档粗桶与顶点缩放直接复用共享页 DynamicGlyphAtlas，禁用像素网格吸附以保证平滑平移。
     */
    private final class FloatingView implements OutlineGlyphProvider {

        private int   bucket      = 1000;
        private float deviceScale = 1.0f;

        @Override
        public GlyphProvider forScale(final float scale) {
            final float screenScale = EffectiveScreenScale.current();
            deviceScale = screenScale;
            bucket = TextScaleBuckets.floatingBucketScaleMillis(scale * screenScale);
            return this;
        }

        @Override
        public long layoutEpoch(final float scale) {
            final float screenScale = EffectiveScreenScale.current();
            final int floatingBucket = TextScaleBuckets.floatingBucketScaleMillis(scale * screenScale);
            final int deviceScaleMillis = Math.min(4095, Math.max(1, Math.round(screenScale * 1000.0f)));
            return packLayoutEpoch(configRevision, activeAtlas().textureGeneration(), floatingBucket, deviceScaleMillis);
        }

        @Override
        public @Nullable GlyphMetrics glyph(final int cp) {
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
        public @Nullable GlyphMetrics strokedGlyph(final int cp, final float stroke) {
            return strokedGlyphForBucket(cp, stroke, bucket);
        }

        @Override
        public @Nullable Integer kerning(final int prev, final int cp) {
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
        public float devicePixelScale() {
            return deviceScale;
        }

        @Override
        public float baselineLogicalPx() {
            return TtfGlyphProvider.this.baselineLogicalPx();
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
            activeAtlas().flushDirty();
        }

    }

    /**
     * 所有后端调用必须由调用方在 faceLock 内串行化。
     */
    interface TtfRasterBackend {

        long createFace(Path fontFile, float pixelSize);

        default long createFace(final FontFaceRef ref,
                                final float pixelSize,
                                final float gamma,
                                final float emboldenPx) {
            return createFace(ref.path(), pixelSize);
        }

        default long createFace(final FontFaceRef ref,
                                final int variableWeightOverride,
                                final float pixelSize,
                                final float gamma,
                                final float emboldenPx,
                                final @Nullable String hinting) {
            return createFace(ref, pixelSize, gamma, emboldenPx);
        }

        default boolean mayHaveKerning(final FontFaceRef ref) {
            return true;
        }

        boolean hasGlyph(long face, int codePoint);

        default @Nullable NativeGlyphMetrics measureGlyph(final long face, final int codePoint, final int baseline) {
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

        @Nullable
        NativeGlyphBitmap rasterize(long face, int codePoint, int baseline, float strokeWidthPx);

        @Nullable
        NativeGlyphBitmap @Nullable [] rasterizeBatch(long face, int[] codePoints, int baseline, float strokeWidthPx);

        void destroyFace(long face);

    }

    private static final class NativeTtfRasterBackend implements TtfRasterBackend {

        @Override
        public long createFace(final Path fontFile, final float pixelSize) {
            return NativeFontRasterizer.createFace(fontFile, pixelSize, true);
        }

        @Override
        public long createFace(final FontFaceRef ref,
                               final int variableWeightOverride,
                               final float pixelSize,
                               final float gamma,
                               final float emboldenPx,
                               final @Nullable String hinting) {
            return NativeFontRasterizer.createFace(
                    ref.path(),
                    ref.faceIndex(),
                    ref.namedInstanceIndex(),
                    variableWeightOverride,
                    pixelSize,
                    true,
                    gamma,
                    emboldenPx,
                    hinting
            );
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
        public @Nullable NativeGlyphMetrics measureGlyph(final long face, final int codePoint, final int baseline) {
            return NativeFontRasterizer.measureGlyph(face, codePoint, baseline);
        }

        @Override
        public int getKerning(final long face, final int leftCodePoint, final int rightCodePoint) {
            return NativeFontRasterizer.getKerning(face, leftCodePoint, rightCodePoint);
        }

        @Override
        public @Nullable NativeGlyphBitmap rasterize(final long face, final int codePoint,
                                                     final int baseline, final float strokeWidthPx) {
            return strokeWidthPx > 0f
                    ? NativeFontRasterizer.rasterizeGlyphStroked(face, codePoint, baseline, strokeWidthPx)
                    : NativeFontRasterizer.rasterizeGlyph(face, codePoint, baseline);
        }

        @Override
        public @Nullable NativeGlyphBitmap @Nullable [] rasterizeBatch(final long face, final int[] codePoints,
                                                                       final int baseline, final float strokeWidthPx) {
            return NativeFontRasterizer.rasterizeGlyphs(face, codePoints, baseline, strokeWidthPx);
        }

        @Override
        public void destroyFace(final long face) {
            NativeFontRasterizer.destroyFace(face);
        }

    }

}
