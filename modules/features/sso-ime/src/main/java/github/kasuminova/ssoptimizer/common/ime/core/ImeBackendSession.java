package github.kasuminova.ssoptimizer.common.ime.core;

final class ImeBackendSession {
    private final Object       stateLock     = new Object();
    private final ImeBackend   backend;
    private volatile boolean   windowFocused = true;
    private       ImeCaretRect lastSentSpot;

    ImeBackendSession(final ImeBackend backend) {
        this.backend = backend != null ? backend : new NoopImeBackend();
    }

    ImeBackend backend() {
        return backend;
    }

    boolean isWindowFocused() {
        return windowFocused;
    }

    void focusIn(final ImeCaretRect initialSpot) {
        synchronized (stateLock) {
            if (!windowFocused) {
                return;
            }
            lastSentSpot = null;
            backend.focusIn();
            if (initialSpot != null) {
                lastSentSpot = initialSpot;
                backend.updateSpot(initialSpot);
            }
        }
    }

    void focusOut() {
        synchronized (stateLock) {
            lastSentSpot = null;
            backend.focusOut();
        }
    }

    void onWindowFocusLost() {
        synchronized (stateLock) {
            windowFocused = false;
            lastSentSpot = null;
            backend.focusOut();
        }
    }

    void onWindowFocusGained(final boolean hasFocusedField, final ImeCaretRect initialSpot) {
        synchronized (stateLock) {
            windowFocused = true;
            lastSentSpot = null;
            if (!hasFocusedField) {
                return;
            }
            backend.focusIn();
            if (initialSpot != null) {
                lastSentSpot = initialSpot;
                backend.updateSpot(initialSpot);
            }
        }
    }

    void updateSpot(final ImeCaretRect rect) {
        updateSpot(rect, false);
    }

    void updateSpot(final ImeCaretRect rect, final boolean force) {
        if (rect == null) {
            return;
        }
        synchronized (stateLock) {
            if (!windowFocused) {
                return;
            }
            if (!force && rect.equals(lastSentSpot)) {
                return;
            }
            lastSentSpot = rect;
            backend.updateSpot(rect);
        }
    }
}
