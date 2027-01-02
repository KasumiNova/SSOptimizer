package github.kasuminova.ssoptimizer.mixin.ime;

import com.fs.starfarer.api.ui.TextFieldAPI;
import github.kasuminova.ssoptimizer.common.ime.core.TextFieldImeHooks;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameClassNames.STARFARER_SETTINGS_TEXT_FIELD_OWNER)
public abstract class SettingsTextFieldFactoryMixin {

    @Inject(
            method = GameMixinSignatures.TextFieldIme.CREATE_TEXT_FIELD + "(Ljava/lang/String;Ljava/lang/String;)"
                    + GameMixinSignatures.TextFieldIme.TEXT_FIELD_API_DESC,
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$registerCreatedTextField(final @Nullable String text, final @Nullable String font,
                                                      final CallbackInfoReturnable<TextFieldAPI> cir) {
        TextFieldImeHooks.registerCreatedTextField(cir.getReturnValue());
    }

}
