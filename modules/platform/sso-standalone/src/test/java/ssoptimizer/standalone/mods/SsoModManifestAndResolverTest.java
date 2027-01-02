package ssoptimizer.standalone.mods;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SsoModManifestAndResolverTest {

    @Test
    void parsesValidManifestAndRejectsInvalidOnes() {
        String validJson = """
                {
                  "schemaVersion": 1,
                  "id": "sso-graphicslib-opt",
                  "name": "GraphicsLib Optimizer",
                  "version": "0.1.0",
                  "apiVersion": 1,
                  "ssoVersion": ">=0.3.6",
                  "gameVersions": ["0.98a", "0.98.5a"],
                  "targetNamespace": "any",
                  "requiresGameMods": [
                    "lw_lazylib",
                    { "id": "shaderLib", "version": ">=1.10.0 <2.0.0" }
                  ],
                  "requiresSsoMods": [
                    { "id": "sso-shared-core", "version": ">=0.1.0" }
                  ],
                  "conflicts": ["legacy-shader-patch"],
                  "entrypoint": "example.GlibOptInit",
                  "mixins": ["mixins.game.json"],
                  "modMixins": ["mixins.glib.json"],
                  "transformerExclusions": ["example.glibopt."]
                }
                """;
        var parsed = assertInstanceOf(SsoModManifest.Parsed.class, SsoModManifest.parse(validJson)).manifest();
        assertEquals("sso-graphicslib-opt", parsed.id());
        assertEquals(2, parsed.requiresGameMods().size());
        assertEquals("lw_lazylib", parsed.requiresGameMods().get(0).id());
        assertEquals("shaderLib", parsed.requiresGameMods().get(1).id());
        assertEquals(">=1.10.0 <2.0.0", parsed.requiresGameMods().get(1).versionRange());
        assertEquals(List.of("mixins.glib.json"), parsed.modMixins());

        assertInstanceOf(SsoModManifest.Invalid.class, SsoModManifest.parse("{\"id\":\"bad id!\",\"version\":\"1.0\"}"));
        assertInstanceOf(SsoModManifest.Invalid.class, SsoModManifest.parse("{\"id\":\"ok\",\"version\":\"1.0\",\"targetNamespace\":\"weird\"}"));
        assertInstanceOf(SsoModManifest.Invalid.class, SsoModManifest.parse("{\"id\":\"ok\",\"version\":\"1.0\",\"ssoVersion\":\">=\"}"));
        assertInstanceOf(SsoModManifest.Invalid.class, SsoModManifest.parse("{\"schemaVersion\":99,\"id\":\"ok\",\"version\":\"1.0\"}"));
    }

    @Test
    void discoversJarAndDirectoryModsAndBlocksPathEscape(@TempDir Path tempDir) throws IOException {
        Path jarMod = tempDir.resolve("a-glib-opt.jar");
        writeJarWithManifest(jarMod, """
                {"id":"sso-glib","version":"0.1.0"}
                """);

        Path missingManifestJar = tempDir.resolve("b-invalid.jar");
        writeEmptyJar(missingManifestJar);

        Path dirMod = tempDir.resolve("c-dir-mod");
        Files.createDirectories(dirMod.resolve("libs"));
        Path nestedJar = dirMod.resolve("libs/Module.jar");
        writeEmptyJar(nestedJar);
        Files.writeString(dirMod.resolve("sso-mod.json"), """
                {"id":"sso-dir","version":"0.2.0","jars":["libs/module.jar"]}
                """, StandardCharsets.UTF_8);

        Path escapeMod = tempDir.resolve("d-escape-mod");
        Files.createDirectories(escapeMod);
        Files.writeString(escapeMod.resolve("sso-mod.json"), """
                {"id":"sso-escape","version":"0.1.0","jars":["../a-glib-opt.jar"]}
                """, StandardCharsets.UTF_8);

        List<SsoModCatalog.DiscoveredMod> discovered = SsoModCatalog.discover(tempDir);
        assertEquals(4, discovered.size());
        assertTrue(discovered.get(0).isValid());
        var firstManifest = discovered.get(0).manifest();
        assertNotNull(firstManifest);
        assertEquals("sso-glib", firstManifest.id());

        assertFalse(discovered.get(1).isValid());

        assertTrue(discovered.get(2).isValid());
        assertEquals(List.of(nestedJar), discovered.get(2).jarPaths());

        assertFalse(discovered.get(3).isValid());
        var escapeReason = discovered.get(3).invalidReason();
        assertNotNull(escapeReason);
        assertTrue(escapeReason.contains("超出"));
    }

    @Test
    void resolvesDependenciesConflictsCyclesAndTopologicalOrder(@TempDir Path tempDir) {
        var base = discovered(tempDir, "base", "1.0.0", "any", List.of(), List.of(), List.of());
        var child = discovered(tempDir, "child", "1.0.0", "any",
                List.of(new SsoModManifest.VersionRequirement("shaderLib", ">=1.10.0")),
                List.of(new SsoModManifest.VersionRequirement("base", ">=1.0.0")),
                List.of());
        var missingGame = discovered(tempDir, "need-absent", "1.0.0", "any",
                List.of(new SsoModManifest.VersionRequirement("absentMod", "")), List.of(), List.of());
        var wrongNs = discovered(tempDir, "named-only", "1.0.0", "named", List.of(), List.of(), List.of());
        var disabled = discovered(tempDir, "user-off", "1.0.0", "any", List.of(), List.of(), List.of());
        var conflictPeer = discovered(tempDir, "conflict-with-base", "1.0.0", "any", List.of(), List.of(), List.of("base"));
        var cycleA = discovered(tempDir, "cycle-a", "1.0.0", "any", List.of(),
                List.of(new SsoModManifest.VersionRequirement("cycle-b", "")), List.of());
        var cycleB = discovered(tempDir, "cycle-b", "1.0.0", "any", List.of(),
                List.of(new SsoModManifest.VersionRequirement("cycle-a", "")), List.of());

        var env = new SsoModResolver.Environment(
                "0.3.6",
                1,
                "0.98a-RC8",
                "obf",
                Map.of("shaderLib", "1.12.2"),
                Set.of("user-off")
        );

        // 故意将 child 排在 base 之前，验证拓扑排序会将 base 排到 child 之前
        var resolution = SsoModResolver.resolve(
                List.of(child, base, missingGame, wrongNs, disabled, conflictPeer, cycleA, cycleB),
                env
        );

        assertEquals(List.of("base", "child"),
                resolution.activeInOrder().stream().map(SsoModResolver.ResolvedMod::id).toList());

        Map<String, String> states = resolution.allRecords().stream()
                .collect(java.util.stream.Collectors.toMap(SsoModResolver.ResolvedMod::id, SsoModResolver.ResolvedMod::state));
        assertEquals(SsoModResolver.STATE_ACTIVE, states.get("base"));
        assertEquals(SsoModResolver.STATE_ACTIVE, states.get("child"));
        assertEquals(SsoModResolver.STATE_INACTIVE_MISSING_GAME_MOD, states.get("need-absent"));
        assertEquals(SsoModResolver.STATE_INACTIVE_NAMESPACE_MISMATCH, states.get("named-only"));
        assertEquals(SsoModResolver.STATE_DISABLED_BY_USER, states.get("user-off"));
        assertEquals(SsoModResolver.STATE_INACTIVE_CONFLICT, states.get("conflict-with-base"));
        assertEquals(SsoModResolver.STATE_INACTIVE_MISSING_SSO_MOD, states.get("cycle-a"));
        assertEquals(SsoModResolver.STATE_INACTIVE_MISSING_SSO_MOD, states.get("cycle-b"));
    }

    @Test
    void doesNotLetInactiveBrokenModBlockConflictingValidMod(@TempDir Path tempDir) {
        var brokenA = discovered(tempDir, "broken-a", "1.0.0", "any", List.of(),
                List.of(new SsoModManifest.VersionRequirement("missing-dep", "")), List.of("valid-b"));
        var validB = discovered(tempDir, "valid-b", "1.0.0", "any", List.of(), List.of(), List.of("broken-a"));

        var env = new SsoModResolver.Environment("0.3.6", 1, "0.98a-RC8", "obf", Map.of(), Set.of());
        var resolution = SsoModResolver.resolve(List.of(brokenA, validB), env);

        assertEquals(List.of("valid-b"),
                resolution.activeInOrder().stream().map(SsoModResolver.ResolvedMod::id).toList());
    }

    @Test
    void prefersHigherVersionWhenDuplicateIdsExist(@TempDir Path tempDir) {
        var older = discoveredAt(tempDir.resolve("SSOptimizer-GraphicsLib-0.1.0.jar"), "sso-graphicslib", "0.1.0");
        var newer = discoveredAt(tempDir.resolve("SSOptimizer-GraphicsLib.jar"), "sso-graphicslib", "0.2.0");
        var sameAsNewer = discoveredAt(tempDir.resolve("SSOptimizer-GraphicsLib-copy.jar"), "sso-graphicslib", "0.2.0");
        var env = new SsoModResolver.Environment("0.4.0", 1, "0.98a-RC8", "obf", Map.of(), Set.of());

        var resolution = SsoModResolver.resolve(List.of(older, newer, sameAsNewer), env);
        assertEquals(1, resolution.activeInOrder().size());
        assertEquals("0.2.0", resolution.activeInOrder().getFirst().version());
        assertEquals(newer.sourcePath(), resolution.activeInOrder().getFirst().sourcePath());

        var env0985 = new SsoModResolver.Environment("0.4.0", 1, "0.98.5a-RC10", "obf", Map.of(), Set.of());
        var res0985 = SsoModResolver.resolve(List.of(newer), env0985);
        assertEquals(1, res0985.activeInOrder().size());

        var rejected = resolution.allRecords().stream().filter(r -> !r.isActive()).toList();
        assertEquals(2, rejected.size());
        assertTrue(rejected.stream().allMatch(r -> SsoModResolver.STATE_INACTIVE_CONFLICT.equals(r.state())));
        assertTrue(rejected.stream().anyMatch(r -> r.sourcePath().equals(older.sourcePath())));
        assertTrue(rejected.stream().anyMatch(r -> r.sourcePath().equals(sameAsNewer.sourcePath())));
    }

    @Test
    void extractsBothStringAndObjectGameModVersions() {
        assertEquals("1.12.2", ModCatalog.extractVersion(JsonParser.parseString("\"1.12.2\"")));
        assertEquals("2.5.1b", ModCatalog.extractVersion(JsonParser.parseString("{\"major\":2,\"minor\":5,\"patch\":\"1b\"}")));
        assertEquals("", ModCatalog.extractVersion(JsonParser.parseString("null")));
    }

    private static SsoModCatalog.DiscoveredMod discoveredAt(Path jar, String id, String version) {
        var manifest = new SsoModManifest(
                1, id, id, version, "", List.of(), 1, ">=0.4.0", List.of("0.98a", "0.98.5a"), "any",
                List.of(), List.of(), List.of(), "", List.of(), List.of(), List.of(), List.of()
        );
        return new SsoModCatalog.DiscoveredMod(jar, manifest, List.of(jar), null);
    }

    private static SsoModCatalog.DiscoveredMod discovered(Path tempDir, String id, String version, String namespace,
                                                          List<SsoModManifest.VersionRequirement> gameReqs,
                                                          List<SsoModManifest.VersionRequirement> ssoReqs,
                                                          List<String> conflicts) {
        Path jar = tempDir.resolve(id + ".jar");
        var manifest = new SsoModManifest(
                1, id, id, version, "", List.of(), 1, ">=0.3.6", List.of("0.98a"), namespace,
                gameReqs, ssoReqs, conflicts, "", List.of(), List.of(), List.of(), List.of()
        );
        return new SsoModCatalog.DiscoveredMod(jar, manifest, List.of(jar), null);
    }

    private static void writeJarWithManifest(Path jarPath, String manifestJson) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            out.putNextEntry(new ZipEntry("sso-mod.json"));
            out.write(manifestJson.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    private static void writeEmptyJar(Path jarPath) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

}
