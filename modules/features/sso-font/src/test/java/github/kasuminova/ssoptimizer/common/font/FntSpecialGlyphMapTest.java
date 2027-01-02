package github.kasuminova.ssoptimizer.common.font;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FntSpecialGlyphMapTest {

    @Test
    void hidesBracesAcrossAllFntVariantsWithoutAffectingNormalPunctuation() {
        final FntSpecialGlyphMap.GlyphEntry[] visibleBraceEntries = new FntSpecialGlyphMap.GlyphEntry[128];
        visibleBraceEntries[32] = entry(32, 0.5f, 0.5f, 1, 1, 4);
        visibleBraceEntries['.'] = entry('.', 0.1f, 0.1f, 1, 1, 3);
        visibleBraceEntries['{'] = entry('{', 0.2f, 0.2f, 5, 12, 4);
        visibleBraceEntries['}'] = entry('}', 0.3f, 0.2f, 5, 12, 4);

        final FntSpecialGlyphMap visibleMap = FntSpecialGlyphMap.extract(visibleBraceEntries);
        assertEquals(FntSpecialGlyphMap.ACTION_NORMAL, visibleMap.resolve('.'));
        assertFalse(visibleMap.isBlank('.'));
        assertEquals(FntSpecialGlyphMap.ACTION_ZERO_WIDTH, visibleMap.resolve('{'));
        assertEquals(FntSpecialGlyphMap.ACTION_ZERO_WIDTH, visibleMap.resolve('}'));
        assertTrue(visibleMap.isBlank('{'));
        assertTrue(visibleMap.isBlank('}'));

        final FntSpecialGlyphMap.GlyphEntry[] sharedSpaceRect = new FntSpecialGlyphMap.GlyphEntry[128];
        sharedSpaceRect[32] = entry(32, 0.8f, 0.4f, 1, 1, 4);
        sharedSpaceRect['{'] = entry('{', 0.8f, 0.4f, 1, 1, 4);
        sharedSpaceRect['}'] = entry('}', 0.8f, 0.4f, 1, 1, 4);
        final FntSpecialGlyphMap remappedMap = FntSpecialGlyphMap.extract(sharedSpaceRect);
        assertEquals(FntSpecialGlyphMap.ACTION_ZERO_WIDTH, remappedMap.resolve('{'));
        assertEquals(FntSpecialGlyphMap.ACTION_ZERO_WIDTH, remappedMap.resolve('}'));
    }

    @Test
    void extractsVisibleSharedRectRemappingControlAdvanceAndUnicodeWhitespaceActions() {
        final FntSpecialGlyphMap.GlyphEntry[] entries = new FntSpecialGlyphMap.GlyphEntry[256];
        entries[9] = entry(9, 0.1f, 0.1f, 1, 1, 16);
        entries[13] = entry(13, 0.1f, 0.1f, 1, 1, 0);
        entries[32] = entry(32, 0.5f, 0.5f, 1, 1, 4);
        entries['A'] = entry('A', 0.25f, 0.25f, 9, 12, 10);
        entries[200] = entry(200, 0.25f, 0.25f, 9, 12, 10);

        final FntSpecialGlyphMap map = FntSpecialGlyphMap.extract(entries);

        assertEquals(FntSpecialGlyphMap.ACTION_CONTROL_ADVANCE, map.resolve(9));
        assertEquals(16, map.controlAdvance(9));
        assertTrue(map.isBlank(9));
        assertEquals(FntSpecialGlyphMap.ACTION_ZERO_WIDTH, map.resolve(13));
        assertEquals('A', map.resolve(200));
        assertEquals(FntSpecialGlyphMap.ACTION_SPACE, map.resolve(0x00A0));
        assertEquals(FntSpecialGlyphMap.ACTION_ZERO_WIDTH, map.resolve(0x200B));
        assertEquals(FntSpecialGlyphMap.ACTION_FULLWIDTH_SPACE, map.resolve(0x3000));
    }

    private static FntSpecialGlyphMap.GlyphEntry entry(final int cp,
                                                       final float texX,
                                                       final float texY,
                                                       final int width,
                                                       final int height,
                                                       final int logicalAdvance) {
        return new FntSpecialGlyphMap.GlyphEntry(cp, texX, texY, width, height, logicalAdvance);
    }

}
