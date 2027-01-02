package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.ui.TextFieldAPI;
import org.jspecify.annotations.Nullable;

final class ImeTextCommitter {

    private final ImeBackendSession session;

    ImeTextCommitter(final ImeBackendSession session) {
        this.session = session;
    }

    boolean pollAndApplyCommittedText(final @Nullable TextFieldAPI focused,
                                      final int registeredFieldCount) {
        if (focused == null) {
            ImeDiagnostics.logFocuslessComposition(
                    registeredFieldCount,
                    session.backend().isComposing(),
                    session.backend().currentPreeditText());
            return false;
        }

        boolean applied = false;
        String committed;
        while ((committed = session.backend().pollCommittedText()) != null) {
            ImeDiagnostics.logCommittedText(committed);
            if (appendCommittedText(focused, committed)) {
                applied = true;
            }
        }
        return applied;
    }

    private boolean appendCommittedText(final TextFieldAPI focused,
                                        final String committed) {
        if (committed.isEmpty()) {
            return false;
        }
        boolean applied = false;
        for (int i = 0; i < committed.length(); i++) {
            final char ch = committed.charAt(i);
            if (Character.isISOControl(ch)) {
                continue;
            }
            if (!focused.appendCharIfPossible(ch)) {
                final String existing = focused.getText() != null ? focused.getText() : "";
                focused.setText(existing + ch);
            }
            applied = true;
        }
        return applied;
    }

}
