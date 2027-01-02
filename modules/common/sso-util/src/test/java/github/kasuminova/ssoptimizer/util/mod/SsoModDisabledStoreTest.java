package github.kasuminova.ssoptimizer.util.mod;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SsoModDisabledStoreTest {

    @Test
    void roundTripsDisabledIdsWithEscapesAndDeduplication(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("disabled-sso-mods.json");
        assertTrue(SsoModDisabledStore.read(file).isEmpty());

        SsoModDisabledStore.write(file, List.of("sso-graphicslib-opt", "  sso-graphicslib-opt ", "", "mod\"quote\\slash"));
        Set<String> readBack = SsoModDisabledStore.read(file);
        assertEquals(Set.of("sso-graphicslib-opt", "mod\"quote\\slash"), readBack);
    }

    @Test
    void skipsUnknownJsonFieldsAndDecodesUnicodeEscapes() throws IOException {
        String raw = """
                {
                  "meta": {"note": "skip", "list": [1, true, null]},
                  "disabledMods": ["alpha\\u002dbeta", "gamma"]
                }
                """;
        assertEquals(Set.of("alpha-beta", "gamma"), SsoModDisabledStore.parseJson(raw));
    }

    @Test
    void rejectsMalformedJson() {
        assertThrows(IOException.class, () -> SsoModDisabledStore.parseJson("{ \"disabledMods\": [\"unclosed\" }"));
        assertThrows(IOException.class, () -> SsoModDisabledStore.parseJson("not-json"));
        assertThrows(IOException.class, () -> SsoModDisabledStore.parseJson("{\"disabledMods\":[]} trailing"));
        assertThrows(IOException.class, () -> SsoModDisabledStore.parseJson("{\"other\": tru, \"disabledMods\":[]}"));
    }

}
