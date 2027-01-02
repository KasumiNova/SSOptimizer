package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JvmSettingsTest {

    @TempDir
    Path temp;

    @Test
    void parsesExplicitArguments() throws Exception {
        GameInstall game = game();
        Path work = Files.createDirectory(temp.resolve("工作目录 一"));
        Path file = work.resolve("jvm.args");
        Files.writeString(file, "\ufeff # 测试\r\n-Xms700m\r\n-Dmod.debug=false\r\n-Dfoo=含 空格\r\n--\r\n-skip\r\nship name\r\n", StandardCharsets.UTF_8);
        var custom = JvmSettings.read(game, work, null);
        assertEquals(List.of("-Xms700m", "-Dmod.debug=false", "-Dfoo=含 空格"), custom.vm());
        assertEquals(List.of("-skip", "ship name"), custom.game());
    }

    @Test
    void matchesLegacyDefaultDirectivesWithBomAndCrlf() {
        String legacyV1 = "\ufeff[\r\n"
                + "  { \"match\": [\"com/fs/starfarer/combat/*.*\"], \"c1\": {\"Exclude\": false}, \"c2\": {\"Exclude\": true} },\r\n"
                + "  { \"match\": [\"com/fs/graphics/*.*\", \"com/fs/state/*.*\", \"com/fs/util/*.*\"], \"c1\": {\"Exclude\": true}, \"c2\": {\"Exclude\": false, \"Vectorize\": true} }\r\n"
                + "]\r\n";
        assertTrue(JvmSettings.isLegacyDefaultDirectives(legacyV1));

        String legacyV2 = "[\r\n"
                + "  {\r\n"
                + "    \"match\": [\r\n"
                + "      \"com/fs/starfarer/combat/entities/Ship.advance\",\r\n"
                + "      \"com/fs/starfarer/combat/entities/Ship.render\",\r\n"
                + "      \"com/fs/starfarer/combat/entities/terrain/Planet.render3d\",\r\n"
                + "      \"com/fs/starfarer/campaign/ai/TacticalModule.advance\",\r\n"
                + "      \"org/dark/shaders/light/LightShader.*\",\r\n"
                + "      \"org/dark/shaders/util/ShaderLib.renderForeground\",\r\n"
                + "      \"org/dark/graphics/plugins/ShipDestructionEffects.advance\"\r\n"
                + "    ],\r\n"
                + "    \"c2\": { \"Inline\": [\"-*.*\"] }\r\n"
                + "  }\r\n"
                + "]\r\n";
        assertTrue(JvmSettings.isLegacyDefaultDirectives(legacyV2));

        String legacyV3 = """
                [
                  {
                    "match": [
                      "com/fs/starfarer/combat/entities/Ship.advance",
                      "com/fs/starfarer/combat/entities/Ship.render",
                      "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
                      "com/fs/starfarer/campaign/ai/TacticalModule.advance",
                      "com/fs/starfarer/combat/ai/attack/AttackAIModule.evaluateAttackGroup",
                      "com/fs/starfarer/combat/ai/attack/AttackAIModule.o00000(ILcom/fs/starfarer/combat/entities/Ship;)Lcom/fs/starfarer/combat/ai/attack/A;",
                      "com/fs/starfarer/combat/ai/ThreatEvalAI.evaluateShipThreat",
                      "com/fs/starfarer/combat/ai/D.new(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/ai/D$Oo;)V",
                      "com/fs/starfarer/combat/ai/FiringSolutionEval.computeIncomingWeaponDamage",
                      "com/fs/starfarer/combat/ai/ooOO.o00000(FFFLcom/fs/starfarer/combat/ai/ooOO$o;)V",
                      "com/fs/starfarer/combat/CollisionEngine.checkCollisions",
                      "com/fs/starfarer/combat/E/oOOO.super(Ljava/util/List;F)V",
                      "org/dark/shaders/light/LightShader.*",
                      "org/dark/shaders/util/ShaderLib.renderForeground",
                      "org/dark/graphics/plugins/ShipDestructionEffects.advance"
                    ],
                    "c2": { "Inline": ["-*.*"] }
                  }
                ]
                """;
        assertTrue(JvmSettings.isLegacyDefaultDirectives(legacyV3));

        String legacyV2Pretty = """
                [
                  {
                    "match": [
                      "com/fs/starfarer/combat/entities/Ship.advance",
                      "com/fs/starfarer/combat/entities/Ship.render",
                      "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
                      "com/fs/starfarer/campaign/ai/TacticalModule.advance",
                      "org/dark/shaders/light/LightShader.*",
                      "org/dark/shaders/util/ShaderLib.renderForeground",
                      "org/dark/graphics/plugins/ShipDestructionEffects.advance"
                    ],
                    "c2": {
                      "Inline": [
                        "-*.*"
                      ]
                    }
                  }
                ]
                """;
        assertTrue(JvmSettings.isLegacyDefaultDirectives(legacyV2Pretty));

        String customDirectives = """
                [
                  {
                    "match": ["com/fs/starfarer/combat/entities/Ship.advance"],
                    "c2": { "Inline": ["-*.*"] }
                  }
                ]
                """;
        assertFalse(JvmSettings.isLegacyDefaultDirectives(customDirectives));
    }

    @Test
    void decidesDirectiveSyncTransitions() {
        String templateV1 = "[\n  {\"match\":[\"a/B.c(F)V\"],\"c2\":{\"Exclude\":true}}\n]\n";
        String templateV2 = "[\n  {\"match\":[\"a/B.d(F)V\"],\"c2\":{\"Exclude\":true}}\n]\n";
        String shaV1 = Digests.sha256Hex(templateV1.strip());

        assertEquals(JvmSettings.DirectiveSyncAction.WRITE_TEMPLATE_AND_SHA,
                JvmSettings.decideDirectiveSync(null, null, templateV1));

        assertEquals(JvmSettings.DirectiveSyncAction.KEEP_EXISTING,
                JvmSettings.decideDirectiveSync("\ufeff" + templateV1.replace("\n", "\r\n"), shaV1, templateV1));

        assertEquals(JvmSettings.DirectiveSyncAction.RECORD_SHA_ONLY,
                JvmSettings.decideDirectiveSync(templateV1, null, templateV1));

        assertEquals(JvmSettings.DirectiveSyncAction.WRITE_TEMPLATE_AND_SHA,
                JvmSettings.decideDirectiveSync(templateV1, shaV1, templateV2));

        String legacyV1 = "[\n"
                + "  { \"match\": [\"com/fs/starfarer/combat/*.*\"], \"c1\": {\"Exclude\": false}, \"c2\": {\"Exclude\": true} },\n"
                + "  { \"match\": [\"com/fs/graphics/*.*\", \"com/fs/state/*.*\", \"com/fs/util/*.*\"], \"c1\": {\"Exclude\": true}, \"c2\": {\"Exclude\": false, \"Vectorize\": true} }\n"
                + "]";
        assertEquals(JvmSettings.DirectiveSyncAction.WRITE_TEMPLATE_AND_SHA,
                JvmSettings.decideDirectiveSync(legacyV1, null, templateV1));

        String userEdited = "[\n  {\"match\":[\"custom/A.b()V\"],\"c2\":{\"Exclude\":true}}\n]\n";
        assertEquals(JvmSettings.DirectiveSyncAction.KEEP_EXISTING,
                JvmSettings.decideDirectiveSync(userEdited, shaV1, templateV2));
    }

    private GameInstall game() throws java.io.IOException {
        Path root = Files.createDirectory(temp.resolve("game"));
        return new GameInstall(root, Files.createDirectory(root.resolve("starsector-core")), "windows-en-rc8", List.of());
    }

}
