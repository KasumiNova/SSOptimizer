package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FontLibraryTest {

    @TempDir
    Path tempDir;

    @Test
    void parseAndEncodeFontIdsHandleSourcesAndFaceIndices() {
        final Path root = tempDir.resolve("fonts");
        final Path file = root.resolve("sub").resolve("NotoSansCJK.ttc");

        final String fontsId0 = FontLibraryImpl.encodeFontId(FontChoice.Source.FONT_DIR, root, file, 0);
        assertEquals("fonts:sub/NotoSansCJK.ttc", fontsId0);
        final FontLibraryImpl.ParsedFontId parsed0 = FontLibraryImpl.parseFontId(fontsId0);
        assertNotNull(parsed0);
        assertEquals(FontChoice.Source.FONT_DIR, parsed0.source());
        assertEquals("sub/NotoSansCJK.ttc", parsed0.rawPath());
        assertEquals(0, parsed0.faceIndex());

        final String systemId2 = FontLibraryImpl.encodeFontId(FontChoice.Source.SYSTEM, null, file, 2);
        assertTrue(systemId2.startsWith("system:"));
        assertTrue(systemId2.endsWith("#2"));
        final FontLibraryImpl.ParsedFontId parsed2 = FontLibraryImpl.parseFontId(systemId2);
        assertNotNull(parsed2);
        assertEquals(FontChoice.Source.SYSTEM, parsed2.source());
        assertEquals(2, parsed2.faceIndex());
        assertFalse(parsed2.rawPath().endsWith("#2"));
    }

    @Test
    void parseFontIdHandlesDefaultsAndNonNumericHashNames() {
        assertNull(FontLibraryImpl.parseFontId(null));
        assertNull(FontLibraryImpl.parseFontId(""));
        assertNull(FontLibraryImpl.parseFontId("default"));

        final FontLibraryImpl.ParsedFontId hashName = FontLibraryImpl.parseFontId("fonts:my#font.ttf");
        assertNotNull(hashName);
        assertEquals("my#font.ttf", hashName.rawPath());
        assertEquals(0, hashName.faceIndex());

        final Path numericHashFile = tempDir.resolve("fonts").resolve("font#2.ttf");
        final String encodedHash = FontLibraryImpl.encodeFontId(
                FontChoice.Source.FONT_DIR, tempDir.resolve("fonts"), numericHashFile, 0);
        assertEquals("fonts:font#2.ttf#0", encodedHash);
        final FontLibraryImpl.ParsedFontId parsedHash = FontLibraryImpl.parseFontId(encodedHash);
        assertNotNull(parsedHash);
        assertEquals("font#2.ttf", parsedHash.rawPath());
        assertEquals(0, parsedHash.faceIndex());
    }

    @Test
    void isCjkCodePointCoversIdeographsAndChinesePunctuation() {
        assertTrue(TtfGlyphProvider.isCjkCodePoint('星'));
        assertTrue(TtfGlyphProvider.isCjkCodePoint('。'));
        assertTrue(TtfGlyphProvider.isCjkCodePoint('，'));
        assertTrue(TtfGlyphProvider.isCjkCodePoint('—'));
        assertTrue(TtfGlyphProvider.isCjkCodePoint('“'));
        assertFalse(TtfGlyphProvider.isCjkCodePoint('A'));
        assertFalse(TtfGlyphProvider.isCjkCodePoint('0'));
        assertFalse(TtfGlyphProvider.isCjkCodePoint(' '));
    }

}
