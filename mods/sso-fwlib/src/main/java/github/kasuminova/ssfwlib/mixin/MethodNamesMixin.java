package github.kasuminova.ssfwlib.mixin;

import github.kasuminova.ssfwlib.pipeline.FwJsonNameSanitizer;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(targets = "fw.lib.calllib.MethodNames", remap = false)
public abstract class MethodNamesMixin {

    @ModifyVariable(
            method = "loadFromJSON(Lorg/json/JSONObject;)V",
            at = @At("HEAD"),
            argsOnly = true,
            remap = false
    )
    private static @Nullable JSONObject ssoptimizer$sanitizeMethodNames(final @Nullable JSONObject json) {
        return FwJsonNameSanitizer.sanitizeIfEnabled(json, true, "MethodNames");
    }

}
