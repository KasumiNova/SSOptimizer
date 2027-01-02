package github.kasuminova.ssoptimizer.common.combat;

import com.fs.graphics.font.BitmapFont;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import org.jspecify.annotations.Nullable;

public final class LabelFastLayoutState {

    public boolean wrapValid;

    public @Nullable String        wrapInputText;
    public @Nullable String        wrapRenderText;
    public @Nullable BitmapFont    wrapFont;
    public @Nullable SsoConfigData wrapConfig;

    public int wrapFontSizeBits;
    public int wrapWidthBits;
    public int wrapHeightBits;
    public int wrapFlags;

    public boolean autoSizeValid;

    public @Nullable String        autoSizeText;
    public @Nullable BitmapFont    autoSizeFont;
    public @Nullable SsoConfigData autoSizeConfig;

    public int   autoSizeFontSizeBits;
    public float autoSizeWidth;
    public float autoSizeHeight;
    public int   autoSizeWidthBits;
    public int   autoSizeHeightBits;

}
