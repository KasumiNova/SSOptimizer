package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.common.font.atlas.DynamicGlyphAtlas;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphMetrics;
import github.kasuminova.ssoptimizer.common.font.layout.OutlineGlyphProvider;
import github.kasuminova.ssoptimizer.common.runtime.EffectiveScreenScale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TtfGlyphProviderTest {

    private static final String VICTOR_PATH   = "graphics/fonts/victor10.fnt";
    private static final String INSIGNIA_PATH = "graphics/fonts/insignia15LTaa.fnt";

    private static FontRenderProfile neutralProfile() {
        return new FontRenderProfile(
                "default", "default", "default", "default",
                OutlineGlyphProvider.BorderStyle.STROKE,
                1.0f, 1.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f, 0.0f, 0.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );
    }

    private static final class FakeBackend implements TtfGlyphProvider.TtfRasterBackend {
        final List<int[]> rasterizeCalls = new ArrayList<>();
        final List<Long> rasterizeFaces = new ArrayList<>();
        final AtomicInteger createFaceCalls = new AtomicInteger();
        final AtomicInteger destroyFaceCalls = new AtomicInteger();
        final Map<Long, String> faceFiles = new HashMap<>();
        final Set<Integer> missingOnPrimary = new HashSet<>();
        final Map<Integer, NativeGlyphMetrics> scriptedMetrics = new HashMap<>();
        final Map<Long, Integer> scriptedKerning = new HashMap<>();
        NativeGlyphBitmap forcedInk;
        float lastPixelSize;
        final List<Float> facePixelSizes = new ArrayList<>();

        @Override
        public long createFace(final Path fontFile, final float pixelSize) {
            lastPixelSize = pixelSize;
            facePixelSizes.add(pixelSize);
            final long handle = createFaceCalls.incrementAndGet();
            faceFiles.put(handle, fontFile.getFileName().toString());
            return handle;
        }

        long handleFor(final String fileName) {
            long found = -1L;
            for (final Map.Entry<Long, String> entry : faceFiles.entrySet()) {
                if (entry.getValue().equals(fileName)) {
                    found = Math.max(found, entry.getKey());
                }
            }
            return found;
        }

        @Override
        public boolean hasGlyph(final long face, final int codePoint) {
            return !("lte50549.ttf".equals(faceFiles.get(face)) && missingOnPrimary.contains(codePoint));
        }

        @Override
        public NativeGlyphMetrics measureGlyph(final long face, final int codePoint, final int baseline) {
            final NativeGlyphMetrics scripted = scriptedMetrics.get(codePoint);
            if (scripted != null) {
                return scripted;
            }
            if (forcedInk != null) {
                return new NativeGlyphMetrics(
                        forcedInk.width(), forcedInk.height(),
                        forcedInk.xOffset(), forcedInk.yOffset(), forcedInk.xAdvance());
            }
            if (codePoint == ' ') {
                return new NativeGlyphMetrics(0, 0, 0, baseline, 4);
            }
            return new NativeGlyphMetrics(8, 10, 1, baseline - 10, 12);
        }

        @Override
        public int getKerning(final long face, final int leftCodePoint, final int rightCodePoint) {
            return scriptedKerning.getOrDefault((((long) leftCodePoint) << 32) | rightCodePoint, 0);
        }

        @Override
        public float probeAdvance(final long face, final int codePoint) {
            final NativeGlyphMetrics m = scriptedMetrics.get(codePoint);
            return m == null ? 0f : m.xAdvance();
        }

        @Override
        public NativeGlyphBitmap rasterize(final long face, final int codePoint,
                                           final int baseline, final float strokeWidthPx) {
            rasterizeCalls.add(new int[]{codePoint, baseline, Float.floatToIntBits(strokeWidthPx)});
            rasterizeFaces.add(face);
            if (forcedInk != null) {
                return forcedInk;
            }
            final int expand = strokeWidthPx > 0f ? Math.round(strokeWidthPx) : 0;
            final int w = 8 + expand * 2;
            final int h = 10 + expand * 2;
            final int[] pixels = new int[w * h];
            Arrays.fill(pixels, 0xFFFFFFFF);
            return new NativeGlyphBitmap(w, h, pixels, 1 - expand, baseline - 10 - expand, 12);
        }

        @Override
        public NativeGlyphBitmap[] rasterizeBatch(final long face, final int[] codePoints,
                                                  final int baseline, final float strokeWidthPx) {
            final NativeGlyphBitmap[] result = new NativeGlyphBitmap[codePoints.length];
            for (int i = 0; i < codePoints.length; i++) {
                result[i] = rasterize(face, codePoints[i], baseline, strokeWidthPx);
            }
            return result;
        }

        @Override
        public void destroyFace(final long face) {
            destroyFaceCalls.incrementAndGet();
        }
    }

    @TempDir
    Path fontDir;

    private StubRenderQueue queue;

    @BeforeEach
    void setUp() throws Exception {
        queue = new StubRenderQueue();
        GL11.install(queue);
        EffectiveScreenScale.setOverrideForTesting(1.0f);
        Files.createFile(fontDir.resolve("Oxanium-Medium.ttf"));
        Files.createFile(fontDir.resolve("lte50549.ttf"));
    }

    @AfterEach
    void tearDown() {
        GL11.uninstall();
        EffectiveScreenScale.clearOverrideForTesting();
    }

    private static BitmapGlyph glyph(final int id, final int width, final int height,
                                     final int xOffset, final int bearingY, final int xAdvance) {
        final BitmapGlyph glyph = new BitmapGlyph();
        glyph.setGlyphId(id);
        glyph.setWidth(width);
        glyph.setHeight(height);
        glyph.setXOffset(xOffset);
        glyph.setBearingY(bearingY);
        glyph.setXAdvance(xAdvance);
        return glyph;
    }

    private static BitmapFont fixtureFont(final String path) {
        final BitmapFont font = new BitmapFont(path);
        font.setScaleWidth(256);
        font.setScaleHeight(256);
        font.setNominalFontSize(15);
        font.setLineHeight(18);
        font.setBase(13);
        font.addGlyph(glyph(32, 0, 0, 0, 0, 4));
        font.addGlyph(glyph(65, 10, 12, 1, 11, 12));
        font.addGlyph(glyph(97, 8, 9, 1, 9, 9));
        font.addGlyph(glyph(66, 9, 12, 0, 11, 11));
        font.addGlyph(glyph(123, 0, 0, 0, 0, 4));
        font.addGlyph(glyph(200, 1, 1, 0, 0, 5));
        return font;
    }

    private TtfGlyphProvider provider(final String fontPath, final FakeBackend backend) {
        return provider(fontPath, backend, neutralProfile());
    }

    private TtfGlyphProvider provider(final String fontPath,
                                      final FakeBackend backend,
                                      final FontRenderProfile profile) {
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        return new TtfGlyphProvider(
                fixtureFont(fontPath),
                OriginalGameFontOverrides.specForPath(fontPath),
                fontDir,
                () -> atlas,
                backend,
                profile);
    }

    @Test
    void victorLowercaseRasterizesUppercase() {
        final FakeBackend backend = new FakeBackend();
        final TtfGlyphProvider provider = provider(VICTOR_PATH, backend);

        final GlyphMetrics a = provider.glyph('a');

        assertNotNull(a);
        assertEquals(12f, a.xOffset() + a.xAdvance(), 1e-6f);
        assertEquals(1, backend.rasterizeCalls.size());
        assertEquals(65, backend.rasterizeCalls.getFirst()[0]);
        assertTrue(a.texWidth() > 0f);
    }

    @Test
    void ttfMetricsIgnoreDistortedLegacyCjkXOffsetAdvance() throws Exception {
        Files.createFile(fontDir.resolve("MiSans-Regular.ttf"));
        final FakeBackend backend = new FakeBackend();
        backend.missingOnPrimary.add((int) '目');
        backend.scriptedMetrics.put((int) '目', new NativeGlyphMetrics(10, 14, 2, 1, 15));
        backend.forcedInk = new NativeGlyphBitmap(10, 14, new int[140], 2, 1, 15);

        final BitmapFont font = fixtureFont(INSIGNIA_PATH);
        // 模拟汉化 fnt 中 '目' 的畸形度量（xoffset=2, xadvance=14 => xoff+xadv=16）
        font.addGlyph(glyph('目', 10, 14, 2, 2, 14));
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                font, OriginalGameFontOverrides.specForPath(INSIGNIA_PATH), fontDir,
                () -> atlas, backend, neutralProfile());

        final BitmapGlyph layoutGlyph = provider.layoutGlyph('目');
        final GlyphMetrics renderMetrics = provider.glyph('目');

        assertNotNull(layoutGlyph);
        assertNotNull(renderMetrics);
        assertEquals(15, layoutGlyph.getXOffset() + layoutGlyph.getXAdvance());
        assertEquals(15f, renderMetrics.xOffset() + renderMetrics.xAdvance(), 1e-6f);
    }

    @Test
    void braceAndPlaceholderPreserveSpecialSemantics() {
        final FakeBackend backend = new FakeBackend();
        final TtfGlyphProvider provider = provider(INSIGNIA_PATH, backend);

        final GlyphMetrics brace = provider.glyph('{');
        assertNotNull(brace);
        assertEquals(0f, brace.width());
        assertEquals(4f, brace.xOffset() + brace.xAdvance(), 1e-6f);
        assertEquals(0, brace.textureId());

        final GlyphMetrics placeholder = provider.glyph(200);
        assertNotNull(placeholder);
        assertEquals(5f, placeholder.xOffset() + placeholder.xAdvance(), 1e-6f);
        assertEquals(0f, placeholder.width());
        assertTrue(backend.rasterizeCalls.isEmpty());
    }

    @Test
    void letterSpacingAndVerticalOffsetApplyConsistentlyToLayoutAndRender() {
        final FakeBackend backend = new FakeBackend();
        final FontRenderProfile adjusted = new FontRenderProfile(
                "default", "default", "default", "default",
                OutlineGlyphProvider.BorderStyle.STROKE,
                1.0f, 1.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f, 2.0f, -1.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );
        final TtfGlyphProvider provider = provider(INSIGNIA_PATH, backend, adjusted);

        final BitmapGlyph layout = provider.layoutGlyph('A');
        final GlyphMetrics fill = provider.glyph('A');
        final GlyphMetrics stroke = provider.strokedGlyph('A', 1.0f);

        assertNotNull(layout);
        assertNotNull(fill);
        assertNotNull(stroke);
        assertEquals(14, layout.getXOffset() + layout.getXAdvance());
        assertEquals(14f, fill.xOffset() + fill.xAdvance(), 1e-6f);
        assertEquals(14f, stroke.xOffset() + stroke.xAdvance(), 1e-6f);
        assertEquals(layout.getBearingY(), fill.bearingY(), 1e-6f);
    }

    @Test
    void explicitCjkFontOverridesPrimaryForIdeographs() throws Exception {
        Files.createFile(fontDir.resolve("CustomUi.ttf"));
        Files.createFile(fontDir.resolve("CustomCjk.ttf"));
        final FakeBackend backend = new FakeBackend();
        final FontRenderProfile custom = new FontRenderProfile(
                "fonts:CustomCjk.ttf", "fonts:CustomUi.ttf", "default", "default",
                OutlineGlyphProvider.BorderStyle.AUTO,
                0.6f, 0.65f, 1.45f, 0.2f, 1.0f, 1.05f, 1.0f, 0.0f, 0.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );
        final TtfGlyphProvider provider = provider(INSIGNIA_PATH, backend, custom);

        provider.glyph('A');
        assertEquals(backend.handleFor("CustomUi.ttf"), backend.rasterizeFaces.getLast());

        provider.glyph('星');
        assertEquals(backend.handleFor("CustomCjk.ttf"), backend.rasterizeFaces.getLast());
    }

    @Test
    void reloadDestroysOldFacesAndInvalidatesCaches() throws Exception {
        Files.createFile(fontDir.resolve("AltCjk.ttf"));
        final FakeBackend backend = new FakeBackend();
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                fixtureFont(INSIGNIA_PATH),
                OriginalGameFontOverrides.specForPath(INSIGNIA_PATH),
                fontDir,
                () -> atlas,
                backend,
                neutralProfile());

        final GlyphMetrics before = provider.glyph('A');
        assertNotNull(before);
        final int destroysBefore = backend.destroyFaceCalls.get();

        final FontRenderProfile updated = new FontRenderProfile(
                "fonts:AltCjk.ttf", "default", "default", "default",
                OutlineGlyphProvider.BorderStyle.OFF,
                0.0f, 0.5f, 1.6f, 0.3f, 1.1f, 1.1f, 1.0f, 1.0f, 0.0f,
                "normal", FontRenderProfile.FilterMode.NEAREST
        );
        atlas.clearAll();
        provider.reload(updated);
        assertTrue(backend.destroyFaceCalls.get() > destroysBefore);

        final GlyphMetrics after = provider.glyph('A');
        assertNotNull(after);
        assertNotSame(before, after);
        assertEquals(13f, after.xOffset() + after.xAdvance(), 1e-6f);
    }

    @Test
    void cjkCalibrationAlignsVisualInkHeightWithinLineHeightCap() throws Exception {
        Files.createFile(fontDir.resolve("MiSans-Regular.ttf"));
        final FakeBackend backend = new FakeBackend();
        backend.missingOnPrimary.add((int) '汉');
        final BitmapFont font = fixtureFont(INSIGNIA_PATH);
        for (final int cp : TtfBmFontGenerator.FALLBACK_VISUAL_SAMPLE.codePoints().toArray()) {
            font.addGlyph(glyph(cp, 14, 14, 0, 1, 14));
            backend.scriptedMetrics.put(cp, new NativeGlyphMetrics(12, 12, 1, 2, 15));
        }
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                font, OriginalGameFontOverrides.specForPath(INSIGNIA_PATH), fontDir,
                () -> atlas, backend, neutralProfile());

        assertNotNull(provider.glyph('汉'));
        final float expectedScale = 14f / 12f;
        assertEquals(15f * expectedScale, provider.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);
    }

    @Test
    void freeTypeKerningAppliesToNonCjkPairs() {
        final FakeBackend backend = new FakeBackend();
        backend.scriptedKerning.put((((long) 'A') << 32) | 'V', -2);
        final TtfGlyphProvider provider = provider(INSIGNIA_PATH, backend);

        assertEquals(-2, provider.kerning('A', 'V'));
        assertNotNull(provider.layoutKerning('A', 'V'));
        assertEquals(-2, provider.layoutKerning('A', 'V').getId());
        assertNull(provider.kerning('A', 'B'));
    }

    @Test
    void slotCacheInvalidatesOnAtlasEviction() {
        final FakeBackend backend = new FakeBackend();
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 1);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                fixtureFont(INSIGNIA_PATH),
                OriginalGameFontOverrides.specForPath(INSIGNIA_PATH),
                fontDir,
                () -> atlas,
                backend,
                neutralProfile());

        final GlyphMetrics first = provider.glyph('A');
        assertNotNull(first);
        assertSame(first, provider.glyph('A'));
        final int rasterizeBeforeEviction = backend.rasterizeCalls.size();

        assertNotNull(provider.strokedGlyph('A', 1.0f));
        final GlyphMetrics third = provider.glyph('A');
        assertNotNull(third);
        assertNotSame(first, third);
        assertTrue(backend.rasterizeCalls.size() > rasterizeBeforeEviction);
    }

    @Test
    void victorFamilyUsesIndependentSmallSizeScale() throws Exception {
        Files.createFile(fontDir.resolve("MiSans-Regular.ttf"));
        final FontRenderProfile profile = new FontRenderProfile(
                "default", "default", "default", "default",
                OutlineGlyphProvider.BorderStyle.AUTO,
                0.6f, 0.65f, 1.45f, 0.2f,
                0.80f, 0.85f, 1.15f,
                0.0f, 0.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );

        final TtfGlyphProvider victor = provider(VICTOR_PATH, new FakeBackend(), profile);
        final float victorNominal = victor.nominalFontSize();
        assertEquals(victorNominal * 1.15f,
                victor.calibratedPixelSize(fontDir.resolve("Oxanium-Medium.ttf"), 1000), 1e-3f);
        assertEquals(victorNominal * 1.15f,
                victor.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);

        final TtfGlyphProvider insignia = provider(INSIGNIA_PATH, new FakeBackend(), profile);
        final float insigniaNominal = insignia.nominalFontSize();
        assertEquals(insigniaNominal * 0.80f,
                insignia.calibratedPixelSize(fontDir.resolve("lte50549.ttf"), 1000), 1e-3f);
        assertEquals(insigniaNominal * 0.80f * 0.85f,
                insignia.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);
    }

    @Test
    void roleEmboldenDifferentiatesRolesAndAvoidsDoubleBolding() {
        final Path misansRegular = fontDir.resolve("MiSans-Regular.ttf");
        final Path orbitronSemiBold = fontDir.resolve("orbitron-semibold.ttf");
        final Path orbitronBold = fontDir.resolve("orbitron-bold.ttf");

        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(INSIGNIA_PATH, misansRegular), 1e-6f);
        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(VICTOR_PATH, misansRegular), 1e-6f);

        final float displayWeight = TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aa.fnt", misansRegular);
        final float boldWeight = TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aabold.fnt", misansRegular);
        assertTrue(displayWeight > 0.0f, "大号展示/按钮字体应对静态常规体施加轻度矢量增重");
        assertTrue(boldWeight > displayWeight, "显式粗体角色字重应高于大号展示常规体");

        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aa.fnt", orbitronSemiBold), 1e-6f,
                "展示层级面对已是 SemiBold 的字形文件不应重复增重");
        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aabold.fnt", orbitronBold), 1e-6f,
                "粗体角色面对已是 Bold 的字形文件不应重复增重");
        assertEquals(boldWeight, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aabold.fnt", orbitronSemiBold), 1e-6f,
                "粗体角色回退到 SemiBold 文件时仍应补充粗体矢量增重");
    }
}
