package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TexturePreparationTelemetryTest {

    @BeforeEach
    void setUp() {
        TexturePreparationTelemetry.reset();
    }

    @AfterEach
    void tearDown() {
        TexturePreparationTelemetry.reset();
    }

    @Test
    void classifiesTwoLevelResourcePrefixes() {
        assertEquals("graphics/ui", TexturePreparationTelemetry.classifyPrefix("graphics/ui/buttons/ok.png"));
        assertEquals("graphics/ships", TexturePreparationTelemetry.classifyPrefix("/graphics\\ships\\wolf.png"));
        assertEquals("graphics", TexturePreparationTelemetry.classifyPrefix("graphics/logo.png"));
        assertEquals("root", TexturePreparationTelemetry.classifyPrefix("logo.png"));
        assertEquals("unknown", TexturePreparationTelemetry.classifyPrefix(" "));
    }

    @Test
    void aggregatesDroppedAndReDecodedPrefixesSortedByBytes() {
        TexturePreparationTelemetry.recordDroppedBeforeDecode("graphics/icons/a.png", 4L << 20);
        TexturePreparationTelemetry.recordDroppedBeforeDecode("graphics/ui/b.png", 16L << 20);
        TexturePreparationTelemetry.recordDroppedAfterDecode("graphics/ui/c.png", 8L << 20);
        TexturePreparationTelemetry.recordConsumedReDecodeEager("graphics/ui/b.png", 16L << 20);
        TexturePreparationTelemetry.recordConsumedReDecodeCompressed("graphics/ships/d.png", 2L << 20);
        TexturePreparationTelemetry.recordUnconsumedCleared("graphics/warroom/e.png", 12L << 20);

        final TexturePreparationTelemetry.Snapshot snapshot = TexturePreparationTelemetry.snapshot();
        assertEquals(2, snapshot.droppedBeforeDecode());
        assertEquals(20L << 20, snapshot.droppedBeforeDecodeBytes());
        assertEquals(1, snapshot.droppedAfterDecode());
        assertEquals(8L << 20, snapshot.droppedAfterDecodeBytes());
        assertEquals(1, snapshot.consumedReDecodeEager());
        assertEquals(1, snapshot.consumedReDecodeCompressed());
        assertEquals(1, snapshot.unconsumedCleared());
        assertEquals(12L << 20, snapshot.unconsumedClearedBytes());
        assertTrue(snapshot.topDroppedPrefixes().startsWith("graphics/ui:2(24.0MiB), graphics/icons:1(4.0MiB)"));
        assertTrue(snapshot.topReDecodedPrefixes().startsWith("graphics/ui:1(16.0MiB), graphics/ships:1(2.0MiB)"));
        assertEquals("graphics/warroom:1(12.0MiB)", snapshot.topUnconsumedPrefixes());
    }

}
