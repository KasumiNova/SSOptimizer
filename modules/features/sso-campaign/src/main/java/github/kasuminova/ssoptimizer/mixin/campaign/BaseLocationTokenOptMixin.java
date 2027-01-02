package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import github.kasuminova.ssoptimizer.common.campaign.BaseLocationIndexBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Objects;

@Mixin(targets = GameMixinSignatures.BaseLocation.LOCATION_TOKEN_CLASS, remap = false)
public abstract class BaseLocationTokenOptMixin {

    @Shadow
    public abstract @Nullable String getId();

    @Shadow
    public abstract @Nullable LocationAPI getContainingLocation();

    @Inject(method = "setId(Ljava/lang/String;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$syncIdIndexOnRename(final @Nullable String newId, final CallbackInfo ci) {
        final String oldId = this.getId();
        if (Objects.equals(oldId, newId)) {
            return;
        }
        if (this.getContainingLocation() instanceof BaseLocationIndexBridge bridge) {
            bridge.ssoptimizer$onEntityRenamed((SectorEntityToken) (Object) this, oldId, newId);
        }
    }

}
