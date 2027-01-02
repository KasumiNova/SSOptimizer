package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpecJsonMetadataReaderTest {

    @Test
    void parseShipStyleHandlesCommentsUnquotedKeysTrailingCommaAndNestedStyle() {
        String content = "\uFEFF" + """
                # 船体定义头注释
                /* 块注释内部含 "style": "WRONG_IN_COMMENT" */
                {
                    // 行注释
                    hullName: "Tempest",
                    "weaponSlots": [
                        {
                            "id": "WS0001",
                            "style": "NESTED_WRONG_STYLE",
                            "locations": [10.5, -20.25,]
                        },
                    ],
                    "engineSlots": [
                        {
                            "style": "HIGH_TECH_ENGINE",
                            "length": 40
                        }
                    ],
                    style: "HIGH_TECH", # 顶层真实风格
                    "bounds": [
                        -12, 18,
                        24, -18,
                    ],
                }
                // 尾部注释
                """;

        SpecJsonMetadataReader.ShipStyleResult result = SpecJsonMetadataReader.parseShipStyle(content);
        assertTrue(result.foundOnDisk());
        assertFalse(result.parseError());
        assertEquals("HIGH_TECH", result.style());
    }

    @Test
    void parseWeaponMetaExtractsBarrelsFramesAndPreservesCommentCharsInStrings() {
        String content = """
                {
                    "id": "test_cannon",
                    # 注释测试
                    "turretSprite": "graphics/weapons/test_base.png",
                    "turretGunSprite": "graphics/weapons/a#b//c/*d*/\\"quoted\\"\\\\\\u0041.png",
                    hardpointGunSprite: "graphics/weapons/hp_gun.png",
                    "visualRecoil": 6.0,
                    "animationData": {
                        "numFrames": 999,
                        "turretGunSprite": "nested/wrong.png"
                    },
                    numFrames: 8,
                    "turretOffsets": [10, 0,],
                }
                """;

        SpecJsonMetadataReader.WeaponMetaResult result = SpecJsonMetadataReader.parseWeaponMeta(content);
        assertTrue(result.foundOnDisk());
        assertFalse(result.parseError());
        assertEquals("graphics/weapons/a#b//c/*d*/\"quoted\"\\A.png", result.turretGunSprite());
        assertEquals("graphics/weapons/hp_gun.png", result.hardpointGunSprite());
        assertEquals(8, result.numFrames());
    }

    @Test
    void parseProjSpriteSkipsNestedObjectsAndMissingFieldReturnsNullWithoutError() {
        String withSprite = """
                {
                    "id": "mirv_sub",
                    "behaviorSpec": {
                        "sprite": "graphics/missiles/nested_wrong.png",
                        "tags": ["a", "b"]
                    },
                    "sprite": "graphics/missiles/sub_real.png",
                }
                """;
        SpecJsonMetadataReader.ProjSpriteResult parsed = SpecJsonMetadataReader.parseProjSprite(withSprite);
        assertTrue(parsed.foundOnDisk());
        assertFalse(parsed.parseError());
        assertEquals("graphics/missiles/sub_real.png", parsed.sprite());

        String missingSprite = """
                {
                    "id": "beam_only",
                    "width": 12.0,
                    "nested": { "sprite": "graphics/missiles/ignore.png" }
                }
                """;
        SpecJsonMetadataReader.ProjSpriteResult missing = SpecJsonMetadataReader.parseProjSprite(missingSprite);
        assertTrue(missing.foundOnDisk());
        assertFalse(missing.parseError());
        assertNull(missing.sprite());
    }

    @Test
    void parseDetectsMalformedJsonAndUnexpectedFieldTypes() {
        assertTrue(SpecJsonMetadataReader.parseShipStyle(null).parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("[]").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": \"OK\"").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": \"unterminated\n\"}").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": \"bad\\u123G\"}").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": \"OK\"} /* unclosed").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": \"OK\"} trailing").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": null}").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": 123}").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": [\"LOW_TECH\"]}").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"style\": \"A\", \"style\": \"B\"}").parseError());
        assertTrue(SpecJsonMetadataReader.parseShipStyle("{\"nested\": { \"a\": [1, 2} }").parseError());

        assertTrue(SpecJsonMetadataReader.parseWeaponMeta("{\"numFrames\": \"4\"}").parseError());
        assertTrue(SpecJsonMetadataReader.parseWeaponMeta("{\"numFrames\": 4.5}").parseError());
        assertTrue(SpecJsonMetadataReader.parseWeaponMeta("{\"numFrames\": null}").parseError());
        assertTrue(SpecJsonMetadataReader.parseWeaponMeta("{\"numFrames\": 999999999999}").parseError());
        assertTrue(SpecJsonMetadataReader.parseWeaponMeta("{\"turretGunSprite\": false}").parseError());

        assertTrue(SpecJsonMetadataReader.parseProjSprite("{\"sprite\": {}}").parseError());
    }

    @Test
    void readBatchResolvesPriorityFallbacksAndParallelReads(@TempDir Path tempDir) throws Exception {
        Path coreRoot = tempDir.resolve("core");
        Path modLow = tempDir.resolve("mod_low");
        Path modHigh = tempDir.resolve("mod_high");

        writeText(coreRoot.resolve("data/hulls/onslaught.ship"), "{\"style\": \"LOW_TECH\"}");
        writeText(modHigh.resolve("data/hulls/onslaught.ship"), "{\"style\": \"MOD_OVERRIDE_STYLE\"}");
        writeText(modLow.resolve("data/hulls/only_low.ship"), "{\"hullName\": \"NoStyle\"}");
        writeText(modHigh.resolve("data/hulls/broken_utf8.ship"), "ok");
        Files.write(modHigh.resolve("data/hulls/broken_utf8.ship"), new byte[] {(byte) 0xFF, (byte) 0xFE, 0x00});

        writeText(coreRoot.resolve("data/weapons/pulse.wpn"),
                "{\"turretGunSprite\": \"graphics/w/core_gun.png\", \"numFrames\": 2}");
        writeText(modLow.resolve("data/weapons/pulse.wpn"),
                "{\"turretGunSprite\": \"graphics/w/low_gun.png\", \"hardpointGunSprite\": \"graphics/w/low_hp.png\", \"numFrames\": 6}");
        writeText(coreRoot.resolve("data/shipsystems/wpn/sys_gun.wpn"),
                "{\"turretGunSprite\": \"graphics/w/sys_gun.png\"}");

        writeText(coreRoot.resolve("data/weapons/proj/mirv_a.proj"),
                "{\"sprite\": \"graphics/p/core_mirv.png\"}");
        writeText(modHigh.resolve("data/weapons/proj/mirv_a.proj"),
                "{\"sprite\": \"graphics/p/high_mirv.png\"}");
        writeText(modLow.resolve("data/shipsystems/proj/sys_mirv.proj"),
                "{\"sprite\": \"graphics/p/sys_mirv.png\"}");

        // 构造足够多文件以触发并行读取分支。
        List<String> extraHulls = new ArrayList<>();
        extraHulls.add("onslaught");
        extraHulls.add("only_low");
        extraHulls.add("broken_utf8");
        extraHulls.add("not_on_disk");
        for (int i = 0; i < 20; i++) {
            String id = "hull_" + i;
            extraHulls.add(id);
            writeText(modLow.resolve("data/hulls/" + id + ".ship"),
                    "{ \"bounds\": [1, 2, 3], \"style\": \"STYLE_" + i + "\" }");
        }

        SpecJsonMetadataReader.BatchResult batch = SpecJsonMetadataReader.readBatch(
                List.of(coreRoot, modLow, modHigh),
                extraHulls,
                List.of("pulse", "sys_gun", "missing_wpn"),
                List.of("mirv_a", "sys_mirv", "missing_proj")
        );

        SpecJsonMetadataReader.ShipStyleResult onslaught = batch.shipStyles().get("onslaught");
        assertNotNull(onslaught);
        assertTrue(onslaught.foundOnDisk());
        assertFalse(onslaught.parseError());
        assertEquals("MOD_OVERRIDE_STYLE", onslaught.style());

        SpecJsonMetadataReader.ShipStyleResult onlyLow = batch.shipStyles().get("only_low");
        assertNotNull(onlyLow);
        assertTrue(onlyLow.foundOnDisk());
        assertFalse(onlyLow.parseError());
        assertNull(onlyLow.style());

        SpecJsonMetadataReader.ShipStyleResult brokenUtf8 = batch.shipStyles().get("broken_utf8");
        assertNotNull(brokenUtf8);
        assertTrue(brokenUtf8.foundOnDisk());
        assertTrue(brokenUtf8.parseError());

        SpecJsonMetadataReader.ShipStyleResult notOnDisk = batch.shipStyles().get("not_on_disk");
        assertNotNull(notOnDisk);
        assertFalse(notOnDisk.foundOnDisk());
        assertFalse(notOnDisk.parseError());

        for (int i = 0; i < 20; i++) {
            SpecJsonMetadataReader.ShipStyleResult extra = batch.shipStyles().get("hull_" + i);
            assertNotNull(extra);
            assertTrue(extra.foundOnDisk());
            assertFalse(extra.parseError());
            assertEquals("STYLE_" + i, extra.style());
        }

        SpecJsonMetadataReader.WeaponMetaResult pulse = batch.weaponMetas().get("pulse");
        assertNotNull(pulse);
        assertTrue(pulse.foundOnDisk());
        assertFalse(pulse.parseError());
        assertEquals("graphics/w/low_gun.png", pulse.turretGunSprite());
        assertEquals("graphics/w/low_hp.png", pulse.hardpointGunSprite());
        assertEquals(6, pulse.numFrames());

        SpecJsonMetadataReader.WeaponMetaResult sysGun = batch.weaponMetas().get("sys_gun");
        assertNotNull(sysGun);
        assertTrue(sysGun.foundOnDisk());
        assertFalse(sysGun.parseError());
        assertEquals("graphics/w/sys_gun.png", sysGun.turretGunSprite());
        assertNull(sysGun.numFrames());

        SpecJsonMetadataReader.WeaponMetaResult missingWpn = batch.weaponMetas().get("missing_wpn");
        assertNotNull(missingWpn);
        assertFalse(missingWpn.foundOnDisk());
        assertFalse(missingWpn.parseError());

        SpecJsonMetadataReader.ProjSpriteResult mirvA = batch.projSprites().get("mirv_a");
        assertNotNull(mirvA);
        assertTrue(mirvA.foundOnDisk());
        assertFalse(mirvA.parseError());
        assertEquals("graphics/p/high_mirv.png", mirvA.sprite());

        SpecJsonMetadataReader.ProjSpriteResult sysMirv = batch.projSprites().get("sys_mirv");
        assertNotNull(sysMirv);
        assertTrue(sysMirv.foundOnDisk());
        assertFalse(sysMirv.parseError());
        assertEquals("graphics/p/sys_mirv.png", sysMirv.sprite());

        SpecJsonMetadataReader.ProjSpriteResult missingProj = batch.projSprites().get("missing_proj");
        assertNotNull(missingProj);
        assertFalse(missingProj.foundOnDisk());
        assertFalse(missingProj.parseError());
    }

    private static void writeText(Path file, String content) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

}
