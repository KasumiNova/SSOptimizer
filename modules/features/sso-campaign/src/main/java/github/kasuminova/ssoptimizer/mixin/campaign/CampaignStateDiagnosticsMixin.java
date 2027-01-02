package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameClassNames.CAMPAIGN_STATE_DOTTED, remap = false)
public abstract class CampaignStateDiagnosticsMixin {

    private static final String RAM_AND_VRAM_CHECK_KEY = "doRAMandVRAMChecksWhenRunningWithMods";

    @Redirect(
            method = "advance(FLcom/fs/starfarer/util/InputEventList;)V",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/settings/StarfarerSettings;getBoolean(Ljava/lang/String;)Z"),
            remap = false
    )
    private boolean ssoptimizer$disableLegacyRamAndVramDiagnostics(final String key) {
        if (RAM_AND_VRAM_CHECK_KEY.equals(key)) {
            return false;
        }
        return StarfarerSettings.getBoolean(key);
    }

}
