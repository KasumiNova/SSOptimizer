package github.kasuminova.ssoptimizer.mixin.ime;

import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.ime.core.ImeCoordinator;
import github.kasuminova.ssoptimizer.common.ime.core.TextFieldImeHooks;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridge;
import github.kasuminova.ssoptimizer.util.window.WindowPlatformBridges;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameClassNames.INPUT_STATE)
public abstract class InputStateImeMixin {

    @Inject(method = "getEvents()Lcom/fs/starfarer/util/InputEventList;", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$drainWindowFocusBeforeEvents(final CallbackInfoReturnable<InputEventList> cir) {
        final WindowPlatformBridge bridge = WindowPlatformBridges.currentOrNull();
        if (bridge == null) {
            return;
        }
        final ImeCoordinator coordinator = ImeCoordinator.getInstance();
        Boolean focused;
        while ((focused = bridge.pollWindowFocusChange()) != null) {
            coordinator.onWindowFocusChanged(focused);
        }
    }

    @Inject(method = "getEvents()Lcom/fs/starfarer/util/InputEventList;", at = @At("RETURN"), remap = false)
    private static void ssoptimizer$pollImeAfterEvents(final CallbackInfoReturnable<InputEventList> cir) {
        TextFieldImeHooks.handleCandidatePanelMouseEvents(cir.getReturnValue());
        final ImeCoordinator coordinator = ImeCoordinator.getInstance();
        coordinator.pollAndApplyCommittedText();
        coordinator.syncCaretSpot();
    }

}
