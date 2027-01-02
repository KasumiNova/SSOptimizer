package github.kasuminova.ssoptimizer.common.ime.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ImeCandidateLayoutTest {

    @Test
    void horizontalLayoutPlacesPanelBelowAnchorAndSupportsHitTesting() {
        final ImeCandidateLayout.LayoutResult layout = ImeCandidateLayout.compute(
                200.0f, 500.0f, 524.0f,
                1920.0f, 1080.0f,
                0.0f, 0.0f,
                new float[] {48.0f, 52.0f, 44.0f},
                18.0f,
                false,
                true
        );
        assertFalse(layout.placedAbove());
        assertEquals(200.0f, layout.panelRect().x(), 0.01f);
        assertTrue(layout.panelRect().y() + layout.panelRect().height() < 500.0f);
        assertEquals(3, layout.itemRects().length);
        assertNotNull(layout.prevButtonRect());
        assertNotNull(layout.nextButtonRect());

        final ImeCandidateLayout.Rect second = layout.itemRects()[1];
        final ImeCandidateLayout.HitResult hitCandidate = layout.hitTest(
                second.x() + second.width() * 0.5f,
                second.y() + second.height() * 0.5f
        );
        assertEquals(ImeCandidateLayout.HitKind.CANDIDATE, hitCandidate.kind());
        assertEquals(1, hitCandidate.candidateIndex());

        final ImeCandidateLayout.HitResult hitNext = layout.hitTest(
                layout.nextButtonRect().x() + 2.0f,
                layout.nextButtonRect().y() + 2.0f
        );
        assertEquals(ImeCandidateLayout.HitKind.NEXT_PAGE, hitNext.kind());
        assertEquals(ImeCandidateLayout.HitKind.MISS, layout.hitTest(10.0f, 10.0f).kind());
    }

    @Test
    void flipsAboveAnchorNearBottomAndClampsRightEdge() {
        final ImeCandidateLayout.LayoutResult layout = ImeCandidateLayout.compute(
                1850.0f, 16.0f, 42.0f,
                1920.0f, 1080.0f,
                60.0f, 0.0f,
                new float[] {80.0f, 80.0f, 80.0f},
                20.0f,
                false,
                false
        );
        assertTrue(layout.placedAbove());
        assertTrue(layout.panelRect().y() >= 42.0f);
        assertTrue(layout.panelRect().x() + layout.panelRect().width() <= 1920.0f - ImeCandidateLayout.SCREEN_MARGIN + 0.01f);
        assertTrue(layout.hasHeader());
    }

    @Test
    void verticalLayoutStacksItemsFromTopToBottom() {
        final ImeCandidateLayout.LayoutResult layout = ImeCandidateLayout.compute(
                100.0f, 600.0f, 624.0f,
                1920.0f, 1080.0f,
                0.0f, 0.0f,
                new float[] {60.0f, 90.0f, 70.0f},
                18.0f,
                true,
                true
        );
        assertEquals(3, layout.itemRects().length);
        assertTrue(layout.itemRects()[0].y() > layout.itemRects()[1].y());
        assertTrue(layout.itemRects()[1].y() > layout.itemRects()[2].y());
        assertEquals(layout.itemRects()[0].width(), layout.itemRects()[1].width(), 0.01f);
        assertNotNull(layout.prevButtonRect());
        assertTrue(layout.itemRects()[2].y() > layout.prevButtonRect().y());
    }

}
