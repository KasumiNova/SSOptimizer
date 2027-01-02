package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFontManager;
import github.kasuminova.ssoptimizer.common.font.BitmapFontLineScanner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(value = BitmapFontManager.class, remap = false)
public abstract class BitmapFontManagerMixin {

    /**
     * @author SSOptimizer
     * @reason 使用无正则单遍扫描替代 replaceAll 与 split，减少字体加载期间的临时对象分配
     */
    @Overwrite(remap = false)
    private static void tokenizeLine(final String line) {
        BitmapFontLineScanner.tokenizeLine(line);
    }

    /**
     * @author SSOptimizer
     * @reason 直接在原始行区间解析十进制整数，避免 split("=") 分配
     */
    @Overwrite(remap = false)
    private static int nextTokenInt() {
        return BitmapFontLineScanner.nextTokenInt();
    }

    /**
     * @author SSOptimizer
     * @reason 直接切片并按需去除双引号，避免 split("=") 与正则替换
     */
    @Overwrite(remap = false)
    private static String nextTokenString(final boolean stripQuotes) {
        return BitmapFontLineScanner.nextTokenString(stripQuotes);
    }

}
