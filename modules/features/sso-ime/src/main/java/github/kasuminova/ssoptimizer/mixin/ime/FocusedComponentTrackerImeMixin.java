package github.kasuminova.ssoptimizer.mixin.ime;

import com.fs.starfarer.ui.FocusedComponent;
import github.kasuminova.ssoptimizer.common.ime.core.TextFieldImeHooks;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(targets = GameClassNames.FOCUSED_COMPONENT_TRACKER)
public abstract class FocusedComponentTrackerImeMixin {

    @Inject(method = GameMixinSignatures.TextFieldIme.ADD_FOCUSED_COMPONENT, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onAddFocusedComponent(final @Nullable FocusedComponent component, final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

    @Inject(method = GameMixinSignatures.TextFieldIme.SET_FOCUSED_COMPONENT, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onSetFocusedComponent(final @Nullable FocusedComponent component, final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

    @Inject(method = GameMixinSignatures.TextFieldIme.RELEASE_FOCUS_WITH_OWNER_CHECK, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onReleaseFocusWithOwnerCheck(final @Nullable FocusedComponent component, final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

    @Inject(method = GameMixinSignatures.TextFieldIme.RELEASE_FOCUS_IF_CURRENT, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onReleaseFocusIfCurrent(final @Nullable FocusedComponent component, final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

    @Inject(method = GameMixinSignatures.TextFieldIme.REMOVE_FOCUSED_COMPONENT, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onRemoveFocusedComponent(final @Nullable FocusedComponent component, final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

    @Inject(method = GameMixinSignatures.TextFieldIme.CLEAR_FOCUSED_COMPONENTS, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onClearFocusedComponents(final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

    @Inject(method = GameMixinSignatures.TextFieldIme.SET_FOCUSED_COMPONENTS, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$onSetFocusedComponents(final @Nullable List<FocusedComponent> components, final CallbackInfo ci) {
        TextFieldImeHooks.onFocusedComponentChanged();
    }

}
