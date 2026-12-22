package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionScheduler;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.DecodedTextureData;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TextureUploader;
import com.fs.graphics.TextureLoader;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;

public final class LazyTextureManager {
    static {
        TextureCompressionScheduler.setCompletionListener(LazyTextureManager::noteCompressedTextureAvailable);
    }

    private LazyTextureManager() {
    }

    public static void installCompositionReportHookIfConfigured() {
        TextureResidency.installCompositionReportHookIfConfigured();
    }

    public static Path exportTextureCompositionReport(final String outputPath) throws IOException {
        return TextureResidency.exportTextureCompositionReport(outputPath);
    }

    static Path exportTextureCompositionReport(final List<TextureCompositionReport.TextureEntry> entries,
                                               final String outputPath,
                                               final Instant generatedAt) throws IOException {
        return TextureManagementReport.exportTextureCompositionReport(entries, outputPath, generatedAt);
    }

    public static com.fs.graphics.TextureObject loadTexture(final TextureLoader loader,
                                                            final HashMap<String, com.fs.graphics.TextureObject> textureCache,
                                                            final String resourcePath) throws IOException {
        return TextureResourceLoader.loadTexture(loader, textureCache, resourcePath);
    }

    public static void bindTexture(final com.fs.graphics.TextureObject texture,
                                   final int target) {
        TextureBinding.bindTexture(texture, target);
    }

    public static boolean isCurrentBoundVictorPixelFontTexture() {
        return TextureBinding.isCurrentBoundVictorPixelFontTexture();
    }

    public static boolean isCurrentBoundManagedFontTexture() {
        return TextureBinding.isCurrentBoundManagedFontTexture();
    }

    public static int getTextureId(final com.fs.graphics.TextureObject texture,
                                   final int target,
                                   final int currentTextureId) {
        return TextureBinding.getTextureId(texture, target, currentTextureId);
    }

    public static void ensureColorsResolved(final com.fs.graphics.TextureObject texture) {
        TextureResidency.ensureColorsResolved(texture);
    }

    public static void ensureMaterializedForExternalAccess(final com.fs.graphics.TextureObject texture) {
        TextureResidency.ensureMaterializedForExternalAccess(texture);
    }

    public static void markExternallyReplaced(final com.fs.graphics.TextureObject texture) {
        TextureResidency.markExternallyReplaced(texture);
    }

    public static boolean shouldDeferHeader(final String resourcePath,
                                            final TextureResourceLoader.HeaderProbeResult headerResult) {
        if (resourcePath == null || headerResult == null || !isResidencyAvailable()) {
            return false;
        }
        final String effectivePath = TextureResourceLoader.normalizeResourcePath(resourcePath);
        final String path = effectivePath.isEmpty() ? resourcePath : effectivePath;
        final TextureResourceLoader.LazyTextureMetadata metadata = headerResult.metadata();
        return TextureResidencyPolicy.shouldTrackResidency(path, headerResult.sourceByteLength(), metadata.estimatedGpuBytes)
                && TextureResidencyPolicy.shouldDefer(path, headerResult.sourceByteLength(), metadata.estimatedGpuBytes);
    }

    public static long fastReadyContextGeneration() {
        return TextureBinding.fastReadyGeneration();
    }

    public static boolean canUseGetTextureIdFastPath() {
        return TextureBinding.canUseGetTextureIdFastPath();
    }

    static boolean isTextureEvictable(final com.fs.graphics.TextureObject texture) {
        return TextureResidency.isTextureEvictable(texture);
    }

    static void trackResidentTextureForTests(final com.fs.graphics.TextureObject texture,
                                             final String resourcePath) {
        TextureResidency.trackResidentTextureForTests(texture, resourcePath);
    }

    static void trackResidentTextureForTests(final com.fs.graphics.TextureObject texture,
                                             final String resourcePath,
                                             final int managedTextureId) {
        TextureResidency.trackResidentTextureForTests(texture, resourcePath, managedTextureId);
    }

    static int managedTextureCountForTests() {
        return TextureResidency.managedTextureCountForTests();
    }

    static CompressedTextureCache.Key compressedUpgradeKeyForTests(final com.fs.graphics.TextureObject texture) {
        return TextureResidency.compressedUpgradeKeyForTests(texture);
    }

    static String configuredCompositionReportPath() {
        return TextureResidencyPolicy.configuredCompositionReportPath();
    }

    static boolean isEnabled() {
        return TextureResidencyPolicy.isEnabled();
    }

    public static boolean isResidencyAvailable() {
        return TextureResidencyPolicy.isEnabled() && !TextureResourceLoader.isOriginalLazyModeEnabled();
    }

    static boolean shouldDefer(final String resourcePath,
                               final int sourceBytes,
                               final long estimatedGpuBytes) {
        return TextureResidencyPolicy.shouldDefer(resourcePath, sourceBytes, estimatedGpuBytes);
    }

    static boolean minimalStartupEnabled() {
        return TextureResidencyPolicy.minimalStartupEnabled();
    }

    static boolean isMinimalStartupTexture(final String resourcePath,
                                           final long estimatedGpuBytes) {
        return TextureResidencyPolicy.isMinimalStartupTexture(resourcePath, estimatedGpuBytes);
    }

    static boolean shouldTrackResidency(final String resourcePath,
                                        final int sourceBytes,
                                        final long estimatedGpuBytes) {
        return TextureResidencyPolicy.shouldTrackResidency(resourcePath, sourceBytes, estimatedGpuBytes);
    }

    static long idleUnloadMillis() {
        return TextureResidencyPolicy.idleUnloadMillis();
    }

    static long effectiveIdleUnloadMillis(final String resourcePath) {
        return TextureResidencyPolicy.effectiveIdleUnloadMillis(resourcePath);
    }

    static long trackMinimumGpuBytes() {
        return TextureResidencyPolicy.trackMinimumGpuBytes();
    }

    static long compositionReportIntervalMillis() {
        return TextureResidencyPolicy.compositionReportIntervalMillis();
    }

    static long managementLogIntervalMillis() {
        return TextureResidencyPolicy.managementLogIntervalMillis();
    }

    static boolean isPreviewProtectedTexture(final String resourcePath) {
        return TextureResidencyPolicy.isPreviewProtectedTexture(resourcePath);
    }

    public static boolean isOriginalLazyModeEnabled() {
        return TextureResourceLoader.isOriginalLazyModeEnabled();
    }

    static ResolvedDeferredTexture resolveDeferredTextureData(final String resourcePath,
                                                              final String registeredSourceHash) {
        return TextureResourceLoader.resolveDeferredTextureData(resourcePath, registeredSourceHash);
    }

    public static byte[] readRebuildSourceBytes(final String resourcePath) {
        return TextureResourceLoader.readRebuildSourceBytes(resourcePath);
    }

    public static void noteCompressedTextureAvailable(final String resourcePath,
                                               final CompressedTextureCache.Key key) {
        TextureResidency.noteCompressedTextureAvailable(resourcePath, key);
    }

    static int pendingCompressionUpgradeCountForTests() {
        return TextureResidency.pendingCompressionUpgradeCountForTests();
    }

    public static boolean isHotReloadEnabled() {
        return TextureResidencyPolicy.isHotReloadEnabled();
    }

    public static boolean shouldGenerateMipmaps(final String resourcePath,
                                         final int imageWidth,
                                         final int imageHeight) {
        return TextureUploader.shouldGenerateMipmaps(resourcePath, imageWidth, imageHeight);
    }

    static boolean shouldTrackContextBoundTexture(final String resourcePath) {
        return TextureContextTracker.shouldTrackContextBoundTexture(resourcePath);
    }

    static void clearContextTracking() {
        TextureContextTracker.clearContextTracking();
    }

    static void noteTextureLoadedForContext(final com.fs.graphics.TextureObject texture,
                                            final String resourcePath,
                                            final long contextGeneration) {
        TextureContextTracker.noteTextureLoadedForContext(texture, resourcePath, contextGeneration);
    }

    static boolean requiresContextReload(final com.fs.graphics.TextureObject texture,
                                         final long contextGeneration) {
        return TextureContextTracker.requiresContextReload(texture, contextGeneration);
    }

    static long trackedContextGeneration(final com.fs.graphics.TextureObject texture) {
        return TextureContextTracker.trackedContextGeneration(texture);
    }

    static <T> T withContextReloadGuard(final com.fs.graphics.TextureObject texture,
                                        final Supplier<T> action) {
        return TextureContextTracker.withContextReloadGuard(texture, action);
    }

    interface TextureIdAccess {
        int read(com.fs.graphics.TextureObject texture);

        void write(com.fs.graphics.TextureObject texture, int textureId);
    }

    static void installTextureIdAccessForTests(final TextureIdAccess access) {
        TextureResidency.installTextureIdAccessForTests(access);
    }

    static void resetTextureIdAccessForTests() {
        TextureResidency.resetTextureIdAccessForTests();
    }

    static int minFilterForResourcePath(final String resourcePath) {
        return TextureBinding.minFilterForResourcePath(resourcePath);
    }

    static int magFilterForResourcePath(final String resourcePath) {
        return TextureBinding.magFilterForResourcePath(resourcePath);
    }

    static boolean isVictorPixelFontTexture(final String resourcePath) {
        return TextureBinding.isVictorPixelFontTexture(resourcePath);
    }

    static boolean isManagedVictorFontTexture(final String resourcePath) {
        return TextureBinding.isManagedVictorFontTexture(resourcePath);
    }

    static boolean isManagedFontTexture(final String resourcePath) {
        return TextureBinding.isManagedFontTexture(resourcePath);
    }

    static boolean isSharpenedUiFontTexture(final String resourcePath) {
        return TextureBinding.isSharpenedUiFontTexture(resourcePath);
    }

    public static boolean isFontAtlasWithoutMipmaps(final String resourcePath) {
        return TextureBinding.isFontAtlasWithoutMipmaps(resourcePath);
    }

    static String formatManagementSummary(final List<TextureCompositionReport.TextureEntry> entries,
                                          final long recentlyEvictedTextures,
                                          final long totalEvictedTextures) {
        return TextureManagementReport.formatManagementSummary(entries, recentlyEvictedTextures, totalEvictedTextures);
    }

    static long estimateTextureGpuBytes(final String resourcePath,
                                        final int imageWidth,
                                        final int imageHeight,
                                        final int textureWidth,
                                        final int textureHeight,
                                        final TextureCompressionSupport.Format compressionFormat) {
        return TextureUploader.estimateTextureGpuBytes(
                resourcePath, imageWidth, imageHeight, textureWidth, textureHeight, compressionFormat);
    }

    static File resolveManagedFile(final String resourcePath) {
        return TextureResourceLoader.resolveManagedFile(resourcePath);
    }

    public static TextureSourceFingerprint probeManagedFingerprint(final String originalPath,
                                                                   final String normalizedPath) {
        return TextureResourceLoader.probeManagedFingerprint(originalPath, normalizedPath);
    }

    record ResolvedDeferredTexture(DecodedTextureData data,
                                   String sourceHash) {
    }
}
