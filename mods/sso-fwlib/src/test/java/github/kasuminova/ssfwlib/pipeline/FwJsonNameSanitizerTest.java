package github.kasuminova.ssfwlib.pipeline;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

final class FwJsonNameSanitizerTest {

    private static final RuntimeSymbolTranslator STUB_OBF_TRANSLATOR = new RuntimeSymbolTranslator() {

        @Override
        public String namespace() {
            return "obf";
        }

        @Override
        public @Nullable String translateInternalClassName(final @Nullable String internalName) {
            return internalName;
        }

        @Override
        public @Nullable String translateDescriptor(final @Nullable String descriptor) {
            return descriptor;
        }

        @Override
        public @Nullable String translateMemberName(final @Nullable Class<?> owner,
                                                    final @Nullable String rawName,
                                                    final @Nullable String descriptor,
                                                    final boolean method) {
            if (rawName == null) {
                return null;
            }
            if (method && ("<init>".equals(rawName) || "<clinit>".equals(rawName))) {
                return rawName;
            }
            for (int i = 0; i < rawName.length(); i++) {
                final char c = rawName.charAt(i);
                if (c == '.' || c == ';' || c == '[' || c == '/' || (method && (c == '<' || c == '>'))) {
                    return "$sso$encoded$" + rawName.replace('.', '_');
                }
            }
            return rawName;
        }

    };

    @Test
    void rewritesOnlyIllegalJvmNamesWithoutMutatingInput() throws Exception {
        final JSONObject attrInput = new JSONObject();
        attrInput.put("VALID_OBF", "oÔ0000");
        attrInput.put("SHIP_SYSTEM_SPEC_EFFECT_COLOR_1", "do.super");
        attrInput.put("BEAM_WEAPON_SPRITE", "private.return$interface");
        attrInput.put("NON_STRING", 42);

        final var attrResult = FwJsonNameSanitizer.sanitize(attrInput, STUB_OBF_TRANSLATOR, false);
        assertNotSame(attrInput, attrResult.sanitized());
        assertEquals("do.super", attrInput.getString("SHIP_SYSTEM_SPEC_EFFECT_COLOR_1"));
        assertEquals(3, attrResult.totalStrings());
        assertEquals(2, attrResult.rewrittenCount());
        assertEquals("oÔ0000", attrResult.sanitized().getString("VALID_OBF"));
        assertEquals("$sso$encoded$do_super", attrResult.sanitized().getString("SHIP_SYSTEM_SPEC_EFFECT_COLOR_1"));
        assertEquals("$sso$encoded$private_return$interface", attrResult.sanitized().getString("BEAM_WEAPON_SPRITE"));
        assertEquals(42, attrResult.sanitized().getInt("NON_STRING"));

        final JSONObject methodInput = new JSONObject();
        methodInput.put("HULL_STYLE_GET_SHIELD_INNER_COLOR", "this.new");
        methodInput.put("LEGAL_METHOD", "o00000");
        methodInput.put("CTOR_LITERAL", "<init>");

        final var methodResult = FwJsonNameSanitizer.sanitize(methodInput, STUB_OBF_TRANSLATOR, true);
        assertEquals(3, methodResult.totalStrings());
        assertEquals(1, methodResult.rewrittenCount());
        assertEquals("$sso$encoded$this_new", methodResult.sanitized().getString("HULL_STYLE_GET_SHIELD_INNER_COLOR"));
        assertEquals("o00000", methodResult.sanitized().getString("LEGAL_METHOD"));
        assertEquals("<init>", methodResult.sanitized().getString("CTOR_LITERAL"));
    }

}
