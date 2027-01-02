package github.kasuminova.ssoptimizer.common.ime.core;

import org.jspecify.annotations.Nullable;

public final class NoopImeBackend implements ImeBackend {

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public void focusIn() {
    }

    @Override
    public void focusOut() {
    }

    @Override
    public void updateSpot(final ImeCaretRect rect) {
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
