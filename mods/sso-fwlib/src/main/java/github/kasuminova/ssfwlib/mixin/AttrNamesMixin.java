package github.kasuminova.ssfwlib.mixin;

import github.kasuminova.ssfwlib.pipeline.FwJsonNameSanitizer;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(targets = "fw.lib.calllib.AttrNames", remap = false)
public abstract class AttrNamesMixin {

    @ModifyVariable(
            method = "loadFromJSON(Lorg/json/JSONObject;)V",
            at = @At("HEAD"),
            argsOnly = true,
            remap = false
    )
    private static @Nullable JSONObject ssoptimizer$sanitizeAttrNames(final @Nullable JSONObject json) {
        return FwJsonNameSanitizer.sanitizeIfEnabled(json, false, "AttrNames");
    }

}
