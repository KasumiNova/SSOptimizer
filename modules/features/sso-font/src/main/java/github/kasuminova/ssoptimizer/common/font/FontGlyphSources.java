package github.kasuminova.ssoptimizer.common.font;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapGlyph;
import com.fs.graphics.font.FontGlyph;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.font.atlas.DynamicGlyphAtlas;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphProvider;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FontGlyphSources {

    private static final Logger LOGGER = Logger.getLogger(FontGlyphSources.class);

    private static final Map<String, GlyphProvider> CACHE = new ConcurrentHashMap<>();

    private static final Set<String> TTF_FALLBACK_PATHS = ConcurrentHashMap.newKeySet();

    private static final Object ATLAS_LOCK = new Object();

    private static final AtomicBoolean NATIVE_UNAVAILABLE_WARNED = new AtomicBoolean(false);
    private static final AtomicBoolean LISTENER_REGISTERED       = new AtomicBoolean(false);

    private static volatile @Nullable DynamicGlyphAtlas sharedLinearAtlas;
    private static volatile @Nullable DynamicGlyphAtlas sharedNearestAtlas;

    private static volatile @Nullable SsoConfigData previewConfigOverride;
    private static volatile FontRenderProfile       activeProfile = FontRenderProfile.current();

    private static volatile boolean lastTtfEnabled = OriginalGameFontOverrides.isEnabled();
    private static volatile int     sourceRevision;

    private FontGlyphSources() {
    }

    public static void registerConfigListener() {
        if (LISTENER_REGISTERED.get()) {
            return;
        }
        if (LISTENER_REGISTERED.compareAndSet(false, true)) {
            activeProfile = FontRenderProfile.current();
            lastTtfEnabled = OriginalGameFontOverrides.isEnabled();
            SsoConfig.addChangeListener(FontGlyphSources::onConfigChanged);
        }
    }

    public static void applyPreviewConfig(final @Nullable SsoConfigData draftConfig) {
        if (draftConfig == null) {
            clearPreviewConfig();
            return;
        }
        previewConfigOverride = draftConfig;
        final FontRenderProfile next = FontRenderProfile.from(draftConfig);
        if (next.equals(activeProfile)) {
            return;
        }
        activeProfile = next;
        reloadAllProviders(next);
    }

    public static void clearPreviewConfig() {
        if (previewConfigOverride == null) {
            return;
        }
        previewConfigOverride = null;
        final FontRenderProfile persisted = FontRenderProfile.current();
        if (persisted.equals(activeProfile)) {
            return;
        }
        activeProfile = persisted;
        reloadAllProviders(persisted);
    }

    private static void onConfigChanged(final SsoConfigData nextConfig) {
        previewConfigOverride = null;
        final boolean nextTtfEnabled = nextConfig.getBoolean(SsoConfigSchema.FONT_TTF_ENABLE);
        final boolean ttfToggled = nextTtfEnabled != lastTtfEnabled;
        lastTtfEnabled = nextTtfEnabled;
        final FontRenderProfile next = FontRenderProfile.from(nextConfig);
        if (next.equals(activeProfile)) {
            if (ttfToggled) {
                sourceRevision++;
            }
            return;
        }
        activeProfile = next;
        reloadAllProviders(next);
    }

    static void reloadAllProviders(final FontRenderProfile next) {
        int reloaded = 0;
        for (final GlyphProvider provider : CACHE.values()) {
            if (provider instanceof TtfGlyphProvider ttf) {
                try {
                    ttf.reload(next);
                    reloaded++;
                } catch (RuntimeException e) {
                    LOGGER.warn("[SSOptimizer] 字体配置热重载失败: " + ttf.fontFileName(), e);
                }
            }
        }
        final DynamicGlyphAtlas linear = sharedLinearAtlas;
        if (linear != null) {
            linear.clearAll();
        }
        final DynamicGlyphAtlas nearest = sharedNearestAtlas;
        if (nearest != null) {
            nearest.clearAll();
        }
        sourceRevision++;
        LOGGER.info("[SSOptimizer] 字体渲染配置已热更新，重建 " + reloaded + " 个字体实例"
                + " (globalChain=" + next.globalChain().size()
                + ", cjkScale=" + next.cjkSizeScale()
                + ", verticalOffset=" + next.verticalOffsetPx()
                + ", hinting=" + next.hinting()
                + ", preview=" + (previewConfigOverride != null) + ")");
    }

    public static int sourceRevision() {
        return sourceRevision;
    }

    public static GlyphProvider resolve(final BitmapFont font) {
        return resolve(font, false);
    }

    public static GlyphProvider resolve(final BitmapFont font, final boolean floatingText) {
        // 渲染线程不能在自己的队列上等待纹理分配。
        if (!OriginalGameFontOverrides.isEnabled() || GlDispatch.isRenderThread()) {
            return new BitmapFontGlyphProvider(font);
        }
        registerConfigListener();
        final GlyphProvider provider = providerFor(font);
        if (provider instanceof TtfGlyphProvider ttf) {
            if (previewConfigOverride == null) {
                ttf.startWarmup();
            }
            if (floatingText && GlDispatch.isMainRecordingThread()) {
                return ttf.floatingTextGlyphs();
            }
        }
        return provider;
    }

    public static @Nullable TtfGlyphProvider resolveTtfProvider(final @Nullable BitmapFont font) {
        if (font == null || !OriginalGameFontOverrides.isEnabled() || GlDispatch.isRenderThread()) {
            return null;
        }
        registerConfigListener();
        return providerFor(font) instanceof TtfGlyphProvider ttf ? ttf : null;
    }

    public static boolean isTtfFallbackPath(final @Nullable String normalizedPath) {
        return normalizedPath != null && TTF_FALLBACK_PATHS.contains(normalizedPath);
    }

    public static boolean isTtfManaged(final @Nullable BitmapFont font) {
        if (font == null || !OriginalGameFontOverrides.isEnabled() || GlDispatch.isRenderThread()) {
            return false;
        }
        registerConfigListener();
        return providerFor(font) instanceof TtfGlyphProvider;
    }

    public static @Nullable BitmapGlyph layoutGlyph(final @Nullable BitmapFont font, final int codePoint) {
        final TtfGlyphProvider ttf = resolveTtfProvider(font);
        return ttf != null ? ttf.layoutGlyph(codePoint) : null;
    }

    public static @Nullable FontGlyph layoutKerning(final @Nullable BitmapFont font, final int prevCodePoint, final int codePoint) {
        final TtfGlyphProvider ttf = resolveTtfProvider(font);
        return ttf != null ? ttf.layoutKerning(prevCodePoint, codePoint) : null;
    }

    public static @Nullable BitmapGlyph missingGlyphMetrics(final @Nullable BitmapFont font, final int codePoint) {
        return layoutGlyph(font, codePoint);
    }

    private static GlyphProvider providerFor(final BitmapFont font) {
        final int revision = sourceRevision;
        if (font instanceof CachedBitmapFontSource cached
                && cached.ssoptimizer$cachedSourceRevision() == revision) {
            final GlyphProvider hit = cached.ssoptimizer$cachedGlyphProvider();
            if (hit != null) {
                return hit;
            }
        }
        final String path = OriginalGameFontOverrides.normalize(font.getFontPath());
        final GlyphProvider resolved = path.isEmpty()
                ? new BitmapFontGlyphProvider(font)
                : CACHE.computeIfAbsent(path, key -> createProvider(font, key));
        if (font instanceof CachedBitmapFontSource cached) {
            cached.ssoptimizer$cacheGlyphProvider(resolved, revision);
        }
        return resolved;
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
            final TtfGlyphProvider provider = new TtfGlyphProvider(
                    font,
                    spec,
                    OriginalGameFontOverrides.currentFontDir(),
                    FontGlyphSources::sharedAtlasFor,
                    activeProfile);
            LOGGER.debug("[SSOptimizer] TTF 动态图集字形源就绪: " + path + " fontFile=" + provider.fontFileName());
            TTF_FALLBACK_PATHS.remove(path);
            return provider;
        } catch (RuntimeException e) {
            TTF_FALLBACK_PATHS.add(path);
            LOGGER.warn("[SSOptimizer] TTF 字形源创建失败，回退位图字形源: " + path, e);
            return new BitmapFontGlyphProvider(font);
        }
    }

    private static DynamicGlyphAtlas sharedAtlasFor(final boolean nearest) {
        final DynamicGlyphAtlas existing = nearest ? sharedNearestAtlas : sharedLinearAtlas;
        if (existing != null) {
            return existing;
        }
        synchronized (ATLAS_LOCK) {
            final DynamicGlyphAtlas recheck = nearest ? sharedNearestAtlas : sharedLinearAtlas;
            if (recheck != null) {
                return recheck;
            }
            final DynamicGlyphAtlas created = new DynamicGlyphAtlas();
            created.setNearestFilter(nearest);
            GlDispatch.registerContextRecreatedListener(created::onContextRecreated);
            if (nearest) {
                sharedNearestAtlas = created;
            } else {
                sharedLinearAtlas = created;
            }
            return created;
        }
    }

    static void resetForTests() {
        CACHE.clear();
        TTF_FALLBACK_PATHS.clear();
        NATIVE_UNAVAILABLE_WARNED.set(false);
        OriginalGameFontOverrides.syncEnabledFromConfig();
        lastTtfEnabled = OriginalGameFontOverrides.isEnabled();
        previewConfigOverride = null;
        activeProfile = FontRenderProfile.current();
        synchronized (ATLAS_LOCK) {
            sharedLinearAtlas = null;
            sharedNearestAtlas = null;
        }
        sourceRevision++;
    }

}
