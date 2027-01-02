package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FontRoleOverridesTest {

    @Test
    void encodeAndDecodeRoundTripValidFieldsAndIgnoreInvalidEntries() {
        final FontRoleOverrides overrides = FontRoleOverrides.EMPTY
                .withInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE, 110)
                .withInt(SsoConfigSchema.FONT_VERTICAL_OFFSET, -5)
                .withInt(SsoConfigSchema.FONT_WEIGHT, 25)
                .withString(SsoConfigSchema.FONT_HINTING, "MONO")
                .withString(SsoConfigSchema.FONT_FILTER_MODE, "nearest");

        final String encoded = overrides.encode();
        assertEquals("cjkSizeScale=110;verticalOffset=-5;weight=25;hinting=mono;filterMode=nearest", encoded);
        assertEquals(overrides, FontRoleOverrides.decode(encoded));

        final FontRoleOverrides dirty = FontRoleOverrides.decode(
                "cjkSizeScale=999;unknownKey=12;weight=35;hinting=invalid;filterMode=LINEAR;broken");
        assertFalse(dirty.hasOverride(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertTrue(dirty.hasOverride(SsoConfigSchema.FONT_WEIGHT));
        assertEquals(35, dirty.resolveInt(SsoConfigSchema.FONT_WEIGHT, SsoConfigData.defaults()));
        assertFalse(dirty.hasOverride(SsoConfigSchema.FONT_HINTING));
        assertEquals("linear", dirty.resolveString(SsoConfigSchema.FONT_FILTER_MODE, SsoConfigData.defaults()));
    }

    @Test
    void unsetFieldsInheritFromGlobalConfigAndWithoutRestoresInheritance() {
        final SsoConfigData global = SsoConfigData.defaults()
                .with(SsoConfigSchema.FONT_GAMMA, 175)
                .with(SsoConfigSchema.FONT_WEIGHT, 15)
                .with(SsoConfigSchema.FONT_HINTING, "normal");

        final FontRoleOverrides overridden = FontRoleOverrides.EMPTY
                .withInt(SsoConfigSchema.FONT_WEIGHT, 40);
        assertEquals(175, overridden.resolveInt(SsoConfigSchema.FONT_GAMMA, global));
        assertEquals(40, overridden.resolveInt(SsoConfigSchema.FONT_WEIGHT, global));
        assertEquals("normal", overridden.resolveString(SsoConfigSchema.FONT_HINTING, global));

        final FontRoleOverrides cleared = overridden.without(SsoConfigSchema.FONT_WEIGHT);
        assertTrue(cleared.isEmpty());
        assertEquals("", cleared.encode());
        assertEquals(15, cleared.resolveInt(SsoConfigSchema.FONT_WEIGHT, global));
    }

}
