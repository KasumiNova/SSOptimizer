package github.kasuminova.ssfwlib.mixin;

import github.kasuminova.ssfwlib.pipeline.CallUtilsBridgeState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "fw.lib.FWModPlugin", remap = false)
public abstract class FwModPluginMixin {

    @Inject(method = "initCallUtils()V", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$registerModClassLoader(final CallbackInfo ci) {
        CallUtilsBridgeState.updateCallerClass(FwModPluginMixin.class);
    }

    @Redirect(
            method = "initCallUtils()V",
            at = @At(value = "INVOKE", target = "Ljava/lang/System;load(Ljava/lang/String;)V"),
            remap = false
    )
    private static void ssoptimizer$maybeSkipNativeLoad(final String path) {
        if (CallUtilsBridgeState.shouldSkipNativeLoad(path, FwModPluginMixin.class)) {
            return;
        }
        System.load(path);
    }

}
