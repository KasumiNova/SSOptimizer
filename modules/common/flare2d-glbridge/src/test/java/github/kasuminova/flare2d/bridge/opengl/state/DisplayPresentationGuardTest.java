package github.kasuminova.flare2d.bridge.opengl.state;

import github.kasuminova.flare2d.bridge.opengl.state.DisplayPresentationGuard.PresentAction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DisplayPresentationGuardTest {

    @Test
    void rejectsNonPositiveSyncFrameCount() {
        assertThrows(IllegalArgumentException.class, () -> new DisplayPresentationGuard(0));
        assertThrows(IllegalArgumentException.class, () -> new DisplayPresentationGuard(-1));
    }

    @Test
    void steadyVisibleWindowPresentsNormallyWithoutSyncBarrier() {
        final DisplayPresentationGuard guard = new DisplayPresentationGuard(4);

        assertEquals(PresentAction.PRESENT_NORMAL, guard.beforePresent(true));
        assertFalse(guard.shouldSyncCurrentFrame());
        assertFalse(guard.onMessagesProcessed(true));
        assertFalse(guard.shouldSyncCurrentFrame());
    }

    @Test
    void unpausedCombatMinimizeSkipsPresentAndRebindsOnRestoreThenConverges() {
        final DisplayPresentationGuard guard = new DisplayPresentationGuard(3);

        assertEquals(PresentAction.SKIP_MINIMIZED, guard.beforePresent(false));
        assertTrue(guard.isMinimizedObserved());
        assertFalse(guard.shouldSyncCurrentFrame());

        assertEquals(PresentAction.SKIP_MINIMIZED, guard.beforePresent(false));
        assertFalse(guard.onMessagesProcessed(false));

        assertEquals(PresentAction.SKIP_AND_REBIND, guard.beforePresent(true));
        assertFalse(guard.isMinimizedObserved());
        assertTrue(guard.shouldSyncCurrentFrame());
        assertEquals(3, guard.restoreSyncFramesRemaining());

        assertEquals(PresentAction.PRESENT_SYNC, guard.beforePresent(true));
        assertTrue(guard.shouldSyncCurrentFrame());
        assertEquals(PresentAction.PRESENT_SYNC, guard.beforePresent(true));
        assertTrue(guard.shouldSyncCurrentFrame());
        assertEquals(PresentAction.PRESENT_SYNC, guard.beforePresent(true));
        assertFalse(guard.shouldSyncCurrentFrame());

        assertEquals(PresentAction.PRESENT_NORMAL, guard.beforePresent(true));
    }

    @Test
    void idleLoopRestoreDetectedInProcessMessagesTriggersImmediateRebindAndSyncFrames() {
        final DisplayPresentationGuard guard = new DisplayPresentationGuard(2);

        assertFalse(guard.onMessagesProcessed(false));
        assertTrue(guard.isMinimizedObserved());
        assertFalse(guard.shouldSyncCurrentFrame());

        assertTrue(guard.onMessagesProcessed(true));
        assertFalse(guard.isMinimizedObserved());
        assertTrue(guard.shouldSyncCurrentFrame());

        assertEquals(PresentAction.PRESENT_SYNC, guard.beforePresent(true));
        assertEquals(PresentAction.PRESENT_SYNC, guard.beforePresent(true));
        assertFalse(guard.shouldSyncCurrentFrame());
        assertEquals(PresentAction.PRESENT_NORMAL, guard.beforePresent(true));
    }

    @Test
    void reMinimizingDuringRestoreConvergenceAbortsSyncAndResetsToMinimized() {
        final DisplayPresentationGuard guard = new DisplayPresentationGuard(4);

        assertFalse(guard.onMessagesProcessed(false));
        assertTrue(guard.onMessagesProcessed(true));
        assertEquals(PresentAction.PRESENT_SYNC, guard.beforePresent(true));
        assertEquals(3, guard.restoreSyncFramesRemaining());

        assertEquals(PresentAction.SKIP_MINIMIZED, guard.beforePresent(false));
        assertTrue(guard.isMinimizedObserved());
        assertEquals(0, guard.restoreSyncFramesRemaining());
        assertFalse(guard.shouldSyncCurrentFrame());

        assertTrue(guard.onMessagesProcessed(true));
        assertEquals(4, guard.restoreSyncFramesRemaining());
    }

    @Test
    void resetClearsMinimizedAndConvergenceState() {
        final DisplayPresentationGuard guard = new DisplayPresentationGuard(4);

        assertFalse(guard.onMessagesProcessed(false));
        assertTrue(guard.onMessagesProcessed(true));
        guard.reset();

        assertFalse(guard.isMinimizedObserved());
        assertEquals(0, guard.restoreSyncFramesRemaining());
        assertFalse(guard.shouldSyncCurrentFrame());
        assertEquals(PresentAction.PRESENT_NORMAL, guard.beforePresent(true));
    }

}
