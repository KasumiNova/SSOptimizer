package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ssoptimizer.standalone.host.EnabledModIdSource;

@Mixin(targets = "com.fs.starfarer.launcher.ModManager$ModSpec", remap = false)
public abstract class ModSpecMixin implements EnabledModIdSource {

    @Shadow
    public abstract String getId();

    @Override
    public String ssoptimizer$getModId() {
        return getId();
    }

}
