package github.kasuminova.ssomagiclib.pipeline;

import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrailPartMathTest {

    @Test
    void smoothMatchesCosineEaseBoundariesAndMidpoint() {
        assertEquals(0.0f, TrailPartMath.smooth(-0.5f), 1e-6f);
        assertEquals(0.0f, TrailPartMath.smooth(0.0f), 1e-6f);
        assertEquals(0.5f, TrailPartMath.smooth(0.5f), 1e-5f);
        assertEquals(1.0f, TrailPartMath.smooth(1.0f), 1e-6f);
        assertEquals(1.0f, TrailPartMath.smooth(1.5f), 1e-6f);
    }

    @Test
    void sizePulseOffsetWrapsMultipleCyclesAndPeaksAtHalfCycle() {
        assertEquals(0.0f, TrailPartMath.sizePulseOffset(0.5f, 0.0f, 10.0f), 1e-6f);
        assertEquals(0.0f, TrailPartMath.sizePulseOffset(0.5f, 2.0f, 0.0f), 1e-6f);
        assertEquals(12.0f, TrailPartMath.sizePulseOffset(0.25f, 2.0f, 12.0f), 1e-5f);
        assertEquals(0.0f, TrailPartMath.sizePulseOffset(0.5f, 2.0f, 12.0f), 1e-5f);
        assertEquals(12.0f, TrailPartMath.sizePulseOffset(0.75f, 2.0f, 12.0f), 1e-5f);
        assertEquals(0.0f, TrailPartMath.sizePulseOffset(1.0f, 2.0f, 12.0f), 1e-5f);
    }

    @Test
    void interpolateOpacityCoversFadeInMainAndFadeOutPhases() {
        assertEquals(0.0f, TrailPartMath.interpolateOpacity(0.0f, 0.2f, 0.5f, 0.3f, 0.8f), 1e-6f);
        assertEquals(0.4f, TrailPartMath.interpolateOpacity(0.1f, 0.2f, 0.5f, 0.3f, 0.8f), 1e-6f);
        assertEquals(0.8f, TrailPartMath.interpolateOpacity(0.2f, 0.2f, 0.5f, 0.3f, 0.8f), 1e-6f);
        assertEquals(0.8f, TrailPartMath.interpolateOpacity(0.7f, 0.2f, 0.5f, 0.3f, 0.8f), 1e-6f);
        assertEquals(0.4f, TrailPartMath.interpolateOpacity(0.85f, 0.2f, 0.5f, 0.3f, 0.8f), 1e-5f);
        assertEquals(0.0f, TrailPartMath.interpolateOpacity(1.0f, 0.2f, 0.5f, 0.3f, 0.8f), 1e-5f);
    }

    @Test
    void interpolateRgbAndPackRgbaProduceExpectedChannelOrder() {
        int start = 0xFF0040;
        int end = 0x0080C0;
        int mid = TrailPartMath.interpolateRgb(start, end, 0.5f);
        assertEquals(0x7F4080, mid);

        assertEquals(start, TrailPartMath.interpolateRgb(start, start, 0.37f));

        int packed = TrailPartMath.packRgba(0x123456, 0xAB);
        assertEquals(0x12, packed & 0xFF);
        assertEquals(0x34, (packed >>> 8) & 0xFF);
        assertEquals(0x56, (packed >>> 16) & 0xFF);
        assertEquals(0xAB, (packed >>> 24) & 0xFF);
    }

    @Test
    void endpointOpacityFactorTapersBothEndsMatchingOriginalBranchOrder() {
        assertEquals(0.0f, TrailPartMath.endpointOpacityFactor(0, 2), 1e-6f);
        assertEquals(0.5f, TrailPartMath.endpointOpacityFactor(1, 2), 1e-6f);

        assertEquals(0.0f, TrailPartMath.endpointOpacityFactor(0, 5), 1e-6f);
        assertEquals(0.5f, TrailPartMath.endpointOpacityFactor(1, 5), 1e-6f);
        assertEquals(1.0f, TrailPartMath.endpointOpacityFactor(2, 5), 1e-6f);
        assertEquals(0.5f, TrailPartMath.endpointOpacityFactor(3, 5), 1e-6f);
        assertEquals(0.0f, TrailPartMath.endpointOpacityFactor(4, 5), 1e-6f);
    }

    @Test
    void viewportBoundsIntersectionAndPointChecksRespectPadding() {
        assertTrue(TrailPartMath.isPointNearViewport(105.0f, 50.0f, 10.0f, 0.0f, 0.0f, 100.0f, 100.0f));
        assertFalse(TrailPartMath.isPointNearViewport(111.0f, 50.0f, 10.0f, 0.0f, 0.0f, 100.0f, 100.0f));

        assertTrue(TrailPartMath.intersectsViewport(-20.0f, -20.0f, -5.0f, 10.0f, 5.0f, 0.0f, 0.0f, 100.0f, 100.0f));
        assertFalse(TrailPartMath.intersectsViewport(-20.0f, -20.0f, -6.0f, 10.0f, 5.0f, 0.0f, 0.0f, 100.0f, 100.0f));
    }

    @Test
    void cachedColorReturnsIdenticalInstanceForRepeatedRgb() {
        Color first = TrailPartMath.cachedColor(0x336699);
        Color second = TrailPartMath.cachedColor(0x336699);
        assertSame(first, second);
        assertEquals(0x33, first.getRed());
        assertEquals(0x66, first.getGreen());
        assertEquals(0x99, first.getBlue());
        assertEquals(255, first.getAlpha());
    }

}
