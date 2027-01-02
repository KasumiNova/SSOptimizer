package github.kasuminova.ssomagiclib.mixin;

import github.kasuminova.ssomagiclib.pipeline.PaintjobStateAccess;
import org.jspecify.annotations.Nullable;
import org.magiclib.paintjobs.MagicPaintjobManager;
import org.magiclib.paintjobs.MagicPaintjobManagerKt;
import org.magiclib.paintjobs.MagicPaintjobSpec;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = MagicPaintjobManagerKt.class, remap = false)
public abstract class MagicPaintjobManagerKtMixin {

    @Inject(method = "isUnlocked", at = @At("HEAD"), cancellable = true)
    private static void ssoOnIsUnlocked(@Nullable MagicPaintjobSpec spec, CallbackInfoReturnable<Boolean> cir) {
        if (spec == null) {
            return;
        }
        boolean unlocked = ((PaintjobStateAccess) (Object) MagicPaintjobManager.INSTANCE)
                .ssoIsUnlocked(spec.getId());
        cir.setReturnValue(unlocked);
    }

}
