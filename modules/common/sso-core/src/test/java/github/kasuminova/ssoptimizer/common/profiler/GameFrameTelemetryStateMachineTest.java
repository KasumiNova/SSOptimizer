package github.kasuminova.ssoptimizer.common.profiler;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class GameFrameTelemetryStateMachineTest {

    @AfterEach
    void tearDown() {
        GameFrameTelemetry.resetForTesting();
    }

    @Test
    void sanitizeJarNamesStripsDirectoriesOnUnixAndWindows() {
        final String result = GameFrameTelemetry.sanitizeJarNames(List.of(
                "/home/user/Games/mods/MagicLib/jars/MagicLib.jar",
                "C:\\Games\\Starsector\\mods\\GraphicsLib\\jars\\GraphicsLib.jar",
                "plain.jar",
                "   "
        ));
        assertEquals("MagicLib.jar,GraphicsLib.jar,plain.jar", result);
    }

    @Test
    void extractPluginPackagePrefixKeepsTwoSegments() {
        assertEquals("org.magiclib", GameFrameTelemetry.extractPluginPackagePrefix("org.magiclib.MagicModPlugin"));
        assertEquals("com.fs", GameFrameTelemetry.extractPluginPackagePrefix("com.fs.starfarer.combat.CombatEngine"));
        assertEquals("single", GameFrameTelemetry.extractPluginPackagePrefix("single.Plugin"));
        assertEquals("", GameFrameTelemetry.extractPluginPackagePrefix("NoPackagePlugin"));
    }

}
