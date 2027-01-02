package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.api.loading.ProjectileSpawnType;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MovingRayModernMathTest {

    @Test
    void onlyBallisticAsBeamSpawnTypeIsSupported() {
        assertTrue(MovingRayModernEncoder.isSupportedSpawnType(ProjectileSpawnType.BALLISTIC_AS_BEAM));
        assertFalse(MovingRayModernEncoder.isSupportedSpawnType(ProjectileSpawnType.BEAM));
        assertFalse(MovingRayModernEncoder.isSupportedSpawnType(ProjectileSpawnType.BALLISTIC));
        assertFalse(MovingRayModernEncoder.isSupportedSpawnType(ProjectileSpawnType.PLASMA));
        assertFalse(MovingRayModernEncoder.isSupportedSpawnType(ProjectileSpawnType.MISSILE));
        assertFalse(MovingRayModernEncoder.isSupportedSpawnType(ProjectileSpawnType.OTHER));
        assertFalse(MovingRayModernEncoder.isSupportedSpawnType(null));
    }

    @Test
    void brightnessMatchesVanillaPulseLengthFade() {
        assertEquals(0.75f, MovingRayModernEncoder.computeBrightness(0.75f, 300.0f, 200.0f), 1e-6f);
        assertEquals(0.375f, MovingRayModernEncoder.computeBrightness(0.75f, 100.0f, 200.0f), 1e-6f);
        assertEquals(1.0f, MovingRayModernEncoder.computeBrightness(1.0f, 100.0f, 100.0f), 1e-6f);
        assertEquals(0.25f, MovingRayModernEncoder.computeBrightness(1.0f, 50.0f, 200.0f), 1e-6f);
    }

    @Test
    void invisibleColorsBailOutBeforeEncoding() {
        assertFalse(MovingRayModernEncoder.hasVisibleColor(new Color(255, 255, 255, 0), new Color(255, 0, 0, 0)));
        assertTrue(MovingRayModernEncoder.hasVisibleColor(new Color(255, 255, 255, 1), new Color(255, 0, 0, 0)));
        assertTrue(MovingRayModernEncoder.hasVisibleColor(new Color(255, 255, 255, 0), new Color(255, 0, 0, 1)));
        assertFalse(MovingRayModernEncoder.hasVisibleColor(null, new Color(255, 0, 0, 255)));
        assertFalse(MovingRayModernEncoder.hasVisibleColor(new Color(255, 0, 0, 255), null));
    }

    @Test
    void distanceMatchesVanillaVectorArithmetic() {
        assertEquals(5.0f, MovingRayModernEncoder.distance(new Vector2f(0.0f, 0.0f), new Vector2f(3.0f, 4.0f)), 1e-6f);
        assertEquals(0.0f, MovingRayModernEncoder.distance(new Vector2f(1.5f, -2.0f), new Vector2f(1.5f, -2.0f)), 1e-6f);
    }

}
