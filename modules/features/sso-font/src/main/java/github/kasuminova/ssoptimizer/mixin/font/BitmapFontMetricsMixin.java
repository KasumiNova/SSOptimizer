package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import com.fs.graphics.font.FontGlyph;
import github.kasuminova.ssoptimizer.common.font.FontGlyphSources;
import github.kasuminova.ssoptimizer.common.font.TtfGlyphProvider;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameClassNames.BITMAP_FONT_RENDERER_DOTTED, remap = false)
public abstract class BitmapFontMetricsMixin {

    @Shadow(remap = false)
    private @Nullable BitmapFont font;

    @Redirect(
            method = {
                    "getTextWidth(Ljava/lang/String;)F",
                    "getClosestCharIndex(II)I",
                    "getCharPosition(I)Lorg/lwjgl/util/vector/Vector2f;",
                    "getCharWidth(I)F",
                    "getCharHeight(I)F",
                    "drawTextWrapped(FF)V",
                    "drawTextWrappedCjk(FF)V"
            },
            at = @At(value = "INVOKE", target = "Lcom/fs/graphics/font/BitmapFont;getGlyph(I)Lcom/fs/graphics/font/BitmapGlyph;"),
            remap = false
    )
    private @Nullable BitmapGlyph ssoptimizer$resolveLayoutGlyph(final BitmapFont source, final int codePoint) {
        final TtfGlyphProvider ttf = FontGlyphSources.resolveTtfProvider(source);
        if (ttf != null) {
            return ttf.layoutGlyph(codePoint);
        }
        return source.getGlyph(codePoint);
    }

    @Redirect(
            method = {
                    "getTextWidth(Ljava/lang/String;)F",
                    "getCharPosition(I)Lorg/lwjgl/util/vector/Vector2f;",
                    "drawTextWrapped(FF)V",
                    "drawTextWrappedCjk(FF)V"
            },
            at = @At(value = "INVOKE", target = "Lcom/fs/graphics/font/BitmapFont;getKerning(II)Lcom/fs/graphics/font/FontGlyph;"),
            remap = false
    )
    private @Nullable FontGlyph ssoptimizer$resolveLayoutKerning(final BitmapFont source,
                                                                 final int prevCodePoint,
                                                                 final int codePoint) {
        final TtfGlyphProvider ttf = FontGlyphSources.resolveTtfProvider(source);
        if (ttf != null) {
            return ttf.layoutKerning(prevCodePoint, codePoint);
        }
        return source.getKerning(prevCodePoint, codePoint);
    }

    @Inject(method = "hasGlyph(I)Z", at = @At("RETURN"), cancellable = true, remap = false)
    private void ssoptimizer$hasDynamicGlyph(final int codePoint, final CallbackInfoReturnable<Boolean> cir) {
        final BitmapFont currentFont = this.font;
        if (!cir.getReturnValueZ() && currentFont != null) {
            final TtfGlyphProvider ttf = FontGlyphSources.resolveTtfProvider(currentFont);
            if (ttf != null) {
                cir.setReturnValue(ttf.layoutGlyph(codePoint) != null);
            }
        }
    }

}
