package github.kasuminova.ssoptimizer.reobf;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.kasuminova.ssoptimizer.util.jvm.JvmMemberNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompilerDirectivesReobfTest {
    @TempDir
    Path tempDir;

    @Test
    void projectsClassesMethodsArraysUnmappedMembersAndSanitizesIllegalNames() throws IOException {
        Path mappingPath = tempDir.resolve("sample.tiny");
        Files.writeString(mappingPath, """
                tiny\t2\t0\tobf\tnamed
                c\tcom/fs/starfarer/combat/ai/A\tcom/fs/starfarer/combat/ai/ThreatEvalAI
                \tm\t(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/ai/A$Oo;)V\tnew\tevaluateShipThreat
                c\tcom/fs/starfarer/combat/ai/A$Oo\tcom/fs/starfarer/combat/ai/ThreatEvalAI$ThreatData
                c\tcom/fs/starfarer/combat/ai/movement/B\tcom/fs/starfarer/combat/ai/movement/maneuvers/RetreatManeuver
                \tm\t()F\tvoid.new\tcomputeRetreatFacing
                c\tcom/fs/starfarer/combat/entities/Ship\tcom/fs/starfarer/combat/entities/Ship
                \tm\t([[Lcom/fs/starfarer/combat/ai/A$Oo;[IF)Lcom/fs/starfarer/combat/ai/A;\tcompute\tcomputeMatrix
                """, StandardCharsets.UTF_8);

        String namedJson = """
                [
                  {
                    "match": [
                      "com/fs/starfarer/combat/ai/movement/maneuvers/RetreatManeuver.computeRetreatFacing()F"
                    ],
                    "c2": { "Exclude": true }
                  },
                  {
                    "match": [
                      "com/fs/starfarer/combat/ai/ThreatEvalAI.evaluateShipThreat(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/ai/ThreatEvalAI$ThreatData;)V",
                      "com/fs/starfarer/combat/entities/Ship.computeMatrix([[Lcom/fs/starfarer/combat/ai/ThreatEvalAI$ThreatData;[IF)Lcom/fs/starfarer/combat/ai/ThreatEvalAI;",
                      "com/fs/starfarer/combat/entities/Ship.advance(F)V",
                      "com/fs/starfarer/unmapped/Helper.keepMe(Ljava/lang/Object;Z)V"
                    ],
                    "c2": { "Inline": ["-*.*"] }
                  }
                ]
                """;

        Path inputPath = tempDir.resolve("named.json");
        Path outputPath = tempDir.resolve("obf.json");
        Files.writeString(inputPath, namedJson, StandardCharsets.UTF_8);

        CompilerDirectivesReobf.reobfuscateFile(mappingPath, inputPath, outputPath);
        String result = Files.readString(outputPath, StandardCharsets.UTF_8);
        assertTrue(result.endsWith("\n"));

        JsonArray blocks = JsonParser.parseString(result).getAsJsonArray();
        assertEquals(2, blocks.size());

        JsonObject excludeBlock = blocks.get(0).getAsJsonObject();
        assertTrue(excludeBlock.getAsJsonObject("c2").get("Exclude").getAsBoolean());
        String sanitized = JvmMemberNames.sanitize("void.new", true);
        assertTrue(sanitized.startsWith("$sso$"));
        assertEquals(
                "com/fs/starfarer/combat/ai/movement/B." + sanitized + "()F",
                excludeBlock.getAsJsonArray("match").get(0).getAsString()
        );

        JsonObject inlineBlock = blocks.get(1).getAsJsonObject();
        JsonArray inlineMatches = inlineBlock.getAsJsonArray("match");
        assertEquals(4, inlineMatches.size());
        assertEquals(
                "com/fs/starfarer/combat/ai/A.new(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/ai/A$Oo;)V",
                inlineMatches.get(0).getAsString()
        );
        assertEquals(
                "com/fs/starfarer/combat/entities/Ship.compute([[Lcom/fs/starfarer/combat/ai/A$Oo;[IF)Lcom/fs/starfarer/combat/ai/A;",
                inlineMatches.get(1).getAsString()
        );
        assertEquals(
                "com/fs/starfarer/combat/entities/Ship.advance(F)V",
                inlineMatches.get(2).getAsString()
        );
        assertEquals(
                "com/fs/starfarer/unmapped/Helper.keepMe(Ljava/lang/Object;Z)V",
                inlineMatches.get(3).getAsString()
        );
        assertEquals("-*.*", inlineBlock.getAsJsonObject("c2").getAsJsonArray("Inline").get(0).getAsString());
    }

    @Test
    void rejectsMalformedMethodMatchesAndInvalidJson() throws IOException {
        Path mappingPath = tempDir.resolve("empty.tiny");
        Files.writeString(mappingPath, "tiny\t2\t0\tobf\tnamed\n", StandardCharsets.UTF_8);
        ReobfMappings mappings = ReobfMappings.read(mappingPath);

        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch(""));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com/fs/Ship.advance"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com/fs/Ship.*(F)V"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com.fs.Ship.advance(F)V"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com/fs/Ship.advance(V)V"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com/fs/Ship.advance(Lcom/fs/Arg)V"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com/fs/Ship.advance(F)Vextra"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.parseMethodMatch("com/fs/Ship.advance([)V"));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.reobfuscateJson("{}", mappings));
        assertThrows(IllegalArgumentException.class, () -> CompilerDirectivesReobf.reobfuscateJson("[{\"match\":[]}]", mappings));
    }

    @Test
    void compactsOverlongClassPatternsWithinHotSpotUtf8Limit() {
        String longSimpleClass = "com/fs/starfarer/combat/ai/O0o" + "O".repeat(255);
        String compactedSimple = CompilerDirectivesReobf.compactClassPattern(longSimpleClass);
        assertTrue(compactedSimple.startsWith("com/fs/starfarer/combat/ai/O0o"));
        assertTrue(compactedSimple.endsWith("*"));
        assertEquals(CompilerDirectivesReobf.HOTSPOT_PATTERN_MAX_UTF8_BYTES,
                compactedSimple.getBytes(StandardCharsets.UTF_8).length);

        String longPackageClass = "com/fs/starfarer/o0OO/Oo" + "O".repeat(255) + "/C";
        String compactedPackage = CompilerDirectivesReobf.compactClassPattern(longPackageClass);
        assertTrue(compactedPackage.startsWith("*"));
        assertTrue(compactedPackage.endsWith("/C"));
        assertEquals(CompilerDirectivesReobf.HOTSPOT_PATTERN_MAX_UTF8_BYTES,
                compactedPackage.getBytes(StandardCharsets.UTF_8).length);

        String multiBytePrefix = "com/fs/starfarer/ai/" + "Ò".repeat(130);
        String compactedMultiByte = CompilerDirectivesReobf.compactClassPattern(multiBytePrefix);
        assertEquals("com/fs/starfarer/ai/*", compactedMultiByte);
        assertTrue(compactedMultiByte.getBytes(StandardCharsets.UTF_8).length
                <= CompilerDirectivesReobf.HOTSPOT_PATTERN_MAX_UTF8_BYTES);
    }

    @Test
    void convertsNonAsciiObfNamesToWindowsSafeAsciiWildcards() throws IOException {
        assertEquals("*00000", CompilerDirectivesReobf.compactMethodPattern("ø00000"));
        assertEquals("*0000", CompilerDirectivesReobf.compactMethodPattern("ØÒ0000"));
        assertEquals("prefix*", CompilerDirectivesReobf.compactMethodPattern("prefixÔ"));
        assertEquals("*middle*", CompilerDirectivesReobf.compactMethodPattern("ÒmiddleÔ"));
        assertEquals("*", CompilerDirectivesReobf.compactMethodPattern("ØÒ"));
        assertEquals("*/RetreatManeuver",
                CompilerDirectivesReobf.compactClassPattern("com/fs/Ò/RetreatManeuver"));

        Path mappingPath = tempDir.resolve("non-ascii.tiny");
        Files.writeString(mappingPath, """
                tiny\t2\t0\tobf\tnamed
                c\tcom/fs/starfarer/combat/ai/AttackAIModule\tcom/fs/starfarer/combat/ai/AttackAIModule
                \tm\t()V\tø00000\tinitWeaponGroupEvaluations
                c\tcom/fs/starfarer/combat/ai/Ò\tcom/fs/starfarer/combat/ai/NonAsciiArg
                c\tcom/fs/starfarer/combat/ai/Holder\tcom/fs/starfarer/combat/ai/Holder
                \tm\t(Lcom/fs/starfarer/combat/ai/Ò;)V\tadvance\tadvance
                """, StandardCharsets.UTF_8);
        ReobfMappings mappings = ReobfMappings.read(mappingPath);

        assertEquals(
                "com/fs/starfarer/combat/ai/AttackAIModule.*00000()V",
                CompilerDirectivesReobf.reobfuscateMatch(
                        "com/fs/starfarer/combat/ai/AttackAIModule.initWeaponGroupEvaluations()V", mappings)
        );
        assertEquals(
                "com/fs/starfarer/combat/ai/Holder.advance",
                CompilerDirectivesReobf.reobfuscateMatch(
                        "com/fs/starfarer/combat/ai/Holder.advance(Lcom/fs/starfarer/combat/ai/NonAsciiArg;)V", mappings)
        );
    }
}
