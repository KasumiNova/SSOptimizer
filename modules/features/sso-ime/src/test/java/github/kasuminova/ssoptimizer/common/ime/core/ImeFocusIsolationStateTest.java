package github.kasuminova.ssoptimizer.common.ime.core;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ImeFocusIsolationStateTest {

    @Test
    void backendSessionDeduplicatesFocusTransitionsAndForcesDisableOnWindowFocusGainWithoutField() {
        final RecordingBackend backend = new RecordingBackend();
        final ImeBackendSession session = new ImeBackendSession(backend);
        final ImeCaretRect spotA = new ImeCaretRect(100, 200, 24);
        final ImeCaretRect spotB = new ImeCaretRect(140, 200, 24);

        session.focusOut();
        assertEquals(0, backend.focusOutCount);
        assertFalse(session.isImeActive());

        session.focusIn(spotA);
        session.focusIn(spotA);
        assertTrue(session.isImeActive());
        assertEquals(1, backend.focusInCount);
        assertEquals(1, backend.spotUpdateCount);

        session.focusIn(spotB);
        assertEquals(1, backend.focusInCount);
        assertEquals(2, backend.spotUpdateCount);

        session.focusOut();
        session.focusOut();
        assertFalse(session.isImeActive());
        assertEquals(1, backend.focusOutCount);

        session.onWindowFocusLost();
        assertFalse(session.isWindowFocused());
        assertEquals(1, backend.focusOutCount);

        session.focusIn(spotA);
        assertFalse(session.isImeActive());
        assertEquals(1, backend.focusInCount);

        session.onWindowFocusGained(false, null);
        assertTrue(session.isWindowFocused());
        assertFalse(session.isImeActive());
        assertEquals(1, backend.focusInCount);
        assertEquals(1, backend.focusOutCount);

        session.onWindowFocusGained(true, spotA);
        assertTrue(session.isImeActive());
        assertEquals(2, backend.focusInCount);
        assertEquals(3, backend.spotUpdateCount);

        session.onWindowFocusLost();
        assertFalse(session.isImeActive());
        assertEquals(2, backend.focusOutCount);
    }

    private static final class RecordingBackend implements ImeBackend {

        int focusInCount;
        int focusOutCount;
        int spotUpdateCount;

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public void focusIn() {
            focusInCount++;
        }

        @Override
        public void focusOut() {
            focusOutCount++;
        }

        @Override
        public void updateSpot(final ImeCaretRect rect) {
            spotUpdateCount++;
        }

        @Override
        public @Nullable String pollCommittedText() {
            return null;
        }

        @Override
        public String currentPreeditText() {
            return "";
        }

        @Override
        public boolean isComposing() {
            return false;
        }

    }

}
