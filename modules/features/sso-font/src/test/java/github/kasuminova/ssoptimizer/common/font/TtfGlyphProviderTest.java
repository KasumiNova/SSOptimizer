package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.queue.GlCommand;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderFrame;
import github.kasuminova.flare2d.bridge.opengl.queue.RenderQueue;
import github.kasuminova.ssoptimizer.common.font.atlas.DynamicGlyphAtlas;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphMetrics;
import github.kasuminova.ssoptimizer.common.runtime.EffectiveScreenScale;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TtfGlyphProviderTest {

    private static final String VICTOR_PATH           = "graphics/fonts/victor10.fnt";
    private static final String INSIGNIA_PATH         = "graphics/fonts/insignia15LTaa.fnt";
    private static final String ORBITRON_COMPACT_PATH = "graphics/fonts/orbitron12condensed.fnt";
    private static final String ORBITRON_LARGE_PATH   = "graphics/fonts/orbitron20aa.fnt";
    private static final String ARIAL_BOLD_PATH       = "graphics/fonts/arial12bold.fnt";

    private static FontRenderProfile neutralProfile() {
        final EnumMap<FontRole, FontRenderProfile.RoleSettings> roles = new EnumMap<>(FontRole.class);
        for (final FontRole role : FontRole.values()) {
            if (role.concrete()) {
                roles.put(role, new FontRenderProfile.RoleSettings(List.of(), 1.0f, 0));
            }
        }
        return new FontRenderProfile(
                List.of(),
                roles,
                1.0f, 1.0f, 1.0f, 0.0f,
                1.0f, 0.0f, 0.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );
    }

    private static final class FakeBackend implements TtfGlyphProvider.TtfRasterBackend {

        final List<int[]>   rasterizeCalls   = new ArrayList<>();
        final List<Long>    rasterizeFaces   = new ArrayList<>();
        final AtomicInteger createFaceCalls  = new AtomicInteger();
        final AtomicInteger destroyFaceCalls = new AtomicInteger();

        final Map<Long, String>  faceFiles       = new HashMap<>();
        final Map<Long, Float>   faceSizes       = new HashMap<>();
        final Map<Long, Integer> scriptedKerning = new HashMap<>();

        final Map<String, Set<Integer>>        missingByFile   = new HashMap<>();
        final Map<Integer, NativeGlyphMetrics> scriptedMetrics = new HashMap<>();

        @Nullable
        NativeGlyphBitmap forcedInk;

        void markMissing(final String fileName, final int codePoint) {
            missingByFile.computeIfAbsent(fileName, ignored -> new HashSet<>()).add(codePoint);
        }

        @Override
        public long createFace(final Path fontFile, final float pixelSize) {
            final long handle = createFaceCalls.incrementAndGet();
            faceFiles.put(handle, fontFile.getFileName().toString());
            faceSizes.put(handle, pixelSize);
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
            final Set<Integer> missing = missingByFile.get(faceFiles.get(face));
            return missing == null || !missing.contains(codePoint);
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
            final float px = faceSizes.getOrDefault(face, 15.0f);
            if (px >= 48.0f) {
                final boolean cjk = TtfGlyphProvider.isCjkCodePoint(codePoint);
                final int h = Math.round(px * (cjk ? 0.83f : 0.67f));
                return new NativeGlyphMetrics(h, h, 1, baseline - h, h + 2);
            }
            return new NativeGlyphMetrics(8, 10, 1, baseline - 10, 12);
        }

        @Override
        public int getKerning(final long face, final int leftCodePoint, final int rightCodePoint) {
            return scriptedKerning.getOrDefault((((long) leftCodePoint) << 32) | rightCodePoint, 0);
        }

        @Override
        public NativeGlyphBitmap rasterize(final long face, final int codePoint,
                                           final int baseline, final float strokeWidthPx) {
            rasterizeCalls.add(new int[] {codePoint, baseline, Float.floatToIntBits(strokeWidthPx)});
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

    private static final class MinimalRenderQueue implements RenderQueue {

        private final AtomicInteger nextTexId = new AtomicInteger(100);
        private final RenderFrame   frame     = new RenderFrame();

        @Override
        public RenderFrame currentFrame() {
            return frame;
        }

        @Override
        public void submit(final GlCommand command) {
            frame.add(command);
        }

        @Override
        public void swapFrames() {
        }

        @Override
        public void swapFramesAndSync() {
        }

        @Override
        public <T extends @Nullable Object> T get(final Callable<T> getter) {
            throw new UnsupportedOperationException();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T extends @Nullable Object> T getUncounted(final Callable<T> getter) {
            return (T) Integer.valueOf(nextTexId.getAndIncrement());
        }

        @Override
        public void wait(final Runnable task) {
        }

        @Override
        public boolean isRenderThread() {
            return false;
        }

    }

    @TempDir
    Path fontDir;

    @BeforeEach
    void setUp() throws Exception {
        GL11.install(new MinimalRenderQueue());
        EffectiveScreenScale.setOverrideForTesting(1.0f);
        Files.createFile(fontDir.resolve("Oxanium-Medium.ttf"));
        Files.createFile(fontDir.resolve("lte50549.ttf"));
        Files.createFile(fontDir.resolve("orbitron-semibold.ttf"));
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
        font.addGlyph(glyph(125, 0, 0, 0, 0, 0));
        return font;
    }

    private static OriginalGameFontOverrides.FontOverrideSpec requireSpec(final String fontPath) {
        final OriginalGameFontOverrides.FontOverrideSpec spec = OriginalGameFontOverrides.specForPath(fontPath);
        assertNotNull(spec);
        return spec;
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
                requireSpec(fontPath),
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
        backend.markMissing("lte50549.ttf", '目');
        backend.scriptedMetrics.put((int) '目', new NativeGlyphMetrics(10, 14, 2, 1, 15));
        backend.forcedInk = new NativeGlyphBitmap(10, 14, new int[140], 2, 1, 15);

        final BitmapFont font = fixtureFont(INSIGNIA_PATH);
        font.addGlyph(glyph('目', 10, 14, 2, 2, 14));
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                font, requireSpec(INSIGNIA_PATH), fontDir,
                () -> atlas, backend, neutralProfile());

        final BitmapGlyph layoutGlyph = provider.layoutGlyph('目');
        final GlyphMetrics renderMetrics = provider.glyph('目');

        assertNotNull(layoutGlyph);
        assertNotNull(renderMetrics);
        assertEquals(15, layoutGlyph.getXOffset() + layoutGlyph.getXAdvance());
        assertEquals(15f, renderMetrics.xOffset() + renderMetrics.xAdvance(), 1e-6f);
    }

    @Test
    void bracesAlwaysRenderAsZeroWidthWithoutRasterizing() {
        final FakeBackend backend = new FakeBackend();
        final TtfGlyphProvider provider = provider(INSIGNIA_PATH, backend);

        final GlyphMetrics leftBrace = provider.glyph('{');
        assertNotNull(leftBrace);
        assertEquals(0f, leftBrace.width());
        assertEquals(0f, leftBrace.xOffset() + leftBrace.xAdvance(), 1e-6f);
        assertEquals(0, leftBrace.textureId());

        final GlyphMetrics rightBrace = provider.glyph('}');
        assertNotNull(rightBrace);
        assertEquals(0f, rightBrace.xOffset() + rightBrace.xAdvance(), 1e-6f);
        assertEquals(0f, rightBrace.width());
        assertTrue(backend.rasterizeCalls.isEmpty());
    }

    @Test
    void letterSpacingAndVerticalOffsetApplyConsistentlyToLayoutAndRender() {
        final FakeBackend backend = new FakeBackend();
        final FontRenderProfile adjusted = new FontRenderProfile(
                List.of(),
                Map.of(FontRole.BODY_REGULAR, new FontRenderProfile.RoleSettings(List.of(), 1.0f, 0)),
                1.0f, 1.0f, 1.0f, 0.0f,
                1.0f, 2.0f, -1.0f,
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
    void roleFontChainsRouteInOrderAndInheritGlobalChainWhenEmpty() throws Exception {
        Files.createFile(fontDir.resolve("CustomUi.ttf"));
        Files.createFile(fontDir.resolve("BodyCjk.ttf"));
        Files.createFile(fontDir.resolve("TitleLatin.ttf"));
        Files.createFile(fontDir.resolve("TitleCjk.ttf"));
        Files.createFile(fontDir.resolve("MonoCjk.ttf"));

        final EnumMap<FontRole, FontRenderProfile.RoleSettings> roles = new EnumMap<>(FontRole.class);
        roles.put(FontRole.TITLE_REGULAR, new FontRenderProfile.RoleSettings(
                List.of("fonts:TitleLatin.ttf", "fonts:TitleCjk.ttf"), 1.0f, 0));
        roles.put(FontRole.TACTICAL_MONO, new FontRenderProfile.RoleSettings(
                List.of("fonts:MonoCjk.ttf"), 1.0f, 0));

        final FontRenderProfile custom = new FontRenderProfile(
                List.of("fonts:CustomUi.ttf", "fonts:BodyCjk.ttf"),
                roles,
                1.0f, 0.65f, 1.45f, 0.0f,
                1.0f, 0.0f, 0.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );

        final FakeBackend bodyBackend = new FakeBackend();
        bodyBackend.markMissing("CustomUi.ttf", '星');
        final TtfGlyphProvider bodyProvider = provider(INSIGNIA_PATH, bodyBackend, custom);
        bodyProvider.glyph('A');
        assertEquals(bodyBackend.handleFor("CustomUi.ttf"), bodyBackend.rasterizeFaces.getLast());
        bodyProvider.glyph('星');
        assertEquals(bodyBackend.handleFor("BodyCjk.ttf"), bodyBackend.rasterizeFaces.getLast());

        final FakeBackend titleBackend = new FakeBackend();
        titleBackend.markMissing("TitleLatin.ttf", '星');
        final TtfGlyphProvider titleProvider = provider(ORBITRON_LARGE_PATH, titleBackend, custom);
        titleProvider.glyph('A');
        assertEquals(titleBackend.handleFor("TitleLatin.ttf"), titleBackend.rasterizeFaces.getLast());
        titleProvider.glyph('星');
        assertEquals(titleBackend.handleFor("TitleCjk.ttf"), titleBackend.rasterizeFaces.getLast());

        final FakeBackend monoBackend = new FakeBackend();
        final TtfGlyphProvider monoProvider = provider(VICTOR_PATH, monoBackend, custom);
        monoProvider.glyph('星');
        assertEquals(monoBackend.handleFor("MonoCjk.ttf"), monoBackend.rasterizeFaces.getLast());

        // 未单独配置 AUX_SMALL 时，自动继承全局默认字体链。
        final FakeBackend auxBackend = new FakeBackend();
        auxBackend.markMissing("CustomUi.ttf", '星');
        final TtfGlyphProvider auxProvider = provider(ARIAL_BOLD_PATH, auxBackend, custom);
        auxProvider.glyph('A');
        assertEquals(auxBackend.handleFor("CustomUi.ttf"), auxBackend.rasterizeFaces.getLast());
        auxProvider.glyph('星');
        assertEquals(auxBackend.handleFor("BodyCjk.ttf"), auxBackend.rasterizeFaces.getLast());
    }

    @Test
    void cjkCalibrationUsesSsoCanonicalTargetIgnoringLocalizedFntMetrics() throws Exception {
        Files.createFile(fontDir.resolve("MiSans-Regular.ttf"));
        final FakeBackend backend = new FakeBackend();
        backend.markMissing("lte50549.ttf", '汉');
        final BitmapFont font = fixtureFont(INSIGNIA_PATH);
        font.setLineHeight(22);
        font.setBase(19);
        for (final int cp : "汉界测港".codePoints().toArray()) {
            font.addGlyph(glyph(cp, 20, 21, 0, 0, 20));
            backend.scriptedMetrics.put(cp, new NativeGlyphMetrics(45, 45, 1, -40, 48));
        }
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(64, 16);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                font, requireSpec(INSIGNIA_PATH), fontDir,
                () -> atlas, backend, neutralProfile());

        assertNotNull(provider.glyph('汉'));
        final float expectedScale = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.BODY, 15, 15, 10.0f, 64.0f, 45.0f);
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
        final DynamicGlyphAtlas atlas = new DynamicGlyphAtlas(16, 1);
        final TtfGlyphProvider provider = new TtfGlyphProvider(
                fixtureFont(INSIGNIA_PATH),
                requireSpec(INSIGNIA_PATH),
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
    void fontRolesScaleIndependently() throws Exception {
        Files.createFile(fontDir.resolve("MiSans-Regular.ttf"));
        final EnumMap<FontRole, FontRenderProfile.RoleSettings> roles = new EnumMap<>(FontRole.class);
        roles.put(FontRole.TITLE_REGULAR, new FontRenderProfile.RoleSettings(List.of(), 0.85f, 0));
        roles.put(FontRole.BODY_REGULAR, new FontRenderProfile.RoleSettings(List.of(), 0.95f, 0));
        roles.put(FontRole.AUX_SMALL, new FontRenderProfile.RoleSettings(List.of(), 1.05f, 0));
        roles.put(FontRole.TACTICAL_MONO, new FontRenderProfile.RoleSettings(List.of(), 1.15f, 0));

        final FontRenderProfile profile = new FontRenderProfile(
                List.of(),
                roles,
                1.0f, 0.65f, 1.45f, 0.0f,
                0.90f, 0.0f, 0.0f,
                "auto", FontRenderProfile.FilterMode.AUTO
        );

        final TtfGlyphProvider title = provider(ORBITRON_LARGE_PATH, new FakeBackend(), profile);
        final float titlePrimaryCal = TtfGlyphProvider.computeCalibrationFactor(
                false, OriginalGameFontOverrides.FontSizeTier.LARGE, 20, 20, 13.0f, 64.0f, Math.round(64.0f * 0.67f));
        final float titleCjkCal = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.LARGE, 20, 20, 13.0f, 64.0f, Math.round(64.0f * 0.83f));
        assertEquals(20f * titlePrimaryCal * 0.85f,
                title.calibratedPixelSize(fontDir.resolve("orbitron-semibold.ttf"), 1000), 1e-3f);
        assertEquals(20f * titleCjkCal * 0.85f * 0.90f,
                title.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);

        final TtfGlyphProvider body = provider(INSIGNIA_PATH, new FakeBackend(), profile);
        final float bodyPrimaryCal = TtfGlyphProvider.computeCalibrationFactor(
                false, OriginalGameFontOverrides.FontSizeTier.BODY, 15, 15, 10.0f, 64.0f, Math.round(64.0f * 0.67f));
        final float bodyCjkCal = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.BODY, 15, 15, 10.0f, 64.0f, Math.round(64.0f * 0.83f));
        assertEquals(15f * bodyPrimaryCal * 0.95f,
                body.calibratedPixelSize(fontDir.resolve("lte50549.ttf"), 1000), 1e-3f);
        assertEquals(15f * bodyCjkCal * 0.95f * 0.90f,
                body.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);

        final TtfGlyphProvider aux = provider(ARIAL_BOLD_PATH, new FakeBackend(), profile);
        final float auxPrimaryCal = TtfGlyphProvider.computeCalibrationFactor(
                false, OriginalGameFontOverrides.FontSizeTier.COMPACT, 12, 15, 9.0f, 64.0f, Math.round(64.0f * 0.67f));
        final float auxCjkCal = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.COMPACT, 12, 15, 9.0f, 64.0f, Math.round(64.0f * 0.83f));
        assertEquals(12f * auxPrimaryCal * 1.05f,
                aux.calibratedPixelSize(fontDir.resolve("lte50549.ttf"), 1000), 1e-3f);
        assertEquals(12f * auxCjkCal * 1.05f * 0.90f,
                aux.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);

        final TtfGlyphProvider small = provider(VICTOR_PATH, new FakeBackend(), profile);
        final float smallPrimaryCal = TtfGlyphProvider.computeCalibrationFactor(
                false, OriginalGameFontOverrides.FontSizeTier.SMALL, 10, 9, 5.0f, 64.0f, Math.round(64.0f * 0.67f));
        final float smallCjkCal = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.SMALL, 10, 9, 5.0f, 64.0f, Math.round(64.0f * 0.83f));
        assertEquals(10f * smallPrimaryCal * 1.15f,
                small.calibratedPixelSize(fontDir.resolve("Oxanium-Medium.ttf"), 1000), 1e-3f);
        assertEquals(10f * smallCjkCal * 1.15f,
                small.calibratedPixelSize(fontDir.resolve("MiSans-Regular.ttf"), 1000), 1e-3f);
    }

    @Test
    void roleEmboldenDifferentiatesRolesAndAvoidsDoubleBolding() {
        final Path misansRegular = fontDir.resolve("MiSans-Regular.ttf");
        final Path orbitronSemiBold = fontDir.resolve("orbitron-semibold.ttf");
        final Path orbitronBold = fontDir.resolve("orbitron-bold.ttf");

        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(INSIGNIA_PATH, misansRegular), 1e-6f);
        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/insignia21LTaa.fnt", misansRegular), 1e-6f);
        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(VICTOR_PATH, misansRegular), 1e-6f);

        final float displayWeight = TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aa.fnt", misansRegular);
        final float boldWeight = TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aabold.fnt", misansRegular);
        assertTrue(displayWeight > 0.0f);
        assertTrue(boldWeight > displayWeight);

        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aa.fnt", orbitronSemiBold), 1e-6f);
        assertEquals(0.0f, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aabold.fnt", orbitronBold), 1e-6f);
        assertEquals(boldWeight, TtfGlyphProvider.roleEmboldenLogicalPx(
                "graphics/fonts/orbitron20aabold.fnt", orbitronSemiBold), 1e-6f);
    }

    @Test
    void resolveWeightPlanHandlesVariableAndStaticFontsCorrectly() {
        final Path variablePath = fontDir.resolve("NotoSansSC-VF.ttf");
        final Path staticRegularPath = fontDir.resolve("MiSans-Regular.ttf");
        final Path staticBoldPath = fontDir.resolve("MiSans-Bold.ttf");

        final FontFaceRef vfRef = new FontFaceRef(variablePath, 0, 0, 0, 400, true, true);
        final TtfGlyphProvider.WeightPlan vfRoleWeight = TtfGlyphProvider.resolveWeightPlan(
                INSIGNIA_PATH, false, 650, 0.05f, vfRef);
        assertEquals(650, vfRoleWeight.variableWeightOverride());
        assertEquals(0.05f, vfRoleWeight.emboldenLogicalPx(), 1e-6f);

        final TtfGlyphProvider.WeightPlan vfDefaultBold = TtfGlyphProvider.resolveWeightPlan(
                "graphics/fonts/orbitron20aabold.fnt", true, 0, 0.0f, vfRef);
        assertEquals(700, vfDefaultBold.variableWeightOverride());
        assertEquals(0.0f, vfDefaultBold.emboldenLogicalPx(), 1e-6f);

        final FontFaceRef staticRegRef = new FontFaceRef(staticRegularPath, 0, 0, 0, 400, false, true);
        final TtfGlyphProvider.WeightPlan staticComp = TtfGlyphProvider.resolveWeightPlan(
                INSIGNIA_PATH, false, 700, 0.1f, staticRegRef);
        assertEquals(0, staticComp.variableWeightOverride());
        assertEquals(0.1f + (300 / 1000.0f) * 0.95f, staticComp.emboldenLogicalPx(), 1e-5f);

        final FontFaceRef staticBoldRef = new FontFaceRef(staticBoldPath, 0, 0, 0, 700, false, true);
        final TtfGlyphProvider.WeightPlan noDoubleBold = TtfGlyphProvider.resolveWeightPlan(
                "graphics/fonts/orbitron20aabold.fnt", true, 0, 0.05f, staticBoldRef);
        assertEquals(0, noDoubleBold.variableWeightOverride());
        assertEquals(0.05f, noDoubleBold.emboldenLogicalPx(), 1e-6f);

        final TtfGlyphProvider.WeightPlan noExtraOnHeavierTarget = TtfGlyphProvider.resolveWeightPlan(
                INSIGNIA_PATH, false, 600, 0.0f, staticBoldRef);
        assertEquals(0, noExtraOnHeavierTarget.variableWeightOverride());
        assertEquals(0.0f, noExtraOnHeavierTarget.emboldenLogicalPx(), 1e-6f);
    }

    @Test
    void roleStyleOverridesApplyIndependentlyWhileUnsetRolesInheritGlobal() {
        final FontRenderProfile.RenderStyle global = new FontRenderProfile.RenderStyle(
                1.0f, 0.65f, 1.45f, 0.0f, 1.0f, 0.0f, -0.6f, "auto", FontRenderProfile.FilterMode.LINEAR);
        final FontRenderProfile.RenderStyle monoOverride = new FontRenderProfile.RenderStyle(
                0.5f, 0.40f, 1.75f, 0.25f, 1.0f, 2.0f, 0.4f, "mono", FontRenderProfile.FilterMode.NEAREST);

        final FontRenderProfile profile = new FontRenderProfile(
                List.of(),
                Map.of(
                        FontRole.TACTICAL_MONO,
                        new FontRenderProfile.RoleSettings(List.of(), 1.0f, 0, monoOverride)
                ),
                global
        );

        final TtfGlyphProvider mono = provider(VICTOR_PATH, new FakeBackend(), profile);
        final TtfGlyphProvider body = provider(INSIGNIA_PATH, new FakeBackend(), profile);

        assertEquals(0.5f, mono.borderStrokeWidthLogicalPx(), 1e-6f);
        assertEquals(0.40f, mono.borderAlphaScale(), 1e-6f);
        assertEquals(0.4f, mono.verticalOffsetPx(), 1e-6f);
        final BitmapGlyph monoA = mono.layoutGlyph('A');
        assertNotNull(monoA);
        assertEquals(14, monoA.getXOffset() + monoA.getXAdvance());

        assertEquals(1.0f, body.borderStrokeWidthLogicalPx(), 1e-6f);
        assertEquals(0.65f, body.borderAlphaScale(), 1e-6f);
        assertEquals(-0.6f, body.verticalOffsetPx(), 1e-6f);
        final BitmapGlyph bodyA = body.layoutGlyph('A');
        assertNotNull(bodyA);
        assertEquals(12, bodyA.getXOffset() + bodyA.getXAdvance());
    }

}
