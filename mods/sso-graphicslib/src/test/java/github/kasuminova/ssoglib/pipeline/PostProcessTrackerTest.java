package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostProcessTrackerTest {

    @Test
    void startsIdentityAndTracksPrePostIndependently() {
        PostProcessTracker tracker = new PostProcessTracker();
        assertTrue(tracker.isIdentity(false));
        assertTrue(tracker.isIdentity(true));

        tracker.setContrast(false, 1.25f);
        assertFalse(tracker.isIdentity(false));
        assertTrue(tracker.isIdentity(true));

        tracker.setContrast(false, 1.0f);
        assertTrue(tracker.isIdentity(false));

        tracker.setColorHsl(true, PostProcessTracker.BAND_BLUE, 0.0f, 1.0f, 0.8f);
        assertTrue(tracker.isIdentity(false));
        assertFalse(tracker.isIdentity(true));
    }

    @Test
    void activatesPostChannelForColorBlindnessModesAndClearsOnZero() {
        PostProcessTracker tracker = new PostProcessTracker();
        for (int mode = 1; mode <= 7; mode++) {
            tracker.resetDefaults(mode);
            assertTrue(tracker.isIdentity(false));
            assertFalse(tracker.isIdentity(true));
        }

        tracker.resetDefaults(0);
        assertTrue(tracker.isIdentity(false));
        assertTrue(tracker.isIdentity(true));
    }

    @Test
    void tracksNoiseScanlinesAndHueShift() {
        PostProcessTracker tracker = new PostProcessTracker();
        tracker.setNoise(true, 0.05f);
        assertFalse(tracker.isIdentity(true));
        tracker.setNoise(true, 0.0f);
        assertTrue(tracker.isIdentity(true));

        tracker.setScanLines(false, 0.2f);
        assertFalse(tracker.isIdentity(false));
        tracker.setScanLines(false, 0.0f);
        assertTrue(tracker.isIdentity(false));

        tracker.setHueShift(true, 15.0f);
        assertFalse(tracker.isIdentity(true));
        tracker.resetDefaults(0);
        assertTrue(tracker.isIdentity(true));
    }

}
