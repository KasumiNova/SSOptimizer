package github.kasuminova.ssoptimizer.common.combat;

import com.fs.graphics.font.BitmapFont;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;

public final class LabelFastLayoutState {

    public boolean       wrapValid;
    public String        wrapInputText;
    public String        wrapRenderText;
    public BitmapFont    wrapFont;
    public int           wrapFontSizeBits;
    public int           wrapWidthBits;
    public int           wrapHeightBits;
    public int           wrapFlags;
    public SsoConfigData wrapConfig;

    public boolean       autoSizeValid;
    public String        autoSizeText;
    public BitmapFont    autoSizeFont;
    public int           autoSizeFontSizeBits;
    public SsoConfigData autoSizeConfig;
    public float         autoSizeWidth;
    public float         autoSizeHeight;
    public int           autoSizeWidthBits;
    public int           autoSizeHeightBits;

}
