package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.PositionImpl;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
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
    private boolean ssoptimizer$wrapValid;
    @Unique
    private String ssoptimizer$wrapInputText;
    @Unique
    private String ssoptimizer$wrapRenderText;
    @Unique
    private BitmapFont ssoptimizer$wrapFont;
    @Unique
    private int ssoptimizer$wrapFontSizeBits;
    @Unique
    private int ssoptimizer$wrapWidthBits;
    @Unique
    private int ssoptimizer$wrapHeightBits;
    @Unique
    private int ssoptimizer$wrapFlags;
    @Unique
    private SsoConfigData ssoptimizer$wrapConfig;

    @Unique
    private boolean ssoptimizer$autoSizeValid;
    @Unique
    private String ssoptimizer$autoSizeText;
    @Unique
    private BitmapFont ssoptimizer$autoSizeFont;
    @Unique
    private int ssoptimizer$autoSizeFontSizeBits;
    @Unique
    private SsoConfigData ssoptimizer$autoSizeConfig;
    @Unique
    private float ssoptimizer$autoSizeWidth;
    @Unique
    private float ssoptimizer$autoSizeHeight;
    @Unique
    private int ssoptimizer$autoSizeWidthBits;
    @Unique
    private int ssoptimizer$autoSizeHeightBits;

    @Inject(method = "setText(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipUnchangedSetText(final String text, final CallbackInfo ci) {
        final BitmapFontRenderer renderer = this.fontRenderer;
        final PositionImpl pos = this.position;
        if (renderer == null || pos == null || !this.ssoptimizer$wrapValid) {
            return;
        }
        final String normalized = text == null ? "" : text;
        final BitmapFont font = renderer.getFont();
        final int fontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        final int widthBits = Float.floatToRawIntBits(pos.getWidth());
        final int heightBits = Float.floatToRawIntBits(pos.getHeight());
        final int wrapFlags = ssoptimizer$wrapFlags(renderer);
        final SsoConfigData config = SsoConfig.current();
        if (this.ssoptimizer$wrapFont == font
                && this.ssoptimizer$wrapFontSizeBits == fontSizeBits
                && this.ssoptimizer$wrapWidthBits == widthBits
                && this.ssoptimizer$wrapHeightBits == heightBits
                && this.ssoptimizer$wrapFlags == wrapFlags
                && this.ssoptimizer$wrapConfig == config
                && normalized.equals(this.ssoptimizer$wrapInputText)
                && normalized.equals(renderer.getText())
                && renderer.getRenderText() == this.ssoptimizer$wrapRenderText) {
            ci.cancel();
        }
    }

    @Inject(method = "setText(Ljava/lang/String;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$recordWrapInputs(final String text, final CallbackInfo ci) {
        final BitmapFontRenderer renderer = this.fontRenderer;
        final PositionImpl pos = this.position;
        if (renderer == null || pos == null) {
            this.ssoptimizer$wrapValid = false;
            return;
        }
        this.ssoptimizer$wrapValid = true;
        this.ssoptimizer$wrapInputText = renderer.getText();
        this.ssoptimizer$wrapRenderText = renderer.getRenderText();
        this.ssoptimizer$wrapFont = renderer.getFont();
        this.ssoptimizer$wrapFontSizeBits = Float.floatToRawIntBits(renderer.getFontSize());
        this.ssoptimizer$wrapWidthBits = Float.floatToRawIntBits(pos.getWidth());
        this.ssoptimizer$wrapHeightBits = Float.floatToRawIntBits(pos.getHeight());
        this.ssoptimizer$wrapFlags = ssoptimizer$wrapFlags(renderer);
        this.ssoptimizer$wrapConfig = SsoConfig.current();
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
        final float targetWidth;
        final float targetHeight;
        final int targetWidthBits;
        final int targetHeightBits;
        if (this.ssoptimizer$autoSizeValid
                && this.ssoptimizer$autoSizeFont == font
                && this.ssoptimizer$autoSizeFontSizeBits == fontSizeBits
                && this.ssoptimizer$autoSizeConfig == config
                && currentText.equals(this.ssoptimizer$autoSizeText)) {
            targetWidth = this.ssoptimizer$autoSizeWidth;
            targetHeight = this.ssoptimizer$autoSizeHeight;
            targetWidthBits = this.ssoptimizer$autoSizeWidthBits;
            targetHeightBits = this.ssoptimizer$autoSizeHeightBits;
        } else {
            targetWidth = renderer.getTextWidth(currentText);
            targetHeight = renderer.getTextHeight(currentText);
            targetWidthBits = Float.floatToRawIntBits(targetWidth);
            targetHeightBits = Float.floatToRawIntBits(targetHeight);
            this.ssoptimizer$autoSizeValid = true;
            this.ssoptimizer$autoSizeText = currentText;
            this.ssoptimizer$autoSizeFont = font;
            this.ssoptimizer$autoSizeFontSizeBits = fontSizeBits;
            this.ssoptimizer$autoSizeConfig = config;
            this.ssoptimizer$autoSizeWidth = targetWidth;
            this.ssoptimizer$autoSizeHeight = targetHeight;
            this.ssoptimizer$autoSizeWidthBits = targetWidthBits;
            this.ssoptimizer$autoSizeHeightBits = targetHeightBits;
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
