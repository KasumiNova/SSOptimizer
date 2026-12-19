package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TargetResolverTest {

    @Test
    void resolveDevSelectsExactVersionMapping(@TempDir Path home) throws IOException {
        Path mappings = Files.createDirectories(home.resolve("mappings"));
        Path map098 = Files.writeString(mappings.resolve("0.98a-RC8.tiny.gz"), "a");
        Path map0985 = Files.writeString(mappings.resolve("0.98.5a-RC10.tiny.gz"), "b");

        TargetBundle bundle098 = TargetResolver.resolveDev(home, "0.98a-RC8");
        assertEquals(map098, bundle098.mapping());
        assertEquals(home.resolve("payload.jar"), bundle098.payload());
        assertNull(bundle098.host());

        TargetBundle bundle0985 = TargetResolver.resolveDev(home, "0.98.5a-RC10");
        assertEquals(map0985, bundle0985.mapping());
    }

    @Test
    void resolveDevRejectsUnsupportedOrInvalidVersion(@TempDir Path home) throws IOException {
        Path mappings = Files.createDirectories(home.resolve("mappings"));
        Files.writeString(mappings.resolve("0.98a-RC8.tiny.gz"), "a");
        Files.writeString(mappings.resolve("0.98.5a-RC10.tiny.gz"), "b");
        Files.writeString(mappings.resolve("game-full.tiny.gz"), "legacy");

        IOException unsupported = assertThrows(IOException.class,
                () -> TargetResolver.resolveDev(home, "0.98a-RC7"));
        assertTrue(unsupported.getMessage().contains("0.98a-RC7"));
        assertTrue(unsupported.getMessage().contains("0.98a-RC8"));
        assertTrue(unsupported.getMessage().contains("0.98.5a-RC10"));

        assertThrows(IOException.class, () -> TargetResolver.resolveDev(home, "../0.98a-RC8"));
        assertThrows(IOException.class, () -> TargetResolver.resolveDev(home, "."));
        assertThrows(IOException.class, () -> TargetResolver.resolveDev(home, "unknown"));
    }

    @Test
    void resolveObfSelectsExactVersionPayloadAndHost(@TempDir Path home) throws IOException {
        Path dir098 = Files.createDirectories(home.resolve("targets/0.98a-RC8"));
        Path host098 = Files.writeString(dir098.resolve("sso-host-standalone-obf.jar"), "h1");
        Path payload098 = Files.writeString(dir098.resolve("payload.jar"), "p1");

        Path dir0985 = Files.createDirectories(home.resolve("targets/0.98.5a-RC10"));
        Path host0985 = Files.writeString(dir0985.resolve("sso-host-standalone-obf.jar"), "h2");
        Path payload0985 = Files.writeString(dir0985.resolve("payload.jar"), "p2");

        TargetBundle bundle098 = TargetResolver.resolveObf(home, "0.98a-RC8");
        assertEquals(payload098, bundle098.payload());
        assertEquals(host098, bundle098.host());
        assertNull(bundle098.mapping());

        TargetBundle bundle0985 = TargetResolver.resolveObf(home, "0.98.5a-RC10");
        assertEquals(payload0985, bundle0985.payload());
        assertEquals(host0985, bundle0985.host());
    }

    @Test
    void resolveObfRejectsMissingHostOrUnsupportedVersion(@TempDir Path home) throws IOException {
        Path incomplete = Files.createDirectories(home.resolve("targets/0.98a-RC8"));
        Files.writeString(incomplete.resolve("payload.jar"), "p1");
        Path valid = Files.createDirectories(home.resolve("targets/0.98.5a-RC10"));
        Files.writeString(valid.resolve("sso-host-standalone-obf.jar"), "h2");
        Files.writeString(valid.resolve("payload.jar"), "p2");

        IOException missingHost = assertThrows(IOException.class,
                () -> TargetResolver.resolveObf(home, "0.98a-RC8"));
        assertTrue(missingHost.getMessage().contains("0.98.5a-RC10"));
        assertThrows(IOException.class, () -> TargetResolver.resolveObf(home, "../0.98.5a-RC10"));
        assertThrows(IOException.class, () -> TargetResolver.resolveObf(home, "."));
    }
}
