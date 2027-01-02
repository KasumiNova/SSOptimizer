package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import github.kasuminova.ssoptimizer.common.campaign.econ.TempModsProbeBridge;
import github.kasuminova.ssoptimizer.common.campaign.econ.TempModsProbeState;
import github.kasuminova.ssoptimizer.common.combat.StatMutationBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.LinkedHashMap;

@Mixin(targets = GameMixinSignatures.MutableStatWithTempMods.TARGET_CLASS, remap = false)
public abstract class MutableStatWithTempModsProbeMixin implements TempModsProbeBridge, StatMutationBridge {

    @Shadow
    private @Nullable LinkedHashMap<String, MutableStatWithTempMods.TemporaryStatMod> tempMods;

    @Unique
    private transient @Nullable TempModsProbeState ssoptimizer$probeState;

    @Override
    public boolean ssoptimizer$hasTempMods() {
        return this.tempMods != null && !this.tempMods.isEmpty();
    }

    @Override
    public void ssoptimizer$setTempModAddedListener(final @Nullable Runnable listener) {
        TempModsProbeState state = this.ssoptimizer$probeState;
        if (listener == null) {
            if (state != null) {
                state.tempModAddedListener = null;
            }
            return;
        }
        if (state == null) {
            state = new TempModsProbeState();
            this.ssoptimizer$probeState = state;
        }
        state.tempModAddedListener = listener;
    }

    @Override
    public void ssoptimizer$onMutated() {
        final TempModsProbeState state = this.ssoptimizer$probeState;
        final Runnable listener = state != null ? state.tempModAddedListener : null;
        if (listener != null) {
            listener.run();
        }
    }

    @Inject(
            method = "getMod(Ljava/lang/String;F)Lcom/fs/starfarer/api/combat/MutableStatWithTempMods$TemporaryStatMod;",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$notifyTempModAdded(final String source,
                                                final float durInDays,
                                                final CallbackInfoReturnable<MutableStatWithTempMods.TemporaryStatMod> cir) {
        final TempModsProbeState state = this.ssoptimizer$probeState;
        final Runnable listener = state != null ? state.tempModAddedListener : null;
        if (listener != null) {
            listener.run();
        }
    }

}
