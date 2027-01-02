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
        Files.write(baseSprite, new byte[] {1, 2, 3});
        Files.write(modSprite, new byte[] {1, 2, 3, 4, 5});
        Files.write(baseOnly, new byte[] {9, 9});
        Files.write(doubleDotName, new byte[] {7, 7, 7});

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

    @Test
    void parallelIndexPreservesLowToHighOverrideOrderAcrossManyRoots(@TempDir Path tempDir) throws Exception {
        Path root0 = tempDir.resolve("root0_core");
        Path root1 = tempDir.resolve("root1_mod_a");
        Path root2 = tempDir.resolve("root2_no_graphics");
        Path root3 = tempDir.resolve("root3_mod_b");
        Path root4 = tempDir.resolve("root4_mod_c");

        Files.createDirectories(root2);

        Path shared0 = root0.resolve("graphics/ships/shared.png");
        Path shared1 = root1.resolve("graphics/ships/shared.png");
        Path shared3 = root3.resolve("graphics/ships/shared.png");
        Path shared4 = root4.resolve("graphics/ships/shared.png");

        Path midOverride1 = root1.resolve("graphics/weapons/mid.png");
        Path midOverride3 = root3.resolve("graphics/weapons/mid.png");

        Path caseLower0 = root0.resolve("graphics/fx/Glow.PNG");
        Path caseUpper4 = root4.resolve("graphics/fx/glow.png");

        Path unique0 = root0.resolve("graphics/ships/core_only.png");
        Path unique4 = root4.resolve("graphics/ships/mod_c_only.png");

        for (Path p : List.of(shared0, shared1, shared3, shared4, midOverride1, midOverride3, caseLower0, caseUpper4, unique0, unique4)) {
            Files.createDirectories(p.getParent());
        }
        Files.write(shared0, new byte[1]);
        Files.write(shared1, new byte[2]);
        Files.write(shared3, new byte[3]);
        Files.write(shared4, new byte[4]);
        Files.write(midOverride1, new byte[10]);
        Files.write(midOverride3, new byte[30]);
        Files.write(caseLower0, new byte[11]);
        Files.write(caseUpper4, new byte[44]);
        Files.write(unique0, new byte[5]);
        Files.write(unique4, new byte[6]);

        ModResourceResolver resolver = ModResourceResolver.index(List.of(root0, root1, root2, root3, root4, root0));

        ModResourceResolver.ResolvedResource shared = resolver.resolve("graphics/ships/shared.png");
        assertNotNull(shared);
        assertEquals(shared4.toAbsolutePath().normalize(), shared.file());
        assertEquals(4L, shared.sizeBytes());

        ModResourceResolver.ResolvedResource mid = resolver.resolve("graphics/weapons/mid.png");
        assertNotNull(mid);
        assertEquals(midOverride3.toAbsolutePath().normalize(), mid.file());
        assertEquals(30L, mid.sizeBytes());

        ModResourceResolver.ResolvedResource caseMerged = resolver.resolve("graphics/FX/GLOW.PNG");
        assertNotNull(caseMerged);
        assertEquals(caseUpper4.toAbsolutePath().normalize(), caseMerged.file());
        assertEquals(44L, caseMerged.sizeBytes());

        ModResourceResolver.ResolvedResource onlyCore = resolver.resolve("graphics/ships/core_only.png");
        assertNotNull(onlyCore);
        assertEquals(unique0.toAbsolutePath().normalize(), onlyCore.file());

        ModResourceResolver.ResolvedResource onlyModC = resolver.resolve("graphics/ships/mod_c_only.png");
        assertNotNull(onlyModC);
        assertEquals(unique4.toAbsolutePath().normalize(), onlyModC.file());
    }

}
