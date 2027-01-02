package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.ui.FocusedComponentTracker;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

final class ImeFocusTracker {

    private static final Logger LOGGER = Logger.getLogger(ImeFocusTracker.class);

    static final long STALE_RENDER_FRAME_THRESHOLD = 4L;

    private final CopyOnWriteArrayList<WeakReference<TextFieldAPI>> registeredFields = new CopyOnWriteArrayList<>();

    private final ImplicitFocusListener implicitFocusListener;

    private final Supplier<@Nullable TextFieldAPI> globalFocusedSupplier;

    private volatile @Nullable WeakReference<TextFieldAPI> explicitlyFocusedField;
    private volatile @Nullable WeakReference<TextFieldAPI> lastRenderedField;

    private volatile long frameSequence;
    private volatile long focusedSinceFrame;
    private volatile long lastRenderedFrame;

    ImeFocusTracker(final ImplicitFocusListener implicitFocusListener) {
        this(implicitFocusListener, ImeFocusTracker::readGlobalFocusedTextField);
    }

    ImeFocusTracker(final ImplicitFocusListener implicitFocusListener,
                    final @Nullable Supplier<@Nullable TextFieldAPI> globalFocusedSupplier) {
        this.implicitFocusListener = implicitFocusListener;
        this.globalFocusedSupplier = globalFocusedSupplier != null
                ? globalFocusedSupplier
                : ImeFocusTracker::readGlobalFocusedTextField;
    }

    void onFrameTick() {
        frameSequence++;
    }

    void onTextFieldRendered(final @Nullable TextFieldAPI textField) {
        if (textField == null || !textField.hasFocus()) {
            return;
        }
        lastRenderedField = new WeakReference<>(textField);
        lastRenderedFrame = frameSequence;
    }

    void register(final TextFieldAPI textField) {
        ensureRegistered(textField);
        if (textField.hasFocus()) {
            syncImplicitFocusedField(textField);
        }
    }

    void onFocusGained(final TextFieldAPI textField) {
        ensureRegistered(textField);
        markFocusedField(textField);
    }

    void onFocusLost(final @Nullable TextFieldAPI textField) {
        final WeakReference<TextFieldAPI> explicitRef = explicitlyFocusedField;
        final TextFieldAPI current = explicitRef != null ? explicitRef.get() : null;
        if (current == textField) {
            clearFocusedField();
        }
    }

    @Nullable
    TextFieldAPI currentFocusedField() {
        final WeakReference<TextFieldAPI> explicitRef = explicitlyFocusedField;
        final TextFieldAPI explicit = explicitRef != null ? explicitRef.get() : null;
        if (explicit != null) {
            if (explicit.hasFocus()) {
                return explicit;
            }
            clearFocusedField();
        } else {
            explicitlyFocusedField = null;
        }

        final TextFieldAPI globallyFocused = globalFocusedTextField();
        if (globallyFocused != null && globallyFocused.hasFocus()) {
            ensureRegistered(globallyFocused);
            syncImplicitFocusedField(globallyFocused);
            return globallyFocused;
        }

        final TextFieldAPI registeredFocused = focusedRegisteredField(explicit);
        if (registeredFocused != null) {
            syncImplicitFocusedField(registeredFocused);
            return registeredFocused;
        }

        return null;
    }

    @Nullable
    TextFieldAPI currentActiveFocusedField(final boolean enforceRenderActivity) {
        final TextFieldAPI focused = currentFocusedField();
        if (focused == null) {
            return null;
        }
        if (!enforceRenderActivity) {
            return focused;
        }
        final WeakReference<TextFieldAPI> lastRenderedRef = lastRenderedField;
        final TextFieldAPI rendered = lastRenderedRef != null ? lastRenderedRef.get() : null;
        return isRenderActivityFresh(frameSequence, focusedSinceFrame, rendered == focused, lastRenderedFrame)
                ? focused
                : null;
    }

    static boolean isRenderActivityFresh(final long currentFrame,
                                         final long focusedSinceFrame,
                                         final boolean renderedMatchesFocused,
                                         final long lastRenderedFrame) {
        if (currentFrame - focusedSinceFrame < STALE_RENDER_FRAME_THRESHOLD) {
            return true;
        }
        return renderedMatchesFocused && currentFrame - lastRenderedFrame < STALE_RENDER_FRAME_THRESHOLD;
    }

    void cleanupStaleReferences() {
        for (Iterator<WeakReference<TextFieldAPI>> it = registeredFields.iterator(); it.hasNext();) {
            final WeakReference<TextFieldAPI> ref = it.next();
            if (ref.get() == null) {
                registeredFields.remove(ref);
            }
        }
    }

    int registeredFieldCount() {
        return registeredFields.size();
    }

    private void markFocusedField(final TextFieldAPI textField) {
        final long currentFrame = frameSequence;
        explicitlyFocusedField = new WeakReference<>(textField);
        focusedSinceFrame = currentFrame;
        lastRenderedField = new WeakReference<>(textField);
        lastRenderedFrame = currentFrame;
    }

    private void clearFocusedField() {
        explicitlyFocusedField = null;
        lastRenderedField = null;
    }

    private @Nullable TextFieldAPI focusedRegisteredField(final @Nullable TextFieldAPI excluded) {
        for (WeakReference<TextFieldAPI> ref : registeredFields) {
            final TextFieldAPI field = ref.get();
            if (field != null && field != excluded && field.hasFocus()) {
                return field;
            }
        }
        return null;
    }

    private void ensureRegistered(final TextFieldAPI textField) {
        cleanupStaleReferences();
        for (WeakReference<TextFieldAPI> ref : registeredFields) {
            if (ref.get() == textField) {
                return;
            }
        }
        registeredFields.add(new WeakReference<>(textField));
        ImeDiagnostics.logTextFieldRegistration(textField, registeredFieldCount());
    }

    private void syncImplicitFocusedField(final @Nullable TextFieldAPI textField) {
        if (textField == null || !textField.hasFocus()) {
            return;
        }

        final WeakReference<TextFieldAPI> explicitRef = explicitlyFocusedField;
        final TextFieldAPI explicit = explicitRef != null ? explicitRef.get() : null;
        if (explicit == textField) {
            return;
        }

        markFocusedField(textField);
        implicitFocusListener.onImplicitFocus(textField);
    }

    private @Nullable TextFieldAPI globalFocusedTextField() {
        try {
            return globalFocusedSupplier.get();
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Failed to read the globally focused component.", e);
            return null;
        }
    }

    private static @Nullable TextFieldAPI readGlobalFocusedTextField() {
        final Object focused = FocusedComponentTracker.getCurrentFocusedComponent();
        return focused instanceof TextFieldAPI textField ? textField : null;
    }

    interface ImplicitFocusListener { void onImplicitFocus(TextFieldAPI textField); }

}
