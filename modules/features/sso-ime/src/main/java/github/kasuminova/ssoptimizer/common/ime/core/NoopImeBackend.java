package github.kasuminova.ssoptimizer.common.ime.core;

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
    public String pollCommittedText() {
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
