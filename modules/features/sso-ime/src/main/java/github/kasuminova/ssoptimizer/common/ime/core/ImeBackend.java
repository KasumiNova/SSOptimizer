package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.jspecify.annotations.Nullable;

public interface ImeBackend {

    boolean isAvailable();

    void focusIn();

    void focusOut();

    void updateSpot(ImeCaretRect rect);

    @Nullable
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
