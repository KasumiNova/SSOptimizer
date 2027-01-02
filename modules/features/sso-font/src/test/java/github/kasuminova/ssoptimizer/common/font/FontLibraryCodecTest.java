package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class FontLibraryCodecTest {

    @Test
    void parseAndEncodeFontIdSupportFaceIndexNamedInstanceWeightAndHashInFileName() {
        final Path root = Path.of("/game/ssoptimizer/fonts");
        final Path hashFile = root.resolve("Font#1.ttc");

        final String encoded = FontLibraryImpl.encodeFontId(
                FontChoice.Source.FONT_DIR, root, hashFile, 2, 3, 650);
        assertEquals("fonts:Font#1.ttc#2@inst=3@wght=650", encoded);

        final FontLibraryImpl.ParsedFontId parsed = FontLibraryImpl.parseFontId(encoded);
        assertNotNull(parsed);
        assertEquals(FontChoice.Source.FONT_DIR, parsed.source());
        assertEquals("Font#1.ttc", parsed.rawPath());
        assertEquals(2, parsed.faceIndex());
        assertEquals(3, parsed.namedInstanceIndex());
        assertEquals(650, parsed.weightOverride());

        final String hashFaceZero = FontLibraryImpl.encodeFontId(
                FontChoice.Source.FONT_DIR, root, hashFile, 0, 0, 0);
        assertEquals("fonts:Font#1.ttc#0", hashFaceZero);
        final FontLibraryImpl.ParsedFontId parsedZero = FontLibraryImpl.parseFontId(hashFaceZero);
        assertNotNull(parsedZero);
        assertEquals("Font#1.ttc", parsedZero.rawPath());
        assertEquals(0, parsedZero.faceIndex());

        assertNull(FontLibraryImpl.parseFontId("default"));
        assertNull(FontLibraryImpl.parseFontId("fonts:   "));
    }

    @Test
    void formatFileDisplayNamesDisambiguatesDuplicateLocalizedTtcFamilies() {
        final List<NativeFontFaceInfo> faces = List.of(
                new NativeFontFaceInfo(0, 0, "Heiti SC", "萝莉体 第二版", "Light", "常规",
                        "STHeitiSC-Light", 400, false, 0, 0, true),
                new NativeFontFaceInfo(1, 0, "Heiti K", "萝莉体 第二版", "Light", "常规",
                        "STHeitiK-Light", 400, false, 0, 0, true),
                new NativeFontFaceInfo(2, 0, "Heiti J", "萝莉体 第二版", "Light", "常规",
                        "STHeitiJ-Light", 400, false, 0, 0, true),
                new NativeFontFaceInfo(3, 0, "Heiti TC", "萝莉体 第二版", "Light", "常规",
                        "STHeitiTC-Light", 400, false, 0, 0, true)
        );

        final List<String> names = FontLibraryImpl.formatFileDisplayNames(faces, "萝莉体 第二版");
        assertEquals(
                List.of(
                        "萝莉体 第二版 (Heiti SC) [400]",
                        "萝莉体 第二版 (Heiti K) [400]",
                        "萝莉体 第二版 (Heiti J) [400]",
                        "萝莉体 第二版 (Heiti TC) [400]"
                ),
                names
        );
    }

    @Test
    void formatFileDisplayNamesShowsVariableAxisAndNamedInstanceWeights() {
        final List<NativeFontFaceInfo> faces = List.of(
                new NativeFontFaceInfo(0, 0, "Noto Sans SC", "思源黑体", "Regular", "常规",
                        "NotoSansSC-Regular", 400, true, 100, 900, true),
                new NativeFontFaceInfo(0, 1, "Noto Sans SC", "思源黑体", "Light", "Light",
                        "NotoSansSC-Light", 300, true, 100, 900, true),
                new NativeFontFaceInfo(0, 2, "Noto Sans SC", "思源黑体", "Bold", "Bold",
                        "NotoSansSC-Bold", 700, true, 100, 900, true)
        );

        final List<String> names = FontLibraryImpl.formatFileDisplayNames(faces, "NotoSansSC-VF");
        assertEquals(
                List.of(
                        "思源黑体 [可变 100-900]",
                        "思源黑体 Light [300]",
                        "思源黑体 Bold [700]"
                ),
                names
        );
    }

}
