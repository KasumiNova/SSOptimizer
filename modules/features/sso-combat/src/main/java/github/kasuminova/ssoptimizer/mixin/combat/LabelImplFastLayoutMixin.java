package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.PositionImpl;
import github.kasuminova.ssoptimizer.common.combat.LabelFastLayoutState;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LabelImpl.class, remap = false)
public abstract class LabelImplFastLayoutMixin {

    @Shadow
    private BitmapFontRenderer fontRenderer;

    @Shadow
    private PositionImpl position;

    @Shadow
    public abstract PositionImpl setSize(float width, float height);

    @Unique
    private @Nullable LabelFastLayoutState ssoptimizer$layoutState;

    @Unique
    private LabelFastLayoutState ssoptimizer$ensureLayoutState() {
        LabelFastLayoutState state = this.ssoptimizer$layoutState;
        if (state == null) {
            state = new LabelFastLayoutState();
            this.ssoptimizer$layoutState = state;
        }
        return state;
    }

    @Inject(method = "setText(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipUnchangedSetText(final @Nullable String text, final CallbackInfo ci) {
        final BitmapFontRenderer renderer = this.fontRenderer;
        final PositionImpl pos = this.position;
        final LabelFastLayoutState state = this.ssoptimizer$layoutState;
        if (renderer == null || pos == null || state == null || !state.wrapValid) {
            return;
        }
        final String normalized = text == null ? "" : text;
        final BitmapFont font = renderer.getFont();
        final int fontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        final int widthBits = Float.floatToRawIntBits(pos.getWidth());
        final int heightBits = Float.floatToRawIntBits(pos.getHeight());
        final int wrapFlags = ssoptimizer$wrapFlags(renderer);
        final SsoConfigData config = SsoConfig.current();
        if (state.wrapFont == font
                && state.wrapFontSizeBits == fontSizeBits
                && state.wrapWidthBits == widthBits
                && state.wrapHeightBits == heightBits
                && state.wrapFlags == wrapFlags
                && state.wrapConfig == config
                && normalized.equals(state.wrapInputText)
                && normalized.equals(renderer.getText())
                && renderer.getRenderText() == state.wrapRenderText) {
            ci.cancel();
        }
    }

    @Inject(method = "setText(Ljava/lang/String;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$recordWrapInputs(final @Nullable String text, final CallbackInfo ci) {
        final BitmapFontRenderer renderer = this.fontRenderer;
        final PositionImpl pos = this.position;
        if (renderer == null || pos == null) {
            final LabelFastLayoutState state = this.ssoptimizer$layoutState;
            if (state != null) {
                state.wrapValid = false;
            }
            return;
        }
        final LabelFastLayoutState state = ssoptimizer$ensureLayoutState();
        state.wrapValid = true;
        state.wrapInputText = renderer.getText();
        state.wrapRenderText = renderer.getRenderText();
        state.wrapFont = renderer.getFont();
        state.wrapFontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        state.wrapWidthBits = Float.floatToRawIntBits(pos.getWidth());
        state.wrapHeightBits = Float.floatToRawIntBits(pos.getHeight());
        state.wrapFlags = ssoptimizer$wrapFlags(renderer);
        state.wrapConfig = SsoConfig.current();
    }

    @Inject(method = "autoSize()Lcom/fs/starfarer/ui/PositionImpl;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$fastAutoSize(final CallbackInfoReturnable<PositionImpl> cir) {
        final BitmapFontRenderer renderer = this.fontRenderer;
        final PositionImpl pos = this.position;
        if (renderer == null || pos == null) {
            return;
        }
        final String currentText = renderer.getText();
        if (currentText == null) {
            return;
        }
        final BitmapFont font = renderer.getFont();
        final int fontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        final SsoConfigData config = SsoConfig.current();
        final LabelFastLayoutState state = ssoptimizer$ensureLayoutState();
        final float targetWidth;
        final float targetHeight;
        final int targetWidthBits;
        final int targetHeightBits;
        if (state.autoSizeValid
                && state.autoSizeFont == font
                && state.autoSizeFontSizeBits == fontSizeBits
                && state.autoSizeConfig == config
                && currentText.equals(state.autoSizeText)) {
            targetWidth = state.autoSizeWidth;
            targetHeight = state.autoSizeHeight;
            targetWidthBits = state.autoSizeWidthBits;
            targetHeightBits = state.autoSizeHeightBits;
        } else {
            targetWidth = renderer.getTextWidth(currentText);
            targetHeight = renderer.getTextHeight(currentText);
            targetWidthBits = Float.floatToRawIntBits(targetWidth);
            targetHeightBits = Float.floatToRawIntBits(targetHeight);
            state.autoSizeValid = true;
            state.autoSizeText = currentText;
            state.autoSizeFont = font;
            state.autoSizeFontSizeBits = fontSizeBits;
            state.autoSizeConfig = config;
            state.autoSizeWidth = targetWidth;
            state.autoSizeHeight = targetHeight;
            state.autoSizeWidthBits = targetWidthBits;
            state.autoSizeHeightBits = targetHeightBits;
        }
        if (Float.floatToRawIntBits(pos.getWidth()) == targetWidthBits
                && Float.floatToRawIntBits(pos.getHeight()) == targetHeightBits) {
            cir.setReturnValue(pos);
            return;
        }
        cir.setReturnValue(this.setSize(targetWidth, targetHeight));
    }

    @Unique
    private static int ssoptimizer$wrapFlags(final BitmapFontRenderer renderer) {
        return (renderer.isWrapEnabled() ? 1 : 0)
                | (renderer.isTruncateEnabled() ? 2 : 0)
                | (renderer.isUseEllipsis() ? 4 : 0)
                | (BitmapFontRenderer.globalCjkMode ? 8 : 0);
    }

}
