package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.ui.UIComponentAPI;
import com.fs.starfarer.coreui.FleetLogisticsPanel;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.ui.LabelImpl;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameMixinSignatures.FleetLogisticsResourceRow.TARGET_CLASS, remap = false)
public abstract class LogisticsResourceRowAlignmentMixin {

    private static final float ICON_GAP_PX = 3.0f;
    // 原版英文 insignia15LTaa.fnt 中字符 '0' 的 xAdvance 为 7px，4 位与 5 位预设宽度分别为 28px 和 35px。
    private static final float VANILLA_FOUR_DIGIT_WIDTH_PX = 28.0f;
    private static final float VANILLA_FIVE_DIGIT_WIDTH_PX = 35.0f;

    @Shadow(remap = false)
    public LabelImpl value;

    @Shadow(remap = false)
    public float minValueWidth;

    @Inject(method = GameMixinSignatures.FleetLogisticsResourceRow.CTOR_FULL, at = @At("TAIL"), remap = false)
    private void ssoptimizer$anchorValueAlignment(final String iconSprite,
                                                  final float width,
                                                  final float height,
                                                  final String font,
                                                  final boolean fiveDigits,
                                                  final FleetLogisticsPanel.LogisticsValueProvider provider,
                                                  final CallbackInfo ci) {
        if (StarfarerSettings.defaultFont == null || !StarfarerSettings.defaultFont.equals(font)) {
            return;
        }
        if (fiveDigits) {
            minValueWidth = 0.0f;
            final float rightPadding = Math.max(0.0f, width - height - ICON_GAP_PX - VANILLA_FIVE_DIGIT_WIDTH_PX);
            ((UIComponentAPI) value).getPosition().inRMid(rightPadding);
        } else {
            minValueWidth = VANILLA_FOUR_DIGIT_WIDTH_PX;
        }
    }

}
