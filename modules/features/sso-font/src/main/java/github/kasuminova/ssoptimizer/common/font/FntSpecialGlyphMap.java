package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

final class FntSpecialGlyphMap {

    static final int ACTION_NORMAL          = 0;
    static final int ACTION_ZERO_WIDTH      = -1;
    static final int ACTION_SPACE           = -2;
    static final int ACTION_FULLWIDTH_SPACE = -3;
    static final int ACTION_CONTROL_ADVANCE = -4;

    private static final int SPACE_CODE_POINT        = 32;
    private static final int LEFT_BRACE_CODE_POINT   = '{';
    private static final int RIGHT_BRACE_CODE_POINT  = '}';
    private static final int DELETE_CODE_POINT       = 127;
    private static final int NBSP_CODE_POINT         = 0x00A0;
    private static final int ZWSP_CODE_POINT         = 0x200B;
    private static final int IDEOGRAPHIC_SPACE_CP    = 0x3000;
    private static final int BOM_CODE_POINT          = 0xFEFF;
    private static final int MISSING_ACTION_SENTINEL = Integer.MIN_VALUE;

    private final Int2IntOpenHashMap actions;
    private final Int2IntOpenHashMap controlAdvances;

    private FntSpecialGlyphMap(final Int2IntOpenHashMap actions, final Int2IntOpenHashMap controlAdvances) {
        this.actions = actions;
        this.controlAdvances = controlAdvances;
    }

    static FntSpecialGlyphMap empty() {
        final Int2IntOpenHashMap map = new Int2IntOpenHashMap(4);
        map.defaultReturnValue(MISSING_ACTION_SENTINEL);
        return new FntSpecialGlyphMap(map, new Int2IntOpenHashMap(2));
    }

    static FntSpecialGlyphMap extract(final @Nullable BitmapFont baseFont) {
        if (baseFont == null) {
            return empty();
        }
        final BitmapGlyph[] glyphs = baseFont.getGlyphs();
        if (glyphs == null || glyphs.length == 0) {
            return empty();
        }
        final @Nullable GlyphEntry[] entries = new @Nullable GlyphEntry[glyphs.length];
        for (int cp = 0; cp < glyphs.length; cp++) {
            final BitmapGlyph glyph = glyphs[cp];
            if (glyph != null) {
                entries[cp] = new GlyphEntry(
                        cp,
                        glyph.getTexX(),
                        glyph.getTexY(),
                        glyph.getWidth(),
                        glyph.getHeight(),
                        glyph.getXOffset() + glyph.getXAdvance()
                );
            }
        }
        return extract(entries);
    }

    static FntSpecialGlyphMap extract(final @Nullable GlyphEntry @Nullable [] entries) {
        final Int2IntOpenHashMap map = new Int2IntOpenHashMap(16);
        map.defaultReturnValue(MISSING_ACTION_SENTINEL);
        final Int2IntOpenHashMap controlAdvances = new Int2IntOpenHashMap(4);
        if (entries == null || entries.length == 0) {
            return new FntSpecialGlyphMap(map, controlAdvances);
        }

        final GlyphEntry space = SPACE_CODE_POINT < entries.length ? entries[SPACE_CODE_POINT] : null;
        final Long2IntOpenHashMap rectOwner = new Long2IntOpenHashMap(256);
        rectOwner.defaultReturnValue(-1);

        for (int cp = 0; cp < entries.length; cp++) {
            final GlyphEntry entry = entries[cp];
            if (entry == null || cp == SPACE_CODE_POINT) {
                continue;
            }
            if (cp == LEFT_BRACE_CODE_POINT || cp == RIGHT_BRACE_CODE_POINT) {
                continue;
            }
            if (cp < SPACE_CODE_POINT || cp == DELETE_CODE_POINT) {
                if (entry.logicalAdvance() <= 0) {
                    map.put(cp, ACTION_ZERO_WIDTH);
                } else {
                    map.put(cp, ACTION_CONTROL_ADVANCE);
                    controlAdvances.put(cp, entry.logicalAdvance());
                }
                continue;
            }
            if (cp == NBSP_CODE_POINT || cp == ZWSP_CODE_POINT
                    || cp == IDEOGRAPHIC_SPACE_CP || cp == BOM_CODE_POINT) {
                continue;
            }
            if (entry.width() <= 0 || entry.height() <= 0) {
                map.put(cp, entry.logicalAdvance() <= 0 ? ACTION_ZERO_WIDTH : ACTION_SPACE);
                continue;
            }
            if (space != null && sharesRect(entry, space)) {
                map.put(cp, entry.logicalAdvance() <= 0 ? ACTION_ZERO_WIDTH : ACTION_SPACE);
                continue;
            }
            if (entry.width() > 1 || entry.height() > 1) {
                final long rectKey = packRectKey(entry);
                final int owner = rectOwner.get(rectKey);
                if (owner < 0) {
                    rectOwner.put(rectKey, cp);
                } else if (owner != cp && sharesRect(entry, entries[owner])) {
                    map.put(cp, owner);
                }
            }
        }
        return new FntSpecialGlyphMap(map, controlAdvances);
    }

    int controlAdvance(final int codePoint) {
        return controlAdvances.get(codePoint);
    }

    int resolve(final int codePoint) {
        // 游戏文本与各汉化包将 '{' / '}' 用作不可见高亮与分词边界标记，所有受管字体统一隐藏。
        if (codePoint == LEFT_BRACE_CODE_POINT || codePoint == RIGHT_BRACE_CODE_POINT) {
            return ACTION_ZERO_WIDTH;
        }
        if (codePoint == NBSP_CODE_POINT) {
            return ACTION_SPACE;
        }
        if (codePoint == ZWSP_CODE_POINT || codePoint == BOM_CODE_POINT) {
            return ACTION_ZERO_WIDTH;
        }
        if (codePoint == IDEOGRAPHIC_SPACE_CP) {
            return ACTION_FULLWIDTH_SPACE;
        }
        final int mapped = actions.get(codePoint);
        return mapped == MISSING_ACTION_SENTINEL ? ACTION_NORMAL : mapped;
    }

    boolean isBlank(final int codePoint) {
        final int action = resolve(codePoint);
        return action == ACTION_ZERO_WIDTH
                || action == ACTION_SPACE
                || action == ACTION_FULLWIDTH_SPACE
                || action == ACTION_CONTROL_ADVANCE;
    }

    private static boolean sharesRect(final @Nullable GlyphEntry a, final @Nullable GlyphEntry b) {
        return a != null
                && b != null
                && a.width() == b.width()
                && a.height() == b.height()
                && Float.compare(a.texX(), b.texX()) == 0
                && Float.compare(a.texY(), b.texY()) == 0;
    }

    private static long packRectKey(final GlyphEntry entry) {
        final long xy = (((long) Float.floatToIntBits(entry.texX())) << 32)
                ^ (Float.floatToIntBits(entry.texY()) & 0xFFFFFFFFL);
        final long wh = (((long) entry.width()) << 16) ^ entry.height();
        return xy ^ Long.rotateLeft(wh, 17);
    }

    record GlyphEntry(
            int codePoint,
            float texX,
            float texY,
            int width,
            int height,
            int logicalAdvance
    ) {
    }

}
