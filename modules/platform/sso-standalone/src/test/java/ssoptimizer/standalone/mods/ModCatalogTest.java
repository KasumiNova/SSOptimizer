package ssoptimizer.standalone.mods;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModCatalogTest {

    @TempDir
    Path root;
    Path mods;

    @BeforeEach
    void setup() throws IOException {
        mods = Files.createDirectory(root.resolve("mods"));
    }

    @Test
    void reversesGameSortThenPreservesJarOrderAndResourceOnlyDependencies() throws IOException {
        Path z = mod("highest", "z", "Z", "\"sortString\":\"M\",\"jars\":[\"1.jar\",\"2.jar\"],");
        Path a = mod("other", "a", "A", "\"sortString\":\"M\",\"jars\":[\"a.jar\"],");
        Path b = mod("first", "b", "B", "\"sortString\":\"\",\"dependencies\":[{\"id\":\"data \"}],\"jars\":[\"b.jar\"],");
        mod("data", "data ", "DATA", "");
        mod("off", "off", "OFF", "\"jars\":[\"missing.jar\"],");
        for (Path p : List.of(z.resolve("1.jar"), z.resolve("2.jar"), a.resolve("a.jar"), b.resolve("b.jar"))) {
            jar(p, Map.of());
        }
        enabled("'z','data ','b','a'");
        assertEquals(List.of(z.resolve("1.jar"), z.resolve("2.jar"), a.resolve("a.jar"), b.resolve("b.jar")),
                select().archives().stream().map(ModCatalog.Archive::path).toList());
    }

    @Test
    void parsesLenientCommentsAndTrailingCommas() throws IOException {
        Files.writeString(mods.resolve("enabled_mods.json"), """
                { # metadata list
                  "enabledMods": ["quoted\\\"#mod", 'trailing space ', /* end */ ],
                }
                """);
        assertEquals(List.of("quoted\"#mod", "trailing space "), ModCatalog.enabledIds(mods));
    }

    @Test
    void skipsUninstalledIdsAndKeepsResourceOnlyModsInLaunchOrder() throws IOException {
        mod("assets", "art", "Art", "");
        mod("scripts", "scripts", "Scripts", "\"modPlugin\":\"sample.Plugin\",");
        enabled("'scripts','removed','art'");
        var requested = ModCatalog.enabledIds(mods);
        var selected = ModCatalog.selection(mods, requested);
        assertEquals(List.of("scripts", "art"), selected.enabledIds());
        assertEquals(Map.of("art", "Art", "scripts", "Scripts"), selected.enabledNames());
        assertEquals(List.of("sample.Plugin"), selected.plugins());
        assertTrue(ModCatalog.selection(mods, List.of("removed")).enabledIds().isEmpty());
    }

    @Test
    void resolvesCaseInsensitiveJarPathAndKeepsDeclaredAlias() throws IOException {
        Path dir = mod("game", "case", "Case", "\"jars\":[\"libs/../libs/inner/frontier.jar\"],");
        Path jars = Files.createDirectories(dir.resolve("Libs/Inner"));
        Path physical = jar(jars.resolve("Frontier.jar"), Map.of());
        enabled("'case'");
        var selected = select().archives().getFirst();
        assertTrue(Files.isSameFile(physical, selected.path()));
        assertEquals(dir.resolve("libs/inner/frontier.jar"), selected.declaredPath());
    }

    private ModCatalog.Selection select() throws IOException {
        return ModCatalog.selection(mods, ModCatalog.enabledIds(mods));
    }

    private void enabled(String elements) throws IOException {
        Files.writeString(mods.resolve("enabled_mods.json"), "{\"enabledMods\":[" + elements + "]}");
    }

    private Path mod(String dir, String id, String name, String fields) throws IOException {
        Path result = Files.createDirectories(mods.resolve(dir));
        Files.writeString(result.resolve("mod_info.json"), "{" + fields + "\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"description\":\"\"}");
        return result;
    }

    private static Path jar(Path path, Map<String, byte[]> entries) throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (var out = new JarOutputStream(Files.newOutputStream(path), mf)) {
            for (var item : entries.entrySet()) {
                out.putNextEntry(new JarEntry(item.getKey()));
                out.write(item.getValue());
                out.closeEntry();
            }
        }
        return path;
    }

}
