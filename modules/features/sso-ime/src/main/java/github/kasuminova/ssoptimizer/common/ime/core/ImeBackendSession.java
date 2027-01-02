package github.kasuminova.ssoptimizer.common.ime.core;

import org.jspecify.annotations.Nullable;

final class ImeBackendSession {

    private final Object     stateLock = new Object();
    private final ImeBackend backend;

    private volatile boolean windowFocused = true;
    private volatile boolean imeActive;

    private @Nullable ImeCaretRect lastSentSpot;

    ImeBackendSession(final @Nullable ImeBackend backend) {
        this.backend = backend != null ? backend : new NoopImeBackend();
    }

    ImeBackend backend() {
        return backend;
    }

    boolean isWindowFocused() {
        return windowFocused;
    }

    boolean isImeActive() {
        return imeActive;
    }

    void focusIn(final @Nullable ImeCaretRect initialSpot) {
        synchronized (stateLock) {
            if (!windowFocused) {
                return;
            }
            final boolean newlyActivated = !imeActive;
            if (newlyActivated) {
                imeActive = true;
                lastSentSpot = null;
                backend.focusIn();
            }
            if (initialSpot != null && (newlyActivated || !initialSpot.equals(lastSentSpot))) {
                lastSentSpot = initialSpot;
                backend.updateSpot(initialSpot);
            }
        }
    }

    void focusOut() {
        synchronized (stateLock) {
            if (!imeActive) {
                return;
            }
            imeActive = false;
            lastSentSpot = null;
            backend.focusOut();
        }
    }

    void onWindowFocusLost() {
        synchronized (stateLock) {
            windowFocused = false;
            lastSentSpot = null;
            if (imeActive) {
                imeActive = false;
                backend.focusOut();
            }
        }
    }

    void onWindowFocusGained(final boolean hasFocusedField, final @Nullable ImeCaretRect initialSpot) {
        synchronized (stateLock) {
            windowFocused = true;
            lastSentSpot = null;
            if (!hasFocusedField) {
                if (imeActive) {
                    imeActive = false;
                    backend.focusOut();
                }
                return;
            }
            imeActive = true;
            backend.focusIn();
            if (initialSpot != null) {
                lastSentSpot = initialSpot;
                backend.updateSpot(initialSpot);
            }
        }
    }

    void updateSpot(final @Nullable ImeCaretRect rect) {
        updateSpot(rect, false);
    }

    void updateSpot(final @Nullable ImeCaretRect rect, final boolean force) {
        if (rect == null) {
            return;
        }
        synchronized (stateLock) {
            if (!windowFocused || !imeActive) {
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
