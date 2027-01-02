package github.kasuminova.ssoptimizer.common.ime.sdl;

import github.kasuminova.ssoptimizer.common.ime.core.ImeBackend;
import github.kasuminova.ssoptimizer.common.ime.core.ImeCaretRect;
import github.kasuminova.ssoptimizer.common.ime.core.ImeDiagnostics;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.Supplier;

public final class SdlImeBackend implements ImeBackend {

    private final Supplier<@Nullable WindowPlatformBridge> bridgeSupplier;

    public SdlImeBackend() {
        this(WindowPlatformBridges::currentOrNull);
    }

    public SdlImeBackend(final Supplier<@Nullable WindowPlatformBridge> bridgeSupplier) {
        this.bridgeSupplier = Objects.requireNonNull(bridgeSupplier, "bridgeSupplier");
    }

    @Override
    public boolean isAvailable() {
        return bridgeSupplier.get() != null;
    }

    @Override
    public void focusIn() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge == null) {
            ImeDiagnostics.logLifecycle("enable-skipped", this, 0L, "reason=bridge-unavailable");
            return;
        }
        bridge.setTextInputEnabled(true);
        ImeDiagnostics.logLifecycle("enabled", this, 0L, "reason=focus-gained");
    }

    @Override
    public void focusOut() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge == null) {
            ImeDiagnostics.logLifecycle("disable-skipped", this, 0L, "reason=bridge-unavailable");
            return;
        }
        bridge.setTextInputEnabled(false);
        ImeDiagnostics.logLifecycle("disabled", this, 0L, "reason=focus-lost");
    }

    @Override
    public void updateSpot(final ImeCaretRect rect) {
        if (rect == null) {
            return;
        }
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge == null) {
            return;
        }
        bridge.setTextInputArea(rect.x(), rect.y(), 1, rect.height(), 0);
    }

    @Override
    public @Nullable String pollCommittedText() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        return bridge != null ? bridge.pollCommittedText() : null;
    }

    @Override
    public String currentPreeditText() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        if (bridge == null) {
            return "";
        }
        final String preedit = bridge.currentPreeditText();
        return preedit != null ? preedit : "";
    }

    @Override
    public boolean isComposing() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        return bridge != null && bridge.isComposing();
    }

    @Override
    public ImeCandidateState currentCandidateState() {
        final WindowPlatformBridge bridge = bridgeSupplier.get();
        return bridge != null ? bridge.currentCandidateState() : ImeCandidateState.EMPTY;
    }

}
