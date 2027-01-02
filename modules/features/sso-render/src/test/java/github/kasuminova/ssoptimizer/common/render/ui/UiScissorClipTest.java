package github.kasuminova.ssoptimizer.common.render.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiScissorClipTest {

    @Test
    void intersectsRectHandlesInsideOutsidePaddingAndDegenerateBounds() {
        assertTrue(UiScissorClip.intersectsRect(10f, 20f, 100f, 30f, 0f, 0f, 200f, 200f, 0f, 0f));
        assertFalse(UiScissorClip.intersectsRect(210f, 20f, 100f, 30f, 0f, 0f, 200f, 200f, 0f, 0f));
        assertTrue(UiScissorClip.intersectsRect(210f, 20f, 100f, 30f, 0f, 0f, 200f, 200f, 12f, 0f));
        assertFalse(UiScissorClip.intersectsRect(10f, 230f, 100f, 30f, 0f, 0f, 200f, 200f, 0f, 24f));
        assertTrue(UiScissorClip.intersectsRect(10f, 224f, 100f, 30f, 0f, 0f, 200f, 200f, 0f, 24f));

        assertFalse(UiScissorClip.intersectsRect(10f, 10f, 50f, 50f, 100f, 100f, 100f, 200f, 500f, 500f));
        assertFalse(UiScissorClip.intersectsRect(10f, 10f, 50f, 50f, 100f, 100f, 200f, 100f, 500f, 500f));

        assertTrue(UiScissorClip.intersectsRect(-500f, -500f, 0f, 20f, 0f, 0f, 200f, 200f, 0f, 0f));
        assertTrue(UiScissorClip.intersectsRect(-500f, -500f, 20f, 0f, 0f, 0f, 200f, 200f, 0f, 0f));
    }

    @Test
    void intersectClipRectsClampsNestedAndDisjointRegions() {
        final float[] out = new float[4];

        UiScissorClip.intersectClipRects(10f, 20f, 210f, 220f, 50f, 0f, 200f, 100f, out);
        assertArrayEquals(new float[] {50f, 20f, 210f, 100f}, out, 1e-6f);

        UiScissorClip.intersectClipRects(10f, 20f, 110f, 120f, 200f, 300f, 50f, 50f, out);
        assertArrayEquals(new float[] {200f, 300f, 200f, 300f}, out, 1e-6f);

        UiScissorClip.intersectClipRects(0f, 0f, 100f, 100f, 20f, 30f, -10f, 40f, out);
        assertArrayEquals(new float[] {20f, 30f, 20f, 70f}, out, 1e-6f);
    }

    @Test
    void computeLabelBoundsCoversOverflowingTextForAllAlignments() {
        final float[] out = new float[4];

        UiScissorClip.computeLabelBounds(100f, 50f, 2f, 20f, 200f, 40f, 1, 1, 0f, 0f, 0f, 0f, out);
        assertArrayEquals(new float[] {1f, 40f, 201f, 80f}, out, 1e-6f);

        UiScissorClip.computeLabelBounds(100f, 50f, 30f, 20f, 120f, 50f, 2, 2, 4f, 6f, 0f, 5f, out);
        assertArrayEquals(new float[] {10f, 15f, 136f, 75f}, out, 1e-6f);

        UiScissorClip.computeLabelBounds(100f, 50f, 30f, 20f, 120f, 50f, 0, 0, 5f, 2f, 8f, 3f, out);
        assertArrayEquals(new float[] {92f, 47f, 212f, 103f}, out, 1e-6f);
    }

}
