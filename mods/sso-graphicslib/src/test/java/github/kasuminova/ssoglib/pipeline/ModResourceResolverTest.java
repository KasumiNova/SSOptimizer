package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ModResourceResolverTest {
    @Test
    void higherPriorityRootOverridesLowerAndRejectsTraversal(@TempDir Path tempDir) throws Exception {
        Path baseRoot = tempDir.resolve("core");
        Path modRoot = tempDir.resolve("mod_override");
        Path baseSprite = baseRoot.resolve("graphics/ships/sample.png");
        Path modSprite = modRoot.resolve("graphics/ships/sample.png");
        Path baseOnly = baseRoot.resolve("graphics/weapons/gun.png");
        Path doubleDotName = baseRoot.resolve("graphics/weapons/gun..v2.png");

        Files.createDirectories(baseSprite.getParent());
        Files.createDirectories(modSprite.getParent());
        Files.createDirectories(baseOnly.getParent());
        Files.write(baseSprite, new byte[]{1, 2, 3});
        Files.write(modSprite, new byte[]{1, 2, 3, 4, 5});
        Files.write(baseOnly, new byte[]{9, 9});
        Files.write(doubleDotName, new byte[]{7, 7, 7});

        ModResourceResolver resolver = ModResourceResolver.index(List.of(baseRoot, modRoot));

        ModResourceResolver.ResolvedResource overridden = resolver.resolve("graphics/ships/sample.png");
        assertNotNull(overridden);
        assertEquals(modSprite.toAbsolutePath().normalize(), overridden.file());
        assertEquals(5L, overridden.sizeBytes());

        ModResourceResolver.ResolvedResource caseFallback = resolver.resolve("graphics/WEAPONS/GUN.PNG");
        assertNotNull(caseFallback);
        assertEquals(baseOnly.toAbsolutePath().normalize(), caseFallback.file());

        ModResourceResolver.ResolvedResource allowedDoubleDot = resolver.resolve("graphics/weapons/gun..v2.png");
        assertNotNull(allowedDoubleDot);
        assertEquals(doubleDotName.toAbsolutePath().normalize(), allowedDoubleDot.file());

        assertNull(resolver.resolve("../outside.png"));
        assertNull(resolver.resolve("graphics/../../etc/passwd"));
        assertNull(resolver.resolve("graphics/.."));
    }
}
