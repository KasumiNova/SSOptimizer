package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.ui.TextFieldAPI;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

public final class ImeCoordinator {

    private static final ImeCoordinator INSTANCE = new ImeCoordinator(ImeBackends.createDefault());

    private final ImeBackendSession session;
    private final ImeFocusTracker   focusTracker;
    private final ImeCaretLocator   caretLocator;
    private final ImeTextCommitter  textCommitter;

    public ImeCoordinator(final @Nullable ImeBackend backend) {
        this(backend, null, null);
    }

    ImeCoordinator(final @Nullable ImeBackend backend,
                   final @Nullable Supplier<ImeCaretLocator.@Nullable ViewportMetrics> viewportSupplier) {
        this(backend, viewportSupplier, null);
    }

    ImeCoordinator(final @Nullable ImeBackend backend,
                   final @Nullable Supplier<ImeCaretLocator.@Nullable ViewportMetrics> viewportSupplier,
                   final @Nullable Supplier<@Nullable TextFieldAPI> globalFocusedSupplier) {
        session = new ImeBackendSession(backend);
        caretLocator = new ImeCaretLocator(viewportSupplier);
        focusTracker = globalFocusedSupplier != null
                ? new ImeFocusTracker(this::onImplicitFocus, globalFocusedSupplier)
                : new ImeFocusTracker(this::onImplicitFocus);
        textCommitter = new ImeTextCommitter(session);
    }

    public static ImeCoordinator getInstance() {
        return INSTANCE;
    }

    public ImeBackend backend() {
        return session.backend();
    }

    public void register(final @Nullable TextFieldAPI textField) {
        if (textField != null) {
            focusTracker.register(textField);
        }
    }

    public void onFocusGained(final @Nullable TextFieldAPI textField) {
        if (textField == null) {
            return;
        }
        focusTracker.onFocusGained(textField);
        session.focusIn(caretLocator.locate(textField));
        ImeDiagnostics.logTextFieldFocus("focused", textField, focusTracker.registeredFieldCount());
    }

    public void onFocusLost(final @Nullable TextFieldAPI textField) {
        focusTracker.onFocusLost(textField);
        if (textField != null) {
            ImeDiagnostics.logTextFieldFocus("blurred", textField, focusTracker.registeredFieldCount());
        }
        reconcileFocusState(true);
    }

    public void onFocusedComponentChanged() {
        reconcileFocusState(true);
    }

    public void onTextFieldRendered(final @Nullable TextFieldAPI textField) {
        focusTracker.onTextFieldRendered(textField);
    }

    public void onWindowFocusChanged(final boolean focused) {
        if (!focused) {
            session.onWindowFocusLost();
            return;
        }

        final TextFieldAPI currentFocusedField = focusTracker.currentActiveFocusedField(true);
        session.onWindowFocusGained(currentFocusedField != null,
                currentFocusedField != null ? caretLocator.locate(currentFocusedField) : null);
    }

    public boolean shouldCaptureImeInput() {
        return session.isWindowFocused() && focusTracker.currentActiveFocusedField(true) != null;
    }

    public @Nullable TextFieldAPI focusedTextField() {
        focusTracker.cleanupStaleReferences();
        return focusTracker.currentActiveFocusedField(true);
    }

    public ImeCandidateState currentCandidateState() {
        if (!shouldCaptureImeInput()) {
            return ImeCandidateState.EMPTY;
        }
        final ImeCandidateState state = session.backend().currentCandidateState();
        return state != null ? state : ImeCandidateState.EMPTY;
    }

    public void selectCandidate(final int index) {
        if (shouldCaptureImeInput()) {
            session.backend().selectCandidate(index);
        }
    }

    public void prevPage() {
        if (shouldCaptureImeInput()) {
            session.backend().prevPage();
        }
    }

    public void nextPage() {
        if (shouldCaptureImeInput()) {
            session.backend().nextPage();
        }
    }

    public String currentPreeditFor(final @Nullable TextFieldAPI textField) {
        if (textField == null || !shouldCaptureImeInput() || focusTracker.currentActiveFocusedField(true) != textField) {
            return "";
        }
        final String preedit = session.backend().currentPreeditText();
        return preedit != null ? preedit : "";
    }

    public @Nullable ImeCaretRect computeCurrentCaretRect() {
        focusTracker.cleanupStaleReferences();
        return caretLocator.locate(focusTracker.currentActiveFocusedField(true));
    }

    public void syncCaretSpot() {
        if (!shouldCaptureImeInput()) {
            session.focusOut();
            return;
        }
        session.updateSpot(computeCurrentCaretRect());
    }

    public void pollAndApplyCommittedText() {
        session.backend().pollEvents();
        if (session.isWindowFocused()) {
            focusTracker.onFrameTick();
        }
        focusTracker.cleanupStaleReferences();
        final TextFieldAPI focused = reconcileFocusState(true);
        if (focused == null) {
            drainStaleCommittedText();
            return;
        }
        if (textCommitter.pollAndApplyCommittedText(focused, focusTracker.registeredFieldCount())) {
            session.updateSpot(caretLocator.locate(focused));
        }
    }

    private @Nullable TextFieldAPI reconcileFocusState(final boolean enforceRenderActivity) {
        final TextFieldAPI focused = focusTracker.currentActiveFocusedField(enforceRenderActivity);
        if (focused == null || !session.isWindowFocused()) {
            session.focusOut();
            return null;
        }
        session.focusIn(caretLocator.locate(focused));
        return focused;
    }

    private void drainStaleCommittedText() {
        while (session.backend().pollCommittedText() != null) {
            // 失焦后丢弃残留的已提交文本，避免延迟写入下一次打开的输入框。
        }
    }

    private void onImplicitFocus(final TextFieldAPI textField) {
        if (session.isWindowFocused()) {
            session.focusIn(caretLocator.locate(textField));
        }
        ImeDiagnostics.logTextFieldFocus("focused-implicit", textField, focusTracker.registeredFieldCount());
    }

}
