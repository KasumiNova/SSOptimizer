package github.kasuminova.ssoptimizer.mixin.ime;

import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.ui.ActionListener;
import com.fs.starfarer.ui.FocusedComponentTracker;
import com.fs.starfarer.ui.UIComponentBase;
import com.fs.starfarer.util.InputEvent;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.ime.core.TextFieldImeHooks;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameClassNames.TEXT_FIELD_IMPL)
public abstract class TextFieldImplementationMixin {

    @Inject(
            method = "<init>(Ljava/lang/String;Ljava/lang/String;Lcom/fs/starfarer/ui/ActionListener;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$registerCreatedTextField(final @Nullable String text, final @Nullable String font,
                                                      final @Nullable ActionListener actionListener,
                                                      final CallbackInfo ci) {
        TextFieldImeHooks.registerCreatedTextField((TextFieldAPI) (Object) this);
    }

    @Inject(
            method = "<init>(Ljava/lang/String;Ljava/lang/String;ZLcom/fs/starfarer/ui/ActionListener;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$registerCreatedTextFieldWithMinimalMode(final @Nullable String text, final @Nullable String font,
                                                                     final boolean minimalMode,
                                                                     final @Nullable ActionListener actionListener,
                                                                     final CallbackInfo ci) {
        TextFieldImeHooks.registerCreatedTextField((TextFieldAPI) (Object) this);
    }

    @Inject(
            method = GameMixinSignatures.TextFieldIme.GRAB_FOCUS
                    + GameMixinSignatures.TextFieldIme.GRAB_FOCUS_DESC,
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$onTextFieldFocusGained(final boolean playSound, final CallbackInfo ci) {
        TextFieldImeHooks.onTextFieldFocusGained((TextFieldAPI) (Object) this);
    }

    @Inject(
            method = GameMixinSignatures.TextFieldIme.RELEASE_FOCUS
                    + GameMixinSignatures.TextFieldIme.RELEASE_FOCUS_DESC,
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$onTextFieldFocusLost(final @Nullable InputEvent event, final CallbackInfo ci) {
        TextFieldImeHooks.onTextFieldFocusLost((TextFieldAPI) (Object) this);
    }

    @Inject(method = "renderImpl(F)V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$renderImePreeditOverlay(final float alphaMult, final CallbackInfo ci) {
        TextFieldImeHooks.renderPreeditOverlay((TextFieldAPI) (Object) this, alphaMult);
    }

    @Inject(
            method = "processInputImpl(Lcom/fs/starfarer/util/InputEventList;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$consumeLeakedTextFieldKeys(final @Nullable InputEventList events, final CallbackInfo ci) {
        if (FocusedComponentTracker.getCurrentFocusedComponent() == (Object) this
                && ((UIComponentBase) (Object) this).isEnabled()) {
            TextFieldImeHooks.consumeLeakedTextFieldKeys(events);
        }
    }

}
