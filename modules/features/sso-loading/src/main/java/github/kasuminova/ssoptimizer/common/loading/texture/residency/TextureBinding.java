package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.ParallelRecordFallbackException;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import org.apache.log4j.Logger;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

public final class TextureBinding {
    private static final Logger LOGGER = Logger.getLogger(TextureBinding.class);
    private static final int FILTER_LINEAR = 9729;
    private static final String FONTS_PREFIX = "graphics/fonts/";
    private static final String INSIGNIA_PREFIX = FONTS_PREFIX + "insignia";
    private static final String ORBITRON_PREFIX = FONTS_PREFIX + "orbitron";
    private static final String VICTOR_PREFIX = FONTS_PREFIX + "victor";
    private static final ThreadLocal<String> CURRENT_BOUND_TEXTURE_PATH = ThreadLocal.withInitial(() -> "");
    private static final AtomicLong BIND_STATS_CALLS = new AtomicLong();
    private static final AtomicLong BIND_STATS_REAL = new AtomicLong();
    private static final AtomicLong BIND_STATS_DEDUPED = new AtomicLong();
    private static final AtomicLong BIND_STATS_ATLAS = new AtomicLong();
    private static volatile boolean bindStatsEnabled =
            SsoConfig.getBoolean(SsoConfigSchema.LOG_BIND_STATS);
    private static final int PERIODIC_SAMPLE_MASK = 0x3FFF;
    private static int fastPathPeriodicCounter;
    private static volatile long nextBindStatsLogNanos = 0L;

    static {
        SsoConfig.addChangeListener(cfg ->
                bindStatsEnabled = cfg.getBoolean(SsoConfigSchema.LOG_BIND_STATS));
    }

    private TextureBinding() {
    }

    public static long fastReadyGeneration() {
        return TextureContextTracker.fastContextGeneration();
    }

    public static boolean canUseGetTextureIdFastPath() {
        if (TextureContextTracker.anyContextReloadInProgress()
                || TextureResidency.requiresStrictTracking()
                || !TextureContextTracker.isCurrentContextTokenMatching()) {
            return false;
        }
        if (BridgeSupport.isRecordingSecondarySlice()) {
            return !TextureResidency.hasPendingCompressionUpgrades();
        }
        if (TextureResidency.hasPendingCompressionUpgrades()) {
            return false;
        }
        if (BridgeSupport.isMainRecordingThread()
                && ((++fastPathPeriodicCounter) & PERIODIC_SAMPLE_MASK) == 0) {
            TextureResidency.refreshStrictTrackingMode();
            return false;
        }
        return true;
    }

    public static void bindTexture(final com.fs.graphics.TextureObject texture,
                                   final int target) {
        if (texture == null) {
            return;
        }
        final boolean secondarySlice = BridgeSupport.isRecordingSecondarySlice();
        if (!secondarySlice) {
            BIND_STATS_CALLS.incrementAndGet();
        }
        final ShipWeaponAtlas.Region atlasRegion = texture.getClass() == com.fs.graphics.TextureObject.class
                ? ShipWeaponAtlas.lookup(texture.getTexturePath())
                : null;
        if (atlasRegion != null) {
            bindTextureDeduped(target, atlasRegion.textureId(), !secondarySlice);
            if (!secondarySlice) {
                noteCurrentBoundTexture(texture);
                BIND_STATS_ATLAS.incrementAndGet();
                maybeLogBindStats();
            }
            return;
        }
        if (secondarySlice) {
            final int readyId = resolveReadyTextureIdForSlice(texture);
            bindTextureDeduped(target, readyId, false);
            return;
        }
        if (!TextureResidency.requiresStrictTracking()
                && texture instanceof TextureFastState fast
                && fast.ssoptimizer$getFastReadyContextGen() == fastReadyGeneration()
                && canUseGetTextureIdFastPath()) {
            final int fastId = TextureResidency.readTextureId(texture, -1);
            if (fastId > 0) {
                bindTextureDeduped(target, fastId);
                final String trackedPath = fast.ssoptimizer$getFastTrackedPath();
                CURRENT_BOUND_TEXTURE_PATH.set(trackedPath != null ? trackedPath : "");
                return;
            }
        }
        if (TextureContextTracker.isContextReloadInProgress(texture)) {
            bindTextureDeduped(target, Math.max(TextureResidency.readTextureId(texture, -1), 0));
            noteCurrentBoundTexture(texture);
            maybeLogBindStats();
            return;
        }

        final long now = System.nanoTime();
        TextureResidency.ensureTextureReady(texture, target, now, false);

        final int textureId = TextureResidency.readTextureId(texture, -1);
        bindTextureDeduped(target, Math.max(textureId, 0));
        noteCurrentBoundTexture(texture);
        maybeLogBindStats();
        TextureResidency.maybeSweepIdleTextures(texture, now);
        TextureResidency.drainCompressionUpgrades(target, Math.max(textureId, 0), now);
        TextureResidency.maybeEmitTextureDiagnostics(now);
    }

    // 渲染分离下 glGetInteger 会 drain 全管线，必须直接录制 bind。
    private static void bindTextureDeduped(final int target, final int textureId) {
        bindTextureDeduped(target, textureId, true);
    }

    private static void bindTextureDeduped(final int target, final int textureId, final boolean countStats) {
        if (RenderThreadMode.isEnabled()) {
            GL11.glBindTexture(target, textureId);
            if (countStats) {
                BIND_STATS_REAL.incrementAndGet();
            }
            return;
        }
        final GlBackend backend = GlBackend.lwjgl3();
        if (target == org.lwjgl.opengl.GL11.GL_TEXTURE_2D
                && backend.getInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D) == textureId) {
            if (countStats) {
                BIND_STATS_DEDUPED.incrementAndGet();
            }
            return;
        }
        backend.bindTexture(target, textureId);
        if (countStats) {
            BIND_STATS_REAL.incrementAndGet();
        }
    }

    static boolean isCurrentBoundVictorPixelFontTexture() {
        return isVictorPixelFontTexture(CURRENT_BOUND_TEXTURE_PATH.get());
    }

    static boolean isCurrentBoundManagedFontTexture() {
        return isManagedFontTexture(CURRENT_BOUND_TEXTURE_PATH.get());
    }

    // 裸 UV 调用方必须获得独立纹理 id，图集 id 只允许由 Sprite 渲染路径解析。
    public static int getTextureId(final com.fs.graphics.TextureObject texture,
                                   final int target,
                                   final int currentTextureId) {
        if (texture == null) {
            return currentTextureId;
        }
        if (BridgeSupport.isRecordingSecondarySlice()) {
            return resolveReadyTextureIdForSlice(texture, currentTextureId);
        }
        if (TextureContextTracker.isContextReloadInProgress(texture)) {
            return currentTextureId;
        }

        final long now = System.nanoTime();
        final long invalidationEpochBefore = TextureResidency.fastReadyInvalidationEpoch();
        final int ensuredTextureId = TextureResidency.ensureTextureReady(texture, target, now, true);
        TextureResidency.noteTextureIdExternalized(texture, now);
        TextureResidency.maybeSweepIdleTextures(texture, now);
        final int result = ensuredTextureId >= 0 ? ensuredTextureId : currentTextureId;
        if (TextureResidency.hasPendingCompressionUpgrades() && TextureContextTracker.hasCurrentOpenGlContext()) {
            TextureResidency.drainCompressionUpgrades(target, Math.max(result, 0), now, true);
        }
        TextureResidency.maybeEmitTextureDiagnostics(now);
        TextureResidency.refreshStrictTrackingMode();
        final long contextGen = TextureContextTracker.fastContextGeneration();
        if (result > 0
                && contextGen > 0L
                && !TextureResidency.requiresStrictTracking()
                && !TextureContextTracker.anyContextReloadInProgress()
                && !TextureResidency.isPendingOrUpgrading(texture)
                && TextureResidency.fastReadyInvalidationEpoch() == invalidationEpochBefore
                && texture instanceof TextureFastState fast) {
            fast.ssoptimizer$setFastReadyContextGen(contextGen);
            if (fast.ssoptimizer$getFastTrackedPath() == null) {
                fast.ssoptimizer$setFastTrackedPath(resolveTrackedResourcePath(texture));
            }
        }
        return result;
    }

    private static void maybeLogBindStats() {
        final boolean statsEnabled = bindStatsEnabled;
        if (!statsEnabled && !LOGGER.isDebugEnabled()) {
            return;
        }
        final long now = System.nanoTime();
        if (now < nextBindStatsLogNanos) {
            return;
        }
        nextBindStatsLogNanos = now + 10_000_000_000L;
        final String summary = "[SSOptimizer] texture binds: calls=" + BIND_STATS_CALLS.get()
                + " real=" + BIND_STATS_REAL.get()
                + " deduped=" + BIND_STATS_DEDUPED.get()
                + " atlas=" + BIND_STATS_ATLAS.get();
        if (statsEnabled) {
            LOGGER.info(summary);
        } else {
            LOGGER.debug(summary);
        }
    }

    public static int minFilterForResourcePath(final String resourcePath) {
        return FILTER_LINEAR;
    }

    public static int magFilterForResourcePath(final String resourcePath) {
        return FILTER_LINEAR;
    }

    static boolean isVictorPixelFontTexture(final String resourcePath) {
        return false;
    }

    static boolean isManagedVictorFontTexture(final String resourcePath) {
        final String normalized = TextureResourceLoader.normalizeResourcePath(resourcePath);
        return (normalized.startsWith(VICTOR_PREFIX)
                || normalized.startsWith("ssoptimizer/runtimefonts/" + VICTOR_PREFIX))
                && normalized.toLowerCase(Locale.ROOT).endsWith(".png");
    }

    static boolean isManagedFontTexture(final String resourcePath) {
        return isManagedVictorFontTexture(resourcePath) || isSharpenedUiFontTexture(resourcePath);
    }

    private static void noteCurrentBoundTexture(final com.fs.graphics.TextureObject texture) {
        CURRENT_BOUND_TEXTURE_PATH.set(resolveTrackedResourcePath(texture));
    }

    private static String resolveTrackedResourcePath(final com.fs.graphics.TextureObject texture) {
        if (texture == null) {
            return "";
        }

        final String managedPath = TextureResidency.managedResourcePath(texture);
        if (managedPath != null && !managedPath.isBlank()) {
            return managedPath;
        }

        final String contextPath = TextureContextTracker.trackedResourcePath(texture);
        return contextPath == null ? "" : contextPath;
    }

    static boolean isSharpenedUiFontTexture(final String resourcePath) {
        final String normalized = TextureResourceLoader.normalizeResourcePath(resourcePath).toLowerCase(Locale.ROOT);
        return normalized.endsWith(".png")
                && (normalized.startsWith(INSIGNIA_PREFIX)
                || normalized.startsWith(ORBITRON_PREFIX)
                || normalized.startsWith("ssoptimizer/runtimefonts/graphics/fonts/insignia")
                || normalized.startsWith("ssoptimizer/runtimefonts/graphics/fonts/orbitron"));
    }

    public static boolean isFontAtlasWithoutMipmaps(final String resourcePath) {
        return isManagedVictorFontTexture(resourcePath) || isSharpenedUiFontTexture(resourcePath);
    }

    private static int resolveReadyTextureIdForSlice(final com.fs.graphics.TextureObject texture) {
        return resolveReadyTextureIdForSlice(texture, TextureResidency.readTextureId(texture, -1));
    }

    /** 并行切片内严禁触发延迟上传、驱逐或热压缩升级，只读验证纹理已就绪，否则中止切片退回主线程。 */
    private static int resolveReadyTextureIdForSlice(final com.fs.graphics.TextureObject texture,
                                                     final int currentTextureId) {
        if (currentTextureId <= 0
                || TextureContextTracker.anyContextReloadInProgress()
                || !TextureContextTracker.isCurrentContextTokenMatching()) {
            throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
        }
        final long contextGen = TextureContextTracker.fastContextGeneration();
        if (texture instanceof TextureFastState fast
                && fast.ssoptimizer$getFastReadyContextGen() == contextGen
                && !TextureResidency.requiresStrictTracking()
                && !TextureResidency.hasPendingCompressionUpgrades()) {
            return currentTextureId;
        }
        if (TextureResidency.isPendingOrUpgrading(texture)
                || TextureContextTracker.requiresContextReload(texture, contextGen)) {
            throw ParallelRecordFallbackException.TEXTURE_NOT_READY;
        }
        return currentTextureId;
    }

    static void clearCurrentBoundTexture() {
        CURRENT_BOUND_TEXTURE_PATH.remove();
    }
}
