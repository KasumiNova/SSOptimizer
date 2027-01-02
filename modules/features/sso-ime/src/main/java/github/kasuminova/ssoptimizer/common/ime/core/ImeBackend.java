package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;

public interface ImeBackend {

    boolean isAvailable();

    void focusIn();

    void focusOut();

    void updateSpot(ImeCaretRect rect);

    String pollCommittedText();

    String currentPreeditText();

    boolean isComposing();

    default void detach() {
    }

    default void pollEvents() {
    }

    default ImeCandidateState currentCandidateState() {
        return ImeCandidateState.EMPTY;
    }

    default void selectCandidate(final int index) {
    }

    default void prevPage() {
    }

    default void nextPage() {
    }

}
