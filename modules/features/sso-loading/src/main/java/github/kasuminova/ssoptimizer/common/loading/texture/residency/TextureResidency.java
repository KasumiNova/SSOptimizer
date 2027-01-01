package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.SsobcContainer;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionScheduler;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.DecodedTextureData;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConverter;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TextureUploader;
import github.kasuminova.ssoptimizer.common.render.RenderThreadExecutorImpl;
import github.kasuminova.ssoptimizer.mixin.loading.TextureObjectAccessor;
import github.kasuminova.ssoptimizer.util.collection.WeakKeyMap;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class TextureResidency {
    private static final Logger LOGGER = Logger.getLogger(TextureResidency.class);
    private static final int TARGET_2D = 3553;
    private static final WeakKeyMap<com.fs.graphics.TextureObject, ManagedTextureEntry> MANAGED_TEXTURES =
            new WeakKeyMap<>();
    private static final AtomicBoolean COMPOSITION_REPORT_HOOK_INSTALLED = new AtomicBoolean(false);
    private static final AtomicLong TOTAL_EVICTED_TEXTURES = new AtomicLong();
    private static final AtomicLong PENDING_EVICTED_TEXTURES = new AtomicLong();
    private static final AtomicLong HOT_RELOADED_TEXTURES = new AtomicLong();
    private static final Queue<PendingCompressionUpgrade> PENDING_COMPRESSION_UPGRADES = new ConcurrentLinkedQueue<>();
    private static final Set<Integer> PENDING_UPGRADE_TEXTURE_IDS = ConcurrentHashMap.newKeySet();
    private static final AtomicLong FAST_READY_INVALIDATION_EPOCH = new AtomicLong();
    private static final long HOT_RELOAD_DRAIN_INTERVAL_NANOS = 5_000_000L;
    private static final int HOT_RELOAD_DRAIN_BUDGET = 8;
    private static volatile boolean strictTrackingActive = computeStrictTrackingActive();
    private static volatile long nextSweepNanos = 0L;
    private static volatile long nextCompositionReportNanos = 0L;
    private static volatile long nextManagementLogNanos = 0L;
    private static volatile long nextHotReloadDrainNanos = 0L;

    static {
        TextureCompressionScheduler.setCompletionListener(TextureResidency::noteCompressedTextureAvailable);
        BridgeSupport.registerContextRecreatedListener(TextureResidency::onContextRecreated);
    }

    private TextureResidency() {
    }

    /**
     * OpenGL 上下文重建后清除残留的压缩热升级队列与待升级句柄集合，避免旧上下文的数值 ID
     * 在新上下文发生碰撞时误将旧纹理数据原地覆写到新纹理上；不清空受管表，保留旧对象按需重载路径。
     */
    static void onContextRecreated() {
        PENDING_COMPRESSION_UPGRADES.clear();
        PENDING_UPGRADE_TEXTURE_IDS.clear();
        final List<ManagedTextureEntry> entries = new ArrayList<>();
        synchronized (MANAGED_TEXTURES) {
            MANAGED_TEXTURES.forEach((texture, entry) -> {
                if (entry != null) {
                    entries.add(entry);
                }
            });
        }
        for (final ManagedTextureEntry entry : entries) {
            synchronized (entry) {
                entry.compressedUpgradeKey = null;
            }
        }
        FAST_READY_INVALIDATION_EPOCH.incrementAndGet();
        nextHotReloadDrainNanos = 0L;
    }

    public static void installCompositionReportHookIfConfigured() {
        final String configured = TextureResidencyPolicy.configuredCompositionReportPath();
        if (configured == null || configured.isBlank()) {
            return;
        }
        if (!COMPOSITION_REPORT_HOOK_INSTALLED.compareAndSet(false, true)) {
            return;
        }

        LOGGER.info("[SSOptimizer] Texture composition TSV export enabled: " + TextureManagementReport.resolveReportPath(configured));

        // JVM 关停阶段虚拟线程调度器已停用，shutdown hook 必须使用平台线程。
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                final Path exported = exportTextureCompositionReport(configured);
                LOGGER.info("[SSOptimizer] Exported texture composition report to " + exported);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[SSOptimizer] Failed to export texture composition report", e);
            }
        }, "SSOptimizer-TextureCompositionReport"));
    }

    static Path exportTextureCompositionReport(final String outputPath) throws IOException {
        return TextureManagementReport.exportTextureCompositionReport(snapshotTrackedTextures(), outputPath, Instant.now());
    }

    static boolean isTextureEvictable(final com.fs.graphics.TextureObject texture) {
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        return entry != null && entry.evictable;
    }

    static void trackResidentTextureForTests(final com.fs.graphics.TextureObject texture,
                                             final String resourcePath) {
        trackResidentTextureForTests(texture, resourcePath, -1);
    }

    static void trackResidentTextureForTests(final com.fs.graphics.TextureObject texture,
                                             final String resourcePath,
                                             final int managedTextureId) {
        if (texture == null) {
            return;
        }
        final TextureResourceLoader.LazyTextureMetadata metadata = new TextureResourceLoader.LazyTextureMetadata(
                64,
                64,
                true,
                AlphaKind.FULL,
                64,
                64,
                Color.BLACK,
                Color.BLACK,
                Color.BLACK,
                64L * 64L * 4L
        );
        MANAGED_TEXTURES.put(texture, ManagedTextureEntry.resident(
                TextureResourceLoader.normalizeResourcePath(resourcePath),
                "test-hash",
                metadata,
                System.nanoTime(),
                true,
                managedTextureId));
    }

    static int managedTextureCountForTests() {
        return MANAGED_TEXTURES.size();
    }

    static CompressedTextureCache.Key compressedUpgradeKeyForTests(final com.fs.graphics.TextureObject texture) {
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        return entry == null ? null : entry.compressedUpgradeKey;
    }

    static void maybeSweepIdleTextures(final com.fs.graphics.TextureObject currentTexture,
                                       final long now) {
        final long idleMillis = TextureResidencyPolicy.idleUnloadMillis();
        if (idleMillis <= 0L || MANAGED_TEXTURES.isEmpty()) {
            return;
        }

        final long sweepAt = nextSweepNanos;
        if (now < sweepAt) {
            return;
        }
        nextSweepNanos = now + TextureResidencyPolicy.sweepIntervalMillis() * 1_000_000L;

        final int[] evicted = {0};
        final List<ManagedTextureSnapshot> candidates = new ArrayList<>();
        synchronized (MANAGED_TEXTURES) {
            MANAGED_TEXTURES.forEach((candidate, entry) -> {
                if (candidate != null && candidate != currentTexture && entry != null
                        && !entry.pendingUpload() && entry.evictable) {
                    candidates.add(new ManagedTextureSnapshot(candidate, entry));
                }
            });
        }
        for (final ManagedTextureSnapshot snapshot : candidates) {
            final com.fs.graphics.TextureObject candidate = snapshot.texture();
            final ManagedTextureEntry entry = snapshot.entry();
            synchronized (entry) {
                if (entry.pendingUpload() || !entry.evictable) {
                    continue;
                }

                final int textureId = readTextureId(candidate, -1);
                if (entry.isExternallyModified(textureId)) {
                    entry.markExternallyReplaced();
                    continue;
                }
                if (textureId == -1) {
                    entry.markPendingUpload();
                    continue;
                }
                final long candidateIdleNanos = TextureResidencyPolicy.effectiveIdleUnloadMillis(entry.resourcePath) * 1_000_000L;
                if (now - entry.lastBindNanos() < candidateIdleNanos) {
                    continue;
                }

                PENDING_UPGRADE_TEXTURE_IDS.remove(textureId);
                RenderThreadExecutorImpl.shared().deleteTexture(textureId);
                setTextureId(candidate, -1);
                entry.markPendingUpload();
                evicted[0]++;
            }
        }

        if (evicted[0] > 0) {
            TOTAL_EVICTED_TEXTURES.addAndGet(evicted[0]);
            PENDING_EVICTED_TEXTURES.addAndGet(evicted[0]);
            LOGGER.debug("[SSOptimizer] Evicted " + evicted[0] + " idle texture(s) from VRAM");
        }
    }

    private static void uploadDeferredTexture(final com.fs.graphics.TextureObject texture,
                                              final int target,
                                              final ManagedTextureEntry entry) throws IOException {
        TextureResourceLoader.ResolvedDeferredTexture resolved = entry.consumePredecodedForUpload();
        if (resolved == null) {
            resolved = TextureResourceLoader.resolveDeferredTextureData(entry.resourcePath, entry.sourceHash);
        }
        if (resolved == null) {
            uploadFallbackPixelTexture(texture, target, entry);
            entry.markColorsResolved();
            return;
        }

        if (!resolved.sourceHash().equals(entry.sourceHash)) {
            // 重建哈希变化或首次延迟解析完成后必须同步 entry 键，否则后续缓存查找仍使用旧键。
            entry.updateSourceHash(resolved.sourceHash());
        }

        final DecodedTextureData cached = resolved.data();
        final TexturePixelConversionResult result = cached.conversionResult();
        TextureResourceLoader.applyMetadata(texture, TextureResourceLoader.metadataFrom(entry.resourcePath,
                cached.imageWidth(),
                cached.imageHeight(),
                cached.hasAlpha(),
                result));
        entry.markColorsResolved();

        final TextureCompressionSupport.Format usedFormat =
                TextureUploader.uploadConverted(texture, target, entry.resourcePath, resolved.sourceHash(), cached);
        entry.applyCompressedFormat(usedFormat);
    }

    public static void ensureColorsResolved(final com.fs.graphics.TextureObject texture) {
        if (texture == null) {
            return;
        }
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        if (entry == null || entry.colorsResolved()) {
            return;
        }
        synchronized (entry) {
            if (entry.colorsResolved()) {
                return;
            }
            final TextureResourceLoader.ResolvedDeferredTexture resolved =
                    TextureResourceLoader.resolveDeferredTextureData(entry.resourcePath, entry.sourceHash);
            if (resolved == null) {
                texture.setAverageColor(Color.WHITE);
                texture.setUpperHalfColor(Color.WHITE);
                texture.setLowerHalfColor(Color.WHITE);
                entry.markColorsResolved();
                return;
            }
            if (!resolved.sourceHash().equals(entry.sourceHash)) {
                entry.updateSourceHash(resolved.sourceHash());
            }
            final DecodedTextureData cached = resolved.data();
            final TexturePixelConversionResult result = cached.conversionResult();
            TextureResourceLoader.applyMetadata(texture, TextureResourceLoader.metadataFrom(
                    entry.resourcePath,
                    cached.imageWidth(),
                    cached.imageHeight(),
                    cached.hasAlpha(),
                    result));
            entry.markColorsResolved();
            if (entry.pendingUpload()) {
                entry.setPredecodedForUpload(resolved);
            }
        }
    }

    private static void uploadFallbackPixelTexture(final com.fs.graphics.TextureObject texture,
                                                   final int target,
                                                   final ManagedTextureEntry entry) {
        LOGGER.error("[SSOptimizer] Deferred texture data unavailable for " + entry.resourcePath
                + ", uploading 1x1 white fallback texture");
        final BufferedImage white = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        white.setRGB(0, 0, 0xFFFFFFFF);
        final TexturePixelConversionResult result = TexturePixelConverter.convert(white);
        TextureResourceLoader.applyMetadata(texture,
                TextureResourceLoader.metadataFrom(entry.resourcePath, 1, 1, true, result));
        TextureUploader.uploadConverted(texture, target, entry.resourcePath, null,
                new DecodedTextureData(1, 1, true, result));
    }

    static void noteCompressedTextureAvailable(final String resourcePath,
                                               final CompressedTextureCache.Key key) {
        if (!TextureResidencyPolicy.isHotReloadEnabled() || key == null) {
            return;
        }
        final String normalized = TextureResourceLoader.normalizeResourcePath(resourcePath);
        final List<ManagedTextureSnapshot> matches = new ArrayList<>();
        synchronized (MANAGED_TEXTURES) {
            MANAGED_TEXTURES.forEach((texture, entry) -> {
                if (texture != null && entry != null && entry.resourcePath.equals(normalized)) {
                    matches.add(new ManagedTextureSnapshot(texture, entry));
                }
            });
        }
        final long currentContextGen = TextureContextTracker.fastContextGeneration();
        for (final ManagedTextureSnapshot match : matches) {
            final com.fs.graphics.TextureObject texture = match.texture();
            final ManagedTextureEntry entry = match.entry();
            synchronized (entry) {
                if (entry.pendingUpload()
                        || entry.externallyReplaced()
                        || entry.compressionFormat != TextureCompressionSupport.Format.NONE
                        || !Objects.equals(entry.sourceHash, key.sourceHash())
                        || (currentContextGen > 0L
                                && TextureContextTracker.requiresContextReload(texture, currentContextGen))) {
                    continue;
                }
                if (entry.compressedUpgradeKey == null) {
                    entry.compressedUpgradeKey = key;
                    invalidateFastReady(texture);
                    final int texId = readTextureId(texture, -1);
                    if (texId > 0) {
                        PENDING_UPGRADE_TEXTURE_IDS.add(texId);
                    }
                    PENDING_COMPRESSION_UPGRADES.add(new PendingCompressionUpgrade(texture, key));
                }
            }
        }
    }

    static void drainCompressionUpgrades(final int target,
                                         final int expectedBinding,
                                         final long now) {
        drainCompressionUpgrades(target, expectedBinding, now, false);
    }

    // 热重传后必须恢复调用方绑定；restoreBinding=true 时保护调用方原有绑定不被破坏。
    static void drainCompressionUpgrades(final int target,
                                         final int expectedBinding,
                                         final long now,
                                         final boolean restoreBinding) {
        if (PENDING_COMPRESSION_UPGRADES.isEmpty() || now < nextHotReloadDrainNanos) {
            return;
        }
        nextHotReloadDrainNanos = now + HOT_RELOAD_DRAIN_INTERVAL_NANOS;
        if (!TextureContextTracker.hasCurrentOpenGlContext()) {
            return;
        }

        final int previousBinding;
        if (restoreBinding) {
            if (target == TARGET_2D) {
                previousBinding = GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
            } else {
                previousBinding = TextureContextTracker.captureBoundTexture(target);
            }
        } else {
            previousBinding = expectedBinding;
        }

        final long contextGeneration = TextureContextTracker.observeCurrentOpenGlContextGeneration();
        boolean upgradedAny = false;
        int budget = HOT_RELOAD_DRAIN_BUDGET;
        while (budget-- > 0) {
            final PendingCompressionUpgrade upgrade = PENDING_COMPRESSION_UPGRADES.poll();
            if (upgrade == null) {
                break;
            }
            final ManagedTextureEntry entry = MANAGED_TEXTURES.get(upgrade.texture());
            if (entry == null) {
                continue;
            }
            synchronized (entry) {
                if (entry.compressedUpgradeKey != upgrade.key()) {
                    continue;
                }
                if (TextureContextTracker.requiresContextReload(upgrade.texture(), contextGeneration)) {
                    // 旧上下文句柄可能已被新上下文复用，此处只清理过期升级键，不按数值 ID 移除新上下文集合项。
                    entry.compressedUpgradeKey = null;
                    continue;
                }
                if (entry.pendingUpload() || entry.externallyReplaced()) {
                    entry.compressedUpgradeKey = null;
                    final int texId = readTextureId(upgrade.texture(), -1);
                    if (texId > 0) {
                        PENDING_UPGRADE_TEXTURE_IDS.remove(texId);
                    }
                    continue;
                }
                if (maybeUpgradeToCompressed(upgrade.texture(), TARGET_2D, entry, false)) {
                    upgradedAny = true;
                }
            }
        }
        if (upgradedAny) {
            if (restoreBinding) {
                if (previousBinding != Integer.MIN_VALUE) {
                    bindTextureForCurrentMode(target, Math.max(previousBinding, 0));
                }
            } else {
                bindTextureForCurrentMode(target, expectedBinding);
            }
        }
    }

    static int pendingCompressionUpgradeCountForTests() {
        return PENDING_COMPRESSION_UPGRADES.size();
    }

    static boolean hasPendingCompressionUpgrades() {
        return !PENDING_COMPRESSION_UPGRADES.isEmpty();
    }

    static long fastReadyInvalidationEpoch() {
        return FAST_READY_INVALIDATION_EPOCH.get();
    }

    static boolean requiresStrictTracking() {
        return strictTrackingActive;
    }

    static void refreshStrictTrackingMode() {
        strictTrackingActive = computeStrictTrackingActive();
    }

    private static boolean computeStrictTrackingActive() {
        if (TextureResidencyPolicy.idleUnloadMillis() > 0L) {
            return true;
        }
        if (TextureResidencyPolicy.configuredCompositionReportPath() != null
                && TextureResidencyPolicy.compositionReportIntervalMillis() > 0L) {
            return true;
        }
        return TextureResidencyPolicy.managementLogIntervalMillis() > 0L;
    }

    public static boolean isTexturePendingUpgrade(final int textureId) {
        return textureId > 0 && PENDING_UPGRADE_TEXTURE_IDS.contains(textureId);
    }

    static boolean isPendingOrUpgrading(final com.fs.graphics.TextureObject texture) {
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        return entry != null && (entry.pendingUpload() || entry.compressedUpgradeKey != null);
    }

    static void invalidateFastReady(final com.fs.graphics.TextureObject texture) {
        FAST_READY_INVALIDATION_EPOCH.incrementAndGet();
        if (texture instanceof TextureFastState fast) {
            fast.ssoptimizer$setFastReadyContextGen(Long.MIN_VALUE);
        }
    }

    private static boolean maybeUpgradeToCompressed(final com.fs.graphics.TextureObject texture,
                                                    final int target,
                                                    final ManagedTextureEntry entry,
                                                    final boolean restoreBinding) {
        final CompressedTextureCache.Key key = entry.compressedUpgradeKey;
        if (key == null) {
            return false;
        }
        if (!Objects.equals(entry.sourceHash, key.sourceHash())) {
            entry.compressedUpgradeKey = null;
            final int staleTexId = readTextureId(texture, -1);
            if (staleTexId > 0) {
                PENDING_UPGRADE_TEXTURE_IDS.remove(staleTexId);
            }
            return false;
        }
        if (!TextureContextTracker.hasCurrentOpenGlContext()) {
            return false;
        }
        final long contextGeneration = TextureContextTracker.observeCurrentOpenGlContextGeneration();
        if (TextureContextTracker.requiresContextReload(texture, contextGeneration)) {
            entry.compressedUpgradeKey = null;
            LOGGER.debug("[SSOptimizer] 跳过纹理压缩热升级：纹理属于旧 OpenGL 上下文 " + entry.resourcePath);
            return false;
        }
        final SsobcContainer container = CompressedTextureCache.load(key);
        final int textureId = readTextureId(texture, -1);
        if (entry.isExternallyModified(textureId)) {
            entry.markExternallyReplaced();
            if (textureId > 0) {
                PENDING_UPGRADE_TEXTURE_IDS.remove(textureId);
            }
            LOGGER.debug("[SSOptimizer] 跳过纹理压缩热升级：纹理句柄已被外部改写 " + entry.resourcePath);
            return false;
        }
        if (container == null || textureId == -1) {
            entry.compressedUpgradeKey = null;
            if (textureId > 0) {
                PENDING_UPGRADE_TEXTURE_IDS.remove(textureId);
            }
            return false;
        }

        final int previousBinding = restoreBinding
                ? TextureContextTracker.captureBoundTexture(target) : Integer.MIN_VALUE;
        try {
            bindTextureForCurrentMode(target, textureId);
            TextureUploader.uploadCompressedLevels(target, entry.resourcePath, key.mipmaps(), container);
            entry.applyCompressedFormat(key.format());
            entry.compressedUpgradeKey = null;
            final long reloaded = HOT_RELOADED_TEXTURES.incrementAndGet();
            if (reloaded == 1L || reloaded % 64L == 0L) {
                LOGGER.debug("[SSOptimizer] 纹理热重传进度：已原地升级为压缩形态 " + reloaded + " 张");
            }
            return true;
        } finally {
            PENDING_UPGRADE_TEXTURE_IDS.remove(textureId);
            if (restoreBinding) {
                TextureContextTracker.restoreBoundTexture(target, previousBinding);
            }
        }
    }

    private static void bindTextureForCurrentMode(final int target, final int textureId) {
        GL11.glBindTexture(target, textureId);
    }

    static int ensureTextureReady(final com.fs.graphics.TextureObject texture,
                                  final int target,
                                  final long now,
                                  final boolean restoreBinding) {
        final long contextGeneration = TextureContextTracker.observeCurrentOpenGlContextGeneration();
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        if (entry == null) {
            if (TextureContextTracker.requiresContextReload(texture, contextGeneration)) {
                if (!TextureContextTracker.reloadTextureForCurrentContext(
                        texture, target, now, restoreBinding, contextGeneration)) {
                    return -1;
                }
            }
            return readTextureId(texture, -1);
        }

        synchronized (entry) {
            entry.touch(now);
            final long lockedContextGen = TextureContextTracker.observeCurrentOpenGlContextGeneration();
            if (!entry.externallyReplaced()
                    && TextureContextTracker.requiresContextReload(texture, lockedContextGen)) {
                if (!TextureContextTracker.reloadTextureForCurrentContext(
                        texture, target, now, restoreBinding, lockedContextGen)) {
                    entry.markPendingUpload();
                    return -1;
                }
                return readTextureId(texture, -1);
            }

            if (entry.pendingUpload()) {
                if (!TextureContextTracker.hasCurrentOpenGlContext()) {
                    LOGGER.debug("[SSOptimizer] Skipped deferred texture upload without current OpenGL context for "
                            + entry.resourcePath);
                    return readTextureId(texture, -1);
                }

                final int textureIdBeforeUpload = readTextureId(texture, -1);
                final int previousBinding = restoreBinding
                        ? TextureContextTracker.captureBoundTexture(target) : Integer.MIN_VALUE;
                try {
                    uploadDeferredTexture(texture, target, entry);
                    final int uploadedId = readTextureId(texture, -1);
                    final long uploadedContextGen = TextureContextTracker.observeCurrentOpenGlContextGeneration();
                    entry.markResident(now, uploadedId);
                    TextureContextTracker.noteTextureLoadedForContext(texture, entry.resourcePath, uploadedContextGen);
                } catch (IOException e) {
                    rollbackFailedDeferredUpload(texture, textureIdBeforeUpload, e);
                    LOGGER.error("[SSOptimizer] Deferred texture upload failed for " + entry.resourcePath, e);
                } catch (RuntimeException | Error e) {
                    rollbackFailedDeferredUpload(texture, textureIdBeforeUpload, e);
                    throw e;
                } finally {
                    if (restoreBinding) {
                        TextureContextTracker.restoreBoundTexture(target, previousBinding);
                    }
                }
            } else if (entry.compressedUpgradeKey != null) {
                maybeUpgradeToCompressed(texture, target, entry, restoreBinding);
            }
        }

        return readTextureId(texture, -1);
    }

    public static void ensureMaterializedForExternalAccess(final com.fs.graphics.TextureObject texture) {
        if (texture == null
                || TextureResourceLoader.isOriginalLazyModeEnabled()
                || TextureContextTracker.isContextReloadInProgress(texture)) {
            return;
        }
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        final long now = System.nanoTime();
        if (entry != null) {
            final boolean needEnsure;
            synchronized (entry) {
                if (entry.externallyReplaced()) {
                    return;
                }
                needEnsure = entry.pendingUpload()
                        || TextureContextTracker.requiresContextReload(
                                texture, TextureContextTracker.observeCurrentOpenGlContextGeneration());
            }
            if (needEnsure) {
                ensureTextureReady(texture, TARGET_2D, now, true);
            }
            final long postEnsureGen = TextureContextTracker.observeCurrentOpenGlContextGeneration();
            synchronized (entry) {
                if (!entry.pendingUpload()
                        && readTextureId(texture, -1) > 0
                        && !TextureContextTracker.requiresContextReload(texture, postEnsureGen)) {
                    entry.markNonEvictable();
                }
            }
            return;
        }
        final long contextGeneration = TextureContextTracker.observeCurrentOpenGlContextGeneration();
        if (TextureContextTracker.requiresContextReload(texture, contextGeneration)) {
            TextureContextTracker.reloadTextureForCurrentContext(texture, TARGET_2D, now, true, contextGeneration);
        }
    }

    private static void rollbackFailedDeferredUpload(final com.fs.graphics.TextureObject texture,
                                                     final int textureIdBeforeUpload,
                                                     final Throwable primaryFailure) {
        final int currentId = readTextureId(texture, -1);
        if (currentId > 0 && currentId != textureIdBeforeUpload) {
            try {
                RenderThreadExecutorImpl.shared().deleteTexture(currentId);
            } catch (RuntimeException | Error deleteFailure) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(deleteFailure);
                }
                LOGGER.warn("[SSOptimizer] 回滚延迟上传失败纹理时删除临时句柄异常: textureId=" + currentId, deleteFailure);
            } finally {
                setTextureId(texture, textureIdBeforeUpload);
            }
        }
    }

    public static void markExternallyReplaced(final com.fs.graphics.TextureObject texture) {
        if (texture == null) {
            return;
        }
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            entry.markExternallyReplaced();
        }
    }

    static void noteTextureIdExternalized(final com.fs.graphics.TextureObject texture,
                                          final long now) {
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            entry.touch(now);
            entry.markNonEvictable();
        }
    }

    static void trackResident(final com.fs.graphics.TextureObject texture,
                              final String resourcePath,
                              final String sourceHash,
                              final TextureResourceLoader.LazyTextureMetadata metadata,
                              final long now,
                              final boolean evictable) {
        MANAGED_TEXTURES.put(texture,
                ManagedTextureEntry.resident(resourcePath, sourceHash, metadata, now, evictable,
                        readTextureId(texture, -1)));
    }

    static void trackResident(final com.fs.graphics.TextureObject texture,
                              final String resourcePath,
                              final String sourceHash,
                              final TextureResourceLoader.LazyTextureMetadata metadata,
                              final long now,
                              final boolean evictable,
                              final TextureCompressionSupport.Format compressedFormat) {
        final ManagedTextureEntry entry = ManagedTextureEntry.resident(
                resourcePath, sourceHash, metadata, now, evictable, readTextureId(texture, -1));
        entry.applyCompressedFormat(compressedFormat);
        MANAGED_TEXTURES.put(texture, entry);
    }

    static void trackPending(final com.fs.graphics.TextureObject texture,
                             final String resourcePath,
                             final String sourceHash,
                             final TextureResourceLoader.LazyTextureMetadata metadata,
                             final long now,
                             final boolean evictable) {
        invalidateFastReady(texture);
        MANAGED_TEXTURES.put(texture,
                ManagedTextureEntry.pending(resourcePath, sourceHash, metadata, now, evictable));
    }

    static void markResident(final com.fs.graphics.TextureObject texture, final long now) {
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        if (entry != null) {
            entry.markResident(now, readTextureId(texture, -1));
        }
    }

    static String managedResourcePath(final com.fs.graphics.TextureObject texture) {
        final ManagedTextureEntry entry = MANAGED_TEXTURES.get(texture);
        return entry == null ? null : entry.resourcePath;
    }

    static void maybeEmitTextureDiagnostics(final long now) {
        final boolean shouldWriteReport = shouldWriteCompositionReport(now);
        final boolean shouldLogSummary = shouldLogManagementSummary(now);
        if (!shouldWriteReport && !shouldLogSummary) {
            return;
        }

        final List<TextureCompositionReport.TextureEntry> snapshot = snapshotTrackedTextures();
        final Instant generatedAt = Instant.now();

        if (shouldWriteReport) {
            final String reportPath = TextureResidencyPolicy.configuredCompositionReportPath();
            if (reportPath != null) {
                try {
                    TextureManagementReport.exportTextureCompositionReport(snapshot, reportPath, generatedAt);
                } catch (IOException e) {
                    LOGGER.warn("[SSOptimizer] Failed to refresh texture composition report", e);
                }
            }
        }

        if (shouldLogSummary) {
            final long recentlyEvicted = PENDING_EVICTED_TEXTURES.get();
            final long totalEvicted = TOTAL_EVICTED_TEXTURES.get();
            if (!snapshot.isEmpty() || recentlyEvicted > 0L || totalEvicted > 0L) {
                PENDING_EVICTED_TEXTURES.getAndSet(0L);
                String summary = TextureManagementReport.formatManagementSummary(snapshot, recentlyEvicted, totalEvicted);
                final String vram = VramProbe.queryStatus();
                if (vram != null) {
                    summary = summary + ' ' + vram;
                }
                LOGGER.info(summary);
            }
        }
    }

    private static boolean shouldWriteCompositionReport(final long now) {
        if (TextureResidencyPolicy.configuredCompositionReportPath() == null) {
            return false;
        }
        final long intervalMillis = TextureResidencyPolicy.compositionReportIntervalMillis();
        if (intervalMillis <= 0L) {
            return false;
        }

        final long scheduled = nextCompositionReportNanos;
        if (now < scheduled) {
            return false;
        }
        nextCompositionReportNanos = now + intervalMillis * 1_000_000L;
        return true;
    }

    private static boolean shouldLogManagementSummary(final long now) {
        final long intervalMillis = TextureResidencyPolicy.managementLogIntervalMillis();
        if (intervalMillis <= 0L) {
            return false;
        }

        final long scheduled = nextManagementLogNanos;
        if (now < scheduled) {
            return false;
        }
        nextManagementLogNanos = now + intervalMillis * 1_000_000L;
        return true;
    }

    private static List<TextureCompositionReport.TextureEntry> snapshotTrackedTextures() {
        final long now = System.nanoTime();
        final List<TextureCompositionReport.TextureEntry> snapshots = new ArrayList<>();
        synchronized (MANAGED_TEXTURES) {
            MANAGED_TEXTURES.forEach((texture, entry) -> {
                if (texture == null || entry == null) {
                    return;
                }

                final int textureId = readTextureId(texture, -1);
                final String state;
                if (entry.pendingUpload()) {
                    state = entry.uploadedOnce() ? "evicted-awaiting-reload" : "deferred-awaiting-first-bind";
                } else {
                    state = textureId == -1 ? "evicted-awaiting-reload" : "resident";
                }

                final long lastBindAgoMillis = Math.max(0L, (now - entry.lastBindNanos()) / 1_000_000L);
                snapshots.add(new TextureCompositionReport.TextureEntry(
                        entry.resourcePath,
                        state,
                        entry.compressionFormat,
                        entry.evictable,
                        entry.bindCount(),
                        lastBindAgoMillis,
                        entry.imageWidth,
                        entry.imageHeight,
                        entry.textureWidth,
                        entry.textureHeight,
                        entry.estimatedGpuBytes,
                        textureId,
                        entry.sourceHash != null ? entry.sourceHash : ""
                ));
            });
        }
        return snapshots;
    }

    interface TextureIdAccess {
        int read(com.fs.graphics.TextureObject texture);

        void write(com.fs.graphics.TextureObject texture, int textureId);
    }

    // 访问器直接读写字段，避免 getTextureId 重入懒加载管线；测试夹具未经 Mixin 变换，经 TextureIdAccess 替换实现。
    private static volatile TextureIdAccess textureIdAccess = new MixinTextureIdAccess();

    private static final class MixinTextureIdAccess implements TextureIdAccess {
        @Override
        public int read(final com.fs.graphics.TextureObject texture) {
            return ((TextureObjectAccessor) texture).ssoptimizer$readTextureId();
        }

        @Override
        public void write(final com.fs.graphics.TextureObject texture, final int textureId) {
            ((TextureObjectAccessor) texture).ssoptimizer$writeTextureId(textureId);
        }
    }

    static void installTextureIdAccessForTests(final TextureIdAccess access) {
        if (access == null) {
            throw new IllegalArgumentException("access must not be null");
        }
        textureIdAccess = access;
    }

    static void resetTextureIdAccessForTests() {
        textureIdAccess = new MixinTextureIdAccess();
    }

    public static void setTextureId(final com.fs.graphics.TextureObject texture,
                             final int textureId) {
        if (textureId <= 0) {
            invalidateFastReady(texture);
        }
        textureIdAccess.write(texture, textureId);
    }

    public static int readTextureId(final com.fs.graphics.TextureObject texture,
                             final int fallback) {
        if (texture == null) {
            return fallback;
        }
        return textureIdAccess.read(texture);
    }

    // key 与 entry.compressedUpgradeKey 必须保持同一引用，供幂等校验。
    private record PendingCompressionUpgrade(com.fs.graphics.TextureObject texture,
                                             CompressedTextureCache.Key key) {
    }

    private record ManagedTextureSnapshot(com.fs.graphics.TextureObject texture,
                                          ManagedTextureEntry entry) {
    }

    private static final class ManagedTextureEntry {
        private final String resourcePath;
        private volatile String sourceHash;
        private final int imageWidth;
        private final int imageHeight;
        private final int textureWidth;
        private final int textureHeight;
        private volatile long estimatedGpuBytes;
        private volatile TextureCompressionSupport.Format compressionFormat = TextureCompressionSupport.Format.NONE;
        private volatile CompressedTextureCache.Key compressedUpgradeKey;
        private volatile boolean evictable;
        private volatile boolean externallyReplaced;
        private volatile int managedTextureId;
        private volatile boolean pendingUpload;
        private volatile boolean uploadedOnce;
        private volatile boolean colorsResolved;
        private volatile TextureResourceLoader.ResolvedDeferredTexture predecodedForUpload;
        private volatile long bindCount;
        private volatile long lastBindNanos;

        private ManagedTextureEntry(final String resourcePath,
                                    final String sourceHash,
                                    final TextureResourceLoader.LazyTextureMetadata metadata,
                                    final boolean pendingUpload,
                                    final boolean uploadedOnce,
                                    final boolean evictable,
                                    final int managedTextureId,
                                    final long lastBindNanos) {
            this.resourcePath = resourcePath;
            this.sourceHash = sourceHash;
            this.imageWidth = metadata.imageWidth;
            this.imageHeight = metadata.imageHeight;
            this.textureWidth = metadata.textureWidth;
            this.textureHeight = metadata.textureHeight;
            this.estimatedGpuBytes = metadata.estimatedGpuBytes;
            this.evictable = evictable;
            this.managedTextureId = managedTextureId;
            this.pendingUpload = pendingUpload;
            this.uploadedOnce = uploadedOnce;
            this.colorsResolved = metadata.colorsResolved;
            this.bindCount = 0L;
            this.lastBindNanos = lastBindNanos;
        }

        static ManagedTextureEntry pending(final String resourcePath,
                                           final String sourceHash,
                                           final TextureResourceLoader.LazyTextureMetadata metadata,
                                           final long now,
                                           final boolean evictable) {
            return new ManagedTextureEntry(resourcePath, sourceHash, metadata, true, false, evictable, -1, now);
        }

        static ManagedTextureEntry resident(final String resourcePath,
                                            final String sourceHash,
                                            final TextureResourceLoader.LazyTextureMetadata metadata,
                                            final long now,
                                            final boolean evictable,
                                            final int managedTextureId) {
            return new ManagedTextureEntry(resourcePath, sourceHash, metadata, false, true,
                    evictable, managedTextureId, now);
        }

        boolean pendingUpload() {
            return pendingUpload;
        }

        boolean uploadedOnce() {
            return uploadedOnce;
        }

        void touch(final long now) {
            lastBindNanos = now;
            bindCount++;
        }

        long lastBindNanos() {
            return lastBindNanos;
        }

        long bindCount() {
            return bindCount;
        }

        void markResident(final long now, final int textureId) {
            pendingUpload = false;
            uploadedOnce = true;
            predecodedForUpload = null;
            managedTextureId = textureId;
            lastBindNanos = now;
        }

        void markPendingUpload() {
            pendingUpload = true;
            managedTextureId = -1;
        }

        void markNonEvictable() {
            evictable = false;
        }

        boolean externallyReplaced() {
            return externallyReplaced;
        }

        boolean isExternallyModified(final int currentTextureId) {
            if (externallyReplaced) {
                return true;
            }
            final int expected = managedTextureId;
            if (expected > 0) {
                return currentTextureId != expected;
            }
            return !pendingUpload && currentTextureId > 0;
        }

        void markExternallyReplaced() {
            externallyReplaced = true;
            evictable = false;
            compressedUpgradeKey = null;
        }

        // 仅在持有 entry 锁时调用。
        void updateSourceHash(final String sourceHash) {
            this.sourceHash = sourceHash;
        }

        boolean colorsResolved() {
            return colorsResolved;
        }

        void markColorsResolved() {
            this.colorsResolved = true;
        }

        void setPredecodedForUpload(final TextureResourceLoader.ResolvedDeferredTexture resolved) {
            this.predecodedForUpload = resolved;
        }

        TextureResourceLoader.ResolvedDeferredTexture consumePredecodedForUpload() {
            final TextureResourceLoader.ResolvedDeferredTexture cached = this.predecodedForUpload;
            this.predecodedForUpload = null;
            return cached;
        }

        void applyCompressedFormat(final TextureCompressionSupport.Format format) {
            if (format == null || format == TextureCompressionSupport.Format.NONE) {
                return;
            }
            compressionFormat = format;
            estimatedGpuBytes = TextureUploader.estimateTextureGpuBytes(
                    resourcePath, imageWidth, imageHeight, textureWidth, textureHeight, format);
        }
    }
}
