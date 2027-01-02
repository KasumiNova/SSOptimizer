package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.api.campaign.rules.Option;
import com.fs.starfarer.api.util.Pair;
import com.fs.starfarer.campaign.rules.Rule;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RulesParallelLoaderTest {

    @Test
    void textAndWhitespaceHelpersMatchVanillaRegexSemantics() {
        final List<String> trailingSamples = List.of(
                "",
                "hello",
                "hello   \t\n\r\f\u000B",
                "   leading only",
                "keep\u00A0",
                "keep\u0001  \n",
                "\n\n  "
        );
        for (final String sample : trailingSamples) {
            assertEquals(sample.replaceAll("\\s+$", ""),
                    RulesParallelLoader.stripTrailingRegexWhitespace(sample));
        }

        assertEquals("a\nb", RulesParallelLoader.stripCrAndTrim(" \r a\r\nb \r "));
        assertEquals("a b c", RulesParallelLoader.replaceNewlinesWithSpaces("a\nb\nc"));
    }

    @Test
    void splitTextVariantsMatchesStringSplitLimitZero() {
        final List<String> samples = List.of(
                "",
                "single variant",
                "first\nOR\nsecond\nOR\nthird",
                "first\nOR\n",
                "\nOR\n",
                "\nOR\nsecond",
                "notORhere\nORx\nstillone"
        );
        for (final String sample : samples) {
            final List<String> actual = new ArrayList<>();
            RulesParallelLoader.splitTextVariants(sample, actual);
            assertEquals(Arrays.asList(sample.split("\nOR\n")), actual, "sample=[" + sample + "]");
        }
    }

    @Test
    void parseOptionLineMatchesVanillaColonSplitRules() {
        final Option twoPart = RulesParallelLoader.parseOptionLine("r1", "optA:Talk to officer");
        assertEquals(0f, twoPart.order);
        assertEquals("optA", twoPart.id);
        assertEquals("Talk to officer", twoPart.text);

        final Option threePart = RulesParallelLoader.parseOptionLine("r1", "2.5:optB:Leave");
        assertEquals(2.5f, threePart.order);
        assertEquals("optB", threePart.id);
        assertEquals("Leave", threePart.text);

        final Option extraColon = RulesParallelLoader.parseOptionLine("r1", "1:optC:Part1:Ignored");
        assertEquals(1f, extraColon.order);
        assertEquals("optC", extraColon.id);
        assertEquals("Part1", extraColon.text);

        final Option trailingColonThreePart = RulesParallelLoader.parseOptionLine("r1", "1:optD:");
        assertEquals(0f, trailingColonThreePart.order);
        assertEquals("1", trailingColonThreePart.id);
        assertEquals("optD", trailingColonThreePart.text);

        final RuntimeException dollarEx = assertThrows(RuntimeException.class,
                () -> RulesParallelLoader.parseOptionLine("rBad", "$badId:Label"));
        assertNotNull(dollarEx.getMessage());
        assertTrue(dollarEx.getMessage().contains("Option id starts with $ for rule [rBad]"));

        assertThrows(NumberFormatException.class,
                () -> RulesParallelLoader.parseOptionLine("rBad", "onlyOnePart:"));
    }

    @Test
    void variableUsageTrackingMergesChunksFiltersIgnoredTagsAndSortsSingleUses() {
        final Map<String, String> chunkA = new HashMap<>();
        RulesParallelLoader.recordVariableUsage(chunkA, "$entity.onlyA", "rule_1");
        RulesParallelLoader.recordVariableUsage(chunkA, "$sharedAcross", "rule_1");
        RulesParallelLoader.recordVariableUsage(chunkA, "$repeatedInA", "rule_1");
        RulesParallelLoader.recordVariableUsage(chunkA, "$entity.repeatedInA", "rule_2");
        RulesParallelLoader.recordVariableUsage(chunkA, "$tag:pirate", "rule_1");
        RulesParallelLoader.recordVariableUsage(chunkA, "$market.mc:core", "rule_1");

        final Map<String, String> chunkB = new HashMap<>();
        RulesParallelLoader.recordVariableUsage(chunkB, "$sharedAcross", "rule_3");
        RulesParallelLoader.recordVariableUsage(chunkB, "$alphaOnlyB", "rule_4");

        final Map<String, String> merged = new HashMap<>();
        RulesParallelLoader.mergeVariableUsage(merged, chunkA);
        RulesParallelLoader.mergeVariableUsage(merged, chunkB);

        final List<String> singleUse = RulesParallelLoader.collectSingleUseVariables(merged);
        assertEquals(List.of("$alphaOnlyB", "$onlyA"), singleUse);
        assertEquals("rule_4", merged.get("$alphaOnlyB"));
        assertEquals("rule_1", merged.get("$onlyA"));
    }

    @Test
    void activeExpressionLineSplittingMatchesVanillaRules() {
        final List<String> lines = new ArrayList<>();
        RulesParallelLoader.forEachActiveExpressionLine(
                "\n  # comment\n#comment2\n  $a == true  \n\n   \n$b = 1\n\n",
                lines::add
        );
        assertEquals(List.of("$a == true", "", "$b = 1"), lines);
    }

    @Test
    void parallelLoadPreservesRowOrderPerFilePairsAndDuplicateDetection() throws JSONException {
        final JSONArray rows = new JSONArray();
        final int totalRules = 1200;
        for (int i = 0; i < totalRules; i++) {
            if (i % 100 == 0) {
                rows.put(ruleRow("#comment_" + i, "Trig0", "", "", "", ""));
            }
            final String trigger = "Trig" + (i % 4);
            rows.put(ruleRow(
                    "rule_" + i,
                    trigger,
                    "",
                    "LineA_" + i + "\nOR\nLineB_" + i + "   ",
                    "# opt comment\nopt_" + i + ":Choose " + i + "\n2:opt2_" + i + ":Alt",
                    ""
            ));
        }

        final Map<String, Collection<Rule>> byTrigger = new HashMap<>();
        final List<Pair<Rule, String>> perFile = new ArrayList<>();
        RulesParallelLoader.loadRulesInternal(rows, byTrigger, perFile, true, null);

        assertEquals(totalRules, perFile.size());
        for (int i = 0; i < totalRules; i++) {
            assertEquals("rule_" + i, perFile.get(i).one.getId());
            assertEquals("Trig" + (i % 4), perFile.get(i).two);
        }

        for (int t = 0; t < 4; t++) {
            final Collection<Rule> bucket = byTrigger.get("Trig" + t);
            assertNotNull(bucket);
            assertInstanceOf(LinkedHashSet.class, bucket);
            assertEquals(totalRules / 4, bucket.size());
            int expectedIdx = t;
            for (final Rule rule : bucket) {
                assertEquals("rule_" + expectedIdx, rule.getId());
                assertEquals(List.of("LineA_" + expectedIdx, "LineB_" + expectedIdx), rule.getText());
                assertEquals(2, rule.getOptions().size());
                expectedIdx += 4;
            }
        }

        // 第二份文件与已有规则同触发器重名时必须报错。
        final JSONArray dupRows = new JSONArray();
        dupRows.put(ruleRow("rule_0", "Trig0", "", "", "", ""));
        final RuntimeException dupEx = assertThrows(RuntimeException.class,
                () -> RulesParallelLoader.loadRulesInternal(dupRows, byTrigger, new ArrayList<>(), true, null));
        assertEquals("Duplicate rule id: rule_0", dupEx.getMessage());
    }

    @Test
    void parallelLoadReportsEarliestRowFailureDeterministically() throws JSONException {
        final JSONArray rows = new JSONArray();
        for (int i = 0; i < 900; i++) {
            String options = "opt_" + i + ":Label";
            if (i == 12) {
                options = "$badOpt:Typo";
            } else if (i == 600) {
                options = "notANumber:opt:Label";
            }
            rows.put(ruleRow("r_" + i, "Trig", "", "", options, ""));
        }

        final Map<String, Collection<Rule>> byTrigger = new HashMap<>();
        final RuntimeException ex = assertThrows(RuntimeException.class,
                () -> RulesParallelLoader.loadRulesInternal(rows, byTrigger, null, false, null));
        assertNotNull(ex.getMessage());
        assertTrue(ex.getMessage().contains("Option id starts with $ for rule [r_12]"));
    }

    private static JSONObject ruleRow(final String id,
                                      final String trigger,
                                      final String conditions,
                                      final String text,
                                      final String options,
                                      final String script)
            throws JSONException {
        final JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("trigger", trigger);
        obj.put("conditions", conditions);
        obj.put("text", text);
        obj.put("options", options);
        obj.put("script", script);
        return obj;
    }

}
