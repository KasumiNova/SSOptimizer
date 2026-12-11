package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import github.kasuminova.ssoptimizer.bridge.opengl.GlDispatch;
import github.kasuminova.ssoptimizer.common.font.atlas.DynamicGlyphAtlas;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import github.kasuminova.ssoptimizer.common.render.runtime.RenderThreadMode;
import org.apache.log4j.Logger;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FontGlyphSources {
    private static final Logger LOGGER = Logger.getLogger(FontGlyphSources.class);

    private static final Map<String, GlyphProvider> CACHE                    = new ConcurrentHashMap<>();
    private static final Object                     ATLAS_LOCK               = new Object();
    private static final AtomicBoolean              NATIVE_UNAVAILABLE_WARNED = new AtomicBoolean(false);

    private static volatile DynamicGlyphAtlas sharedAtlas;

    private FontGlyphSources() {
    }

    public static GlyphProvider resolve(final BitmapFont font) {
        return resolve(font, false);
    }

    public static GlyphProvider resolve(final BitmapFont font, final boolean floatingText) {
        // 渲染线程不能在自己的队列上等待纹理分配。
        if (!OriginalGameFontOverrides.isEnabled() || GlDispatch.isRenderThread()) {
            return new BitmapFontGlyphProvider(font);
        }
        final GlyphProvider provider = providerFor(font);
        if (provider instanceof TtfGlyphProvider ttf) {
            if (RenderThreadMode.isEnabled()) {
                ttf.startWarmup();
                if (floatingText && GlDispatch.isMainRecordingThread()) return ttf.floatingTextGlyphs();
            } else {
                sharedAtlas().beginDirectDraw();
            }
        }
        return provider;
    }

    public static BitmapGlyph missingGlyphMetrics(final BitmapFont font, final int codePoint) {
        if (!OriginalGameFontOverrides.isEnabled() || GlDispatch.isRenderThread()) return null;
        return providerFor(font) instanceof TtfGlyphProvider ttf ? ttf.missingGlyphMetrics(codePoint) : null;
    }

    private static GlyphProvider providerFor(final BitmapFont font) {
        final String path = OriginalGameFontOverrides.normalize(font.getFontPath());
        if (path.isEmpty()) return new BitmapFontGlyphProvider(font);
        return CACHE.computeIfAbsent(path, key -> createProvider(font, key));
    }

    private static GlyphProvider createProvider(final BitmapFont font, final String path) {
        final OriginalGameFontOverrides.FontOverrideSpec spec = OriginalGameFontOverrides.specForPath(path);
        if (spec == null) {
            return new BitmapFontGlyphProvider(font);
        }
        if (!NativeFontRasterizer.isAvailable()) {
            if (NATIVE_UNAVAILABLE_WARNED.compareAndSet(false, true)) {
                LOGGER.warn("[SSOptimizer] native 字体栅格化不可用，所有字体回退位图字形源（首个: " + path + "）");
            } else {
                LOGGER.debug("[SSOptimizer] native 字体栅格化不可用，使用位图字形源: " + path);
            }
            return new BitmapFontGlyphProvider(font);
        }
        try {
            final TtfGlyphProvider provider =
                    new TtfGlyphProvider(font, spec, OriginalGameFontOverrides.currentFontDir(), FontGlyphSources::sharedAtlas);
            LOGGER.debug("[SSOptimizer] TTF 动态图集字形源就绪: " + path + " fontFile=" + provider.fontFileName());
            return provider;
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] TTF 字形源创建失败，回退位图字形源: " + path, e);
            return new BitmapFontGlyphProvider(font);
        }
    }

    private static DynamicGlyphAtlas sharedAtlas() {
        DynamicGlyphAtlas atlas = sharedAtlas;
        if (atlas != null) {
            return atlas;
        }
        synchronized (ATLAS_LOCK) {
            if (sharedAtlas == null) {
                final DynamicGlyphAtlas created = new DynamicGlyphAtlas();
                if (RenderThreadMode.isEnabled()) GlDispatch.registerContextRecreatedListener(created::onContextRecreated);
                sharedAtlas = created;
            }
            return sharedAtlas;
        }
    }

    static void resetForTests() {
        CACHE.clear();
        NATIVE_UNAVAILABLE_WARNED.set(false);
        synchronized (ATLAS_LOCK) {
            sharedAtlas = null;
        }
    }
}
