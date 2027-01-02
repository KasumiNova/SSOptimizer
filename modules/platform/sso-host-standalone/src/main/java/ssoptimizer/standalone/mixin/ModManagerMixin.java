package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ssoptimizer.standalone.host.EnabledModListSource;
import ssoptimizer.standalone.host.StandaloneStage;

import java.util.List;

@Mixin(targets = "com.fs.starfarer.launcher.ModManager", remap = false)
public abstract class ModManagerMixin implements EnabledModListSource {

    @Shadow
    public abstract List<?> getEnabledMods();

    @Override
    public List<?> ssoptimizer$getEnabledMods() {
        return getEnabledMods();
    }

    @Inject(method = "<init>()V", at = @At("TAIL"))
    private void ssoptimizer$bindEnabledModListSource(CallbackInfo ci) {
        StandaloneStage.bindEnabledModListSource(this);
    }

}
