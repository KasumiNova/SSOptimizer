package github.kasuminova.sectorbench.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkConfigLoaderTest {

    @Test
    void parsesHashCommentsTrailingCommasAndClampsOutOfRangeValues() throws Exception {
        String raw = """
                {
                  # 行首注释
                  "standardBattleSize": 1200, # 行尾注释
                  "stepInitialDp": 400,
                  "stepIncrementDp": 400,
                  "stepMaxDp": 1600,
                  "cameraViewportWidth": 11000,
                  "cameraScale": 1.25,
                  "includeRestrictedInModded": true,
                  "maxModdedFleetPoints": 80,
                  "reportFilePrefix": "my#bench/01",
                  "wreckRetentionRatio": 5.0,
                }
                """;

        List<String> warnings = new ArrayList<>();
        BenchmarkConfig config = BenchmarkConfigLoader.parseText(raw, warnings::add);
        assertTrue(warnings.isEmpty());
        assertEquals(1200, config.standardBattleSize());
        assertEquals(11000f, config.cameraViewportWidth(), 1e-4f);
        assertEquals(13750f, config.effectiveCameraWidth(), 1e-4f);
        assertTrue(config.includeRestrictedInModded());
        assertEquals(80, config.maxModdedFleetPoints());
        assertEquals("mybench01", config.reportFilePrefix());
        assertEquals(2.0f, config.wreckRetentionRatio(), 1e-4f);
    }

    @Test
    void normalizesNonPositiveMaxModdedFleetPointsToUnlimitedAndDefaultsWhenMissing() throws Exception {
        BenchmarkConfig missing = BenchmarkConfigLoader.parseText("{}");
        assertEquals(BenchmarkConfig.DEFAULT_MAX_MODDED_FLEET_POINTS, missing.maxModdedFleetPoints());

        BenchmarkConfig zero = BenchmarkConfigLoader.parseText("{\"maxModdedFleetPoints\": 0}");
        assertEquals(0, zero.maxModdedFleetPoints());

        BenchmarkConfig negative = BenchmarkConfigLoader.parseText("{\"maxModdedFleetPoints\": -25}");
        assertEquals(0, negative.maxModdedFleetPoints());
    }

    @Test
    void emitsWarningWhenFieldTypeIsInvalid() throws Exception {
        String raw = """
                {
                  "standardBattleSize": "not_a_number",
                  "maxModdedFleetPoints": "invalid",
                  "cameraScale": 1.5
                }
                """;

        List<String> warnings = new ArrayList<>();
        BenchmarkConfig config = BenchmarkConfigLoader.parseText(raw, warnings::add);
        assertEquals(2, warnings.size());
        assertEquals(BenchmarkConfig.DEFAULT_STANDARD_BATTLE_SIZE, config.standardBattleSize());
        assertEquals(BenchmarkConfig.DEFAULT_MAX_MODDED_FLEET_POINTS, config.maxModdedFleetPoints());
        assertEquals(1.5f, config.cameraScale(), 1e-4f);
    }

}
