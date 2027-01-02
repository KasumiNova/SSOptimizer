package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ViewportSizingTest {

    @Test
    void computesAlignedNpotForCommonResolutions() {
        ViewportSizing fhd = ViewportSizing.compute(1920, 1080, 1.0f, true);
        assertEquals(1920, fhd.rttWidth());
        assertEquals(1088, fhd.rttHeight());
        assertEquals(0.0, fhd.texCXRatio(), 1e-9);
        assertEquals(8.0 / 1088.0, fhd.texCYRatio(), 1e-9);
        assertEquals(1920f / 1088f, fhd.squareTrans(), 1e-6f);

        ViewportSizing qhd = ViewportSizing.compute(2560, 1440, 1.0f, true);
        assertEquals(2560, qhd.rttWidth());
        assertEquals(1440, qhd.rttHeight());
        assertEquals(0.0, qhd.texCXRatio(), 1e-9);
        assertEquals(0.0, qhd.texCYRatio(), 1e-9);

        ViewportSizing uhd = ViewportSizing.compute(3840, 2160, 1.0f, true);
        assertEquals(3840, uhd.rttWidth());
        assertEquals(2160, uhd.rttHeight());
    }

    @Test
    void accountsForHiDpiScaleFactor() {
        ViewportSizing hidpi = ViewportSizing.compute(1280, 720, 2.0f, true);
        assertEquals(2560, hidpi.rttWidth());
        assertEquals(1440, hidpi.rttHeight());
        assertEquals(0.0, hidpi.texCXRatio(), 1e-9);
        assertEquals(0.0, hidpi.texCYRatio(), 1e-9);

        ViewportSizing oddHidpi = ViewportSizing.compute(1280, 721, 2.0f, true);
        assertEquals(2560, oddHidpi.rttWidth());
        assertEquals(1456, oddHidpi.rttHeight());
        assertEquals(0.0, oddHidpi.texCXRatio(), 1e-9);
        assertEquals((1456 - 1442) / 1456.0, oddHidpi.texCYRatio(), 1e-9);
    }

    @Test
    void fallsBackToPowerOfTwoWhenNpotUnavailable() {
        ViewportSizing pot = ViewportSizing.compute(1920, 1080, 1.0f, false);
        assertEquals(2048, pot.rttWidth());
        assertEquals(2048, pot.rttHeight());
        assertEquals(1.0f, pot.squareTrans(), 1e-6f);
    }

    @Test
    void rejectsNonPositiveDisplayDimensions() {
        assertThrows(IllegalArgumentException.class, () -> ViewportSizing.compute(0, 1080, 1.0f, true));
        assertThrows(IllegalArgumentException.class, () -> ViewportSizing.compute(1920, -1, 1.0f, true));
    }

}
