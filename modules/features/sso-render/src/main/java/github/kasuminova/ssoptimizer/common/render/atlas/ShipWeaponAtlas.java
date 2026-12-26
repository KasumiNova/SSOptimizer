package github.kasuminova.ssoptimizer.common.render.atlas;

import com.fs.graphics.TextureManager;
import com.fs.starfarer.loading.LoadingUtils;
import com.fs.starfarer.loading.ShipHullSpecStore;
import com.fs.starfarer.loading.WeaponSpecStore;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.BeamWeaponSpec;
import com.fs.starfarer.loading.specs.MissileSpec;
import com.fs.starfarer.loading.specs.ProjectileWeaponSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.render.atlas.WeaponAtlasTextureUpload;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDriverProfile;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedPageData;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.bridge.opengl.internal.RenderThreadExecutorImpl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

public final class ShipWeaponAtlas {
    private static final Logger LOGGER = Logger.getLogger(ShipWeaponAtlas.class);

    private static final int DESIRED_ATLAS_SIZE = 8192;
    private static final int PADDING = 16;
    private static final int CELL_ALIGNMENT = 4;
    private static final int MAX_PRECOMPOSE_WINDOW = 2;

    private static final Object STATE_LOCK = new Object();
    private static volatile Map<String, Region> regions = Map.of();
    private static volatile boolean built = false;
    private static ActivePreparation pendingPreparation;
    private static final Queue<PendingAtlasUpgrade> PENDING_UPGRADES = new ConcurrentLinkedQueue<>();
    private static final Set<Integer> PENDING_UPGRADE_TEXTURE_IDS = ConcurrentHashMap.newKeySet();

    public record Region(int textureId, int atlasSize, int x, int y) {
    }

    private record PendingAtlasUpgrade(int textureId, int pageSize, String pageLabel, CompressedPageData compressed) {
    }

    private record DecodeCounters(AtomicInteger missing, AtomicInteger unreadable, AtomicInteger undecodable) {
        DecodeCounters() {
            this(new AtomicInteger(), new AtomicInteger(), new AtomicInteger());
        }

        void logIfAnySkipped() {
            final int missingCount = missing.get();
            final int unreadableCount = unreadable.get();
            final int undecodableCount = undecodable.get();
            final int totalSkipped = missingCount + unreadableCount + undecodableCount;
            if (totalSkipped > 0) {
                LOGGER.warn("[SSOptimizer] Ship/weapon texture atlas skipped " + totalSkipped
                        + " sprite(s) (missing=" + missingCount
                        + ", unreadable=" + unreadableCount
                        + ", undecodable=" + undecodableCount + ")");
            }
        }
    }

    private record ActivePreparation(AtlasPrepareSession session, DecodeCounters counters) {
    }

    private ShipWeaponAtlas() {
    }

    public static Region lookup(final String texturePath) {
        return texturePath == null ? null : regions.get(texturePath);
    }

    public static boolean isTexturePendingUpgrade(final int textureId) {
        return textureId > 0 && PENDING_UPGRADE_TEXTURE_IDS.contains(textureId);
    }

    public static void clearPendingUpgrade(final int textureId) {
        if (textureId > 0) {
            PENDING_UPGRADE_TEXTURE_IDS.remove(textureId);
        }
    }

    public static void drainPendingUpgrades() {
        final PendingAtlasUpgrade upgrade = PENDING_UPGRADES.poll();
        if (upgrade == null) {
            return;
        }
        final int texId = upgrade.textureId();
        new WeaponAtlasTextureUpload().upgradeToCompressedInMainLoop(
                texId, upgrade.pageSize(), upgrade.pageLabel(), upgrade.compressed(),
                () -> PENDING_UPGRADE_TEXTURE_IDS.remove(texId));
    }

    /**
     * 在主线程（加载线程）快照当前舰船与武器贴图路径并查询最大纹理尺寸，
     * 随后在后台异步执行贴图解码、装箱与首页像素合成（纯 CPU 与内存操作，不触碰 OpenGL）。
     */
    public static void startAsyncPrepare(final RawImageDecoder decoder) {
        Objects.requireNonNull(decoder, "decoder");
        synchronized (STATE_LOCK) {
            if (built || pendingPreparation != null) {
                return;
            }
        }
        if (!SsoConfig.getBoolean(SsoConfigSchema.RENDER_WEAPON_ATLAS)) {
            LOGGER.debug("[SSOptimizer] 配置已关闭舰船与武器纹理图集，跳过异步预构");
            return;
        }
        if (TextureManager.isLazyLoadingEnabled()) {
            LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas async prepare skipped: original lazy loading enabled");
            return;
        }

        final int pageSize = resolvePageSize();
        if (pageSize <= 0) {
            return;
        }
        final Set<String> excludedPaths = collectSettingsGraphicsPaths();
        final Map<String, String> pathAffinity = collectSpecSpritePaths(excludedPaths);
        if (pathAffinity.isEmpty()) {
            return;
        }

        final AtlasTextureCompressionService compressionService = resolveAtlasCompressionService();
        final DecodeCounters counters = new DecodeCounters();
        final AtlasPrepareSession session = createSession(
                pathAffinity, excludedPaths, pageSize, decoder, counters, compressionService);
        synchronized (STATE_LOCK) {
            if (built || pendingPreparation != null) {
                return;
            }
            pendingPreparation = new ActivePreparation(session, counters);
            session.start();
        }
        LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas async prepare started: paths="
                + pathAffinity.size() + ", pageSize=" + pageSize);
    }

    /** 由加载线程调用，使用默认 {@link RawImageDecoder#decodeWithImageIo} 构建并上传图集。 */
    public static void build() {
        build(RawImageDecoder::decodeWithImageIo);
    }

    /** 由加载线程调用，消费异步预构结果（必要时增量补充或同步构建）并执行 OpenGL 纹理上传。 */
    public static void build(final RawImageDecoder decoder) {
        Objects.requireNonNull(decoder, "decoder");
        final ActivePreparation existing;
        synchronized (STATE_LOCK) {
            if (built) {
                return;
            }
            built = true;
            existing = pendingPreparation;
            pendingPreparation = null;
        }

        if (!SsoConfig.getBoolean(SsoConfigSchema.RENDER_WEAPON_ATLAS)) {
            if (existing != null) {
                existing.session().cancel();
            }
            LOGGER.debug("[SSOptimizer] 配置已关闭舰船与武器纹理图集，跳过构建");
            return;
        }
        if (TextureManager.isLazyLoadingEnabled()) {
            if (existing != null) {
                existing.session().cancel();
            }
            LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas skipped: original lazy loading mode "
                    + "has no texture metadata at setTexture time");
            return;
        }

        final AtlasTextureCompressionService compressionService = resolveAtlasCompressionService();
        final long buildStartNanos = System.nanoTime();
        final ActivePreparation active;
        final boolean usedAsyncPrepare;
        if (existing != null) {
            active = existing;
            usedAsyncPrepare = true;
        } else {
            final int pageSize = resolvePageSize();
            if (pageSize <= 0) {
                return;
            }
            final Set<String> excludedPaths = collectSettingsGraphicsPaths();
            final Map<String, String> pathAffinity = collectSpecSpritePaths(excludedPaths);
            final DecodeCounters counters = new DecodeCounters();
            final AtlasPrepareSession session = createSession(
                    pathAffinity, excludedPaths, pageSize, decoder, counters, compressionService);
            session.start();
            active = new ActivePreparation(session, counters);
            usedAsyncPrepare = false;
        }

        final AtlasPrepareSession.PreparedAtlas basePrepared = active.session().awaitPrepared();
        active.counters().logIfAnySkipped();

        AtlasPrepareSession.PreparedAtlas deltaPrepared = null;
        if (usedAsyncPrepare) {
            final Map<String, String> deltaPathAffinity = collectDeltaSpecSpritePaths(
                    basePrepared.excludedPaths(), basePrepared.preparedPaths());
            if (!deltaPathAffinity.isEmpty()) {
                LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas detected " + deltaPathAffinity.size()
                        + " post-prepare sprite path(s), building incremental page(s)");
                final DecodeCounters deltaCounters = new DecodeCounters();
                final AtlasPrepareSession deltaSession = createSession(
                        deltaPathAffinity, basePrepared.excludedPaths(), basePrepared.pageSize(),
                        decoder, deltaCounters, compressionService);
                deltaSession.start();
                deltaPrepared = deltaSession.awaitPrepared();
                deltaCounters.logIfAnySkipped();
            }
        }

        final int totalDecoded = basePrepared.decodedCount() + (deltaPrepared == null ? 0 : deltaPrepared.decodedCount());
        if (totalDecoded == 0) {
            LOGGER.warn("[SSOptimizer] Ship/weapon texture atlas: no sprite decoded, atlas disabled");
            return;
        }

        final int pageSize = basePrepared.pageSize();
        final List<AtlasPacker.Page> basePages = basePrepared.packed().pages();
        final List<AtlasPacker.Page> deltaPages = deltaPrepared == null ? List.of() : deltaPrepared.packed().pages();
        final int totalPages = basePages.size() + deltaPages.size();
        final int skippedOversize = basePrepared.packed().skipped().size()
                + (deltaPrepared == null ? 0 : deltaPrepared.packed().skipped().size());

        final Map<String, Region> readyRegions = new HashMap<>(totalDecoded);
        final WeaponAtlasTextureUpload textureUpload = new WeaponAtlasTextureUpload();
        final int[] textureIds = new int[totalPages];
        final List<PendingCompressionSchedule> pendingCompressions = new ArrayList<>();
        int uploadedCount = 0;
        int compressedCachedPages = 0;
        int regionCount = 0;
        long contentArea = 0L;
        long cellArea = 0L;
        try {
            for (int i = 0; i < basePages.size(); i++) {
                final AtlasPacker.Page page = basePages.get(i);
                final String pageLabel = "atlas-page-" + page.index();
                final CompressedPageData cachedCompressed = basePrepared.takeCachedCompressedPage(i);
                final int textureId;
                if (cachedCompressed != null) {
                    textureId = textureUpload.uploadCompressed(pageSize, cachedCompressed);
                    compressedCachedPages++;
                } else {
                    final ByteBuffer pixels = basePrepared.takePagePixels(i);
                    textureId = textureUpload.upload(pageSize, pixels);
                    final String pageHash = basePrepared.pageHash(i);
                    if (compressionService != null && pageHash != null) {
                        pendingCompressions.add(new PendingCompressionSchedule(
                                pageLabel, pageHash, textureId, pageSize, page));
                    }
                }
                textureIds[uploadedCount++] = textureId;
                LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas page " + page.index()
                        + " uploaded: textureId=" + textureId
                        + " compressed=" + (cachedCompressed != null)
                        + " regions=" + page.placements().size());
                for (AtlasPacker.Placement placement : page.placements()) {
                    readyRegions.put(placement.path(), new Region(
                            textureId, pageSize, placement.x(), pageSize - placement.y() - placement.height()));
                    regionCount++;
                    contentArea += (long) placement.width() * placement.height();
                    cellArea += (long) (placement.width() + PADDING * 2) * (placement.height() + PADDING * 2);
                }
            }
            if (deltaPrepared != null) {
                for (int i = 0; i < deltaPages.size(); i++) {
                    final AtlasPacker.Page page = deltaPages.get(i);
                    final String pageLabel = "atlas-delta-page-" + page.index();
                    final CompressedPageData cachedCompressed = deltaPrepared.takeCachedCompressedPage(i);
                    final int textureId;
                    if (cachedCompressed != null) {
                        textureId = textureUpload.uploadCompressed(pageSize, cachedCompressed);
                        compressedCachedPages++;
                    } else {
                        final ByteBuffer pixels = deltaPrepared.takePagePixels(i);
                        textureId = textureUpload.upload(pageSize, pixels);
                        final String pageHash = deltaPrepared.pageHash(i);
                        if (compressionService != null && pageHash != null) {
                            pendingCompressions.add(new PendingCompressionSchedule(
                                    pageLabel, pageHash, textureId, pageSize, page));
                        }
                    }
                    textureIds[uploadedCount++] = textureId;
                    LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas incremental page " + page.index()
                            + " uploaded: textureId=" + textureId
                            + " compressed=" + (cachedCompressed != null)
                            + " regions=" + page.placements().size());
                    for (AtlasPacker.Placement placement : page.placements()) {
                        readyRegions.put(placement.path(), new Region(
                                textureId, pageSize, placement.x(), pageSize - placement.y() - placement.height()));
                        regionCount++;
                        contentArea += (long) placement.width() * placement.height();
                        cellArea += (long) (placement.width() + PADDING * 2) * (placement.height() + PADDING * 2);
                    }
                }
            }
            regions = Collections.unmodifiableMap(readyRegions);
        } catch (WeaponAtlasTextureUpload.WeaponAtlasUploadException failure) {
            basePrepared.cancelRemaining();
            if (deltaPrepared != null) {
                deltaPrepared.cancelRemaining();
            }
            try {
                for (int texId : textureIds) {
                    PENDING_UPGRADE_TEXTURE_IDS.remove(texId);
                }
                textureUpload.delete(textureIds);
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != failure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            LOGGER.error("[SSOptimizer] Ship/weapon texture atlas upload failed (pageSize=" + pageSize
                    + ", uploadedPages=" + uploadedCount + "/" + totalPages
                    + "), disabling atlas and keeping individual textures", failure);
            return;
        } catch (RuntimeException | Error failure) {
            basePrepared.cancelRemaining();
            if (deltaPrepared != null) {
                deltaPrepared.cancelRemaining();
            }
            try {
                for (int texId : textureIds) {
                    PENDING_UPGRADE_TEXTURE_IDS.remove(texId);
                }
                textureUpload.delete(textureIds);
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != failure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }

        if (compressionService != null && !pendingCompressions.isEmpty()) {
            for (final PendingCompressionSchedule item : pendingCompressions) {
                final int texId = item.textureId();
                if (texId > 0) {
                    PENDING_UPGRADE_TEXTURE_IDS.add(texId);
                }
                compressionService.schedulePageCompression(
                        item.pageLabel(),
                        item.pageHash(),
                        item.pageSize(),
                        () -> {
                            final ByteBuffer pixels = composePageForBackgroundCompression(item.page(), item.pageSize(), decoder);
                            if (pixels == null && texId > 0) {
                                PENDING_UPGRADE_TEXTURE_IDS.remove(texId);
                            }
                            return pixels;
                        },
                        compressed -> {
                            if (compressed == null) {
                                PENDING_UPGRADE_TEXTURE_IDS.remove(texId);
                                return;
                            }
                            if (texId > 0) {
                                PENDING_UPGRADE_TEXTURE_IDS.add(texId);
                            }
                            PENDING_UPGRADES.offer(new PendingAtlasUpgrade(
                                    texId, item.pageSize(), item.pageLabel(), compressed));
                        });
            }
        }

        final double totalArea = (double) totalPages * pageSize * pageSize;
        final long buildElapsedMs = (System.nanoTime() - buildStartNanos) / 1_000_000L;
        final long prepareElapsedMs = basePrepared.prepareElapsedNanos() / 1_000_000L;
        LOGGER.info(String.format(
                "[SSOptimizer] Ship/weapon texture atlas built: %d regions in %d page(s) of %d²"
                        + " (bc7Cached=%d, bc7Queued=%d), %d skipped (oversize),"
                        + " fill=%.1f%% (cell), content=%.1f%%, async=%s, prepare=%d ms, build=%d ms",
                regionCount, totalPages, pageSize,
                compressedCachedPages, pendingCompressions.size(), skippedOversize,
                totalArea > 0.0 ? cellArea / totalArea * 100.0 : 0.0,
                totalArea > 0.0 ? contentArea / totalArea * 100.0 : 0.0,
                usedAsyncPrepare, prepareElapsedMs, buildElapsedMs));
    }

    private record PendingCompressionSchedule(String pageLabel,
                                              String pageHash,
                                              int textureId,
                                              int pageSize,
                                              AtlasPacker.Page page) {
    }

    /**
     * 通过 {@link ServiceRegistry} 获取可选的图集 BC7 压缩服务；未注册或当前环境不支持 BC7 时返回 {@code null}，
     * 图集按未压缩 RGBA8 上传。
     */
    private static AtlasTextureCompressionService resolveAtlasCompressionService() {
        final AtlasTextureCompressionService service = ServiceRegistry.getOrNull(AtlasTextureCompressionService.class);
        if (service == null || !service.isAtlasCompressionEnabled()) {
            return null;
        }
        return service;
    }

    private static AtlasPrepareSession createSession(final Map<String, String> pathAffinity,
                                                     final Set<String> excludedPaths,
                                                     final int pageSize,
                                                     final RawImageDecoder decoder,
                                                     final DecodeCounters counters,
                                                     final AtlasTextureCompressionService compressionService) {
        final int processors = Runtime.getRuntime().availableProcessors();
        final int decodeConcurrency = Math.max(1, Math.min(8, processors));
        final int precomposeWindow = processors > 1 ? MAX_PRECOMPOSE_WINDOW : 1;
        final Map<String, String> sourceHashes = compressionService != null
                ? new ConcurrentHashMap<>(pathAffinity.size())
                : null;
        return new AtlasPrepareSession(
                pathAffinity,
                excludedPaths,
                pageSize,
                PADDING,
                CELL_ALIGNMENT,
                decodeConcurrency,
                precomposeWindow,
                path -> decodeFromResource(path, decoder, counters, sourceHashes),
                sourceHashes == null ? null : sourceHashes::get,
                compressionService == null ? null : compressionService::loadCachedPage);
    }

    private static ByteBuffer composePageForBackgroundCompression(final AtlasPacker.Page page,
                                                                  final int pageSize,
                                                                  final RawImageDecoder decoder) {
        final List<AtlasPacker.Placement> placements = page.placements();
        final Map<String, RawRgbaImage> images = new ConcurrentHashMap<>(placements.size() * 2);
        final int concurrency = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        final Semaphore gate = new Semaphore(concurrency);
        final DecodeCounters counters = new DecodeCounters();
        final List<Future<?>> futures = new ArrayList<>(placements.size());
        for (final AtlasPacker.Placement placement : placements) {
            futures.add(VtWorkers.submit(() -> {
                try {
                    gate.acquire();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                try {
                    final RawRgbaImage decoded = decodeFromResource(placement.path(), decoder, counters, null);
                    if (decoded != null) {
                        images.put(placement.path(), decoded);
                    }
                } finally {
                    gate.release();
                }
            }));
        }
        VtWorkers.awaitAll(futures.toArray(new Future[0]));
        if (images.size() != placements.size()) {
            LOGGER.warn("[SSOptimizer] 图集页后台重解码缺少精灵（expected=" + placements.size()
                    + ", actual=" + images.size() + "），放弃本页 BC7 压缩");
            return null;
        }
        return AtlasPagePixels.compose(page, images, pageSize, PADDING);
    }

    private static int resolvePageSize() {
        final GlCapabilitiesProfile caps = RenderThreadExecutorImpl.shared().invokeAndWait(
                () -> GlBackend.lwjgl3().probeCapabilities());
        final int maxTextureSize = caps.maxTextureSize();
        final GlDriverProfile driverProfile = resolveDriverProfile(caps);
        final int driverCap = driverProfile.maxSafeAtlasTextureSize();
        final int pageSize = resolveEffectivePageSize(maxTextureSize, driverCap);
        if (pageSize <= 0) {
            LOGGER.error("[SSOptimizer] Ship/weapon texture atlas disabled: invalid GL_MAX_TEXTURE_SIZE="
                    + maxTextureSize);
            return 0;
        }
        if (pageSize < DESIRED_ATLAS_SIZE) {
            LOGGER.info("[SSOptimizer] Ship/weapon texture atlas page size limited to " + pageSize
                    + " (GL_MAX_TEXTURE_SIZE=" + maxTextureSize
                    + ", driverCap=" + (driverCap == Integer.MAX_VALUE ? "none" : driverCap) + ")");
        }
        return pageSize;
    }

    private static GlDriverProfile resolveDriverProfile(final GlCapabilitiesProfile caps) {
        final GlDriverProfile cached = BridgeSupport.driverProfile();
        if (cached != GlDriverProfile.UNKNOWN) {
            return cached;
        }
        return GlDriverProfile.detect(
                System.getProperty("os.name", ""),
                caps.vendor(),
                caps.renderer(),
                caps.version());
    }

    static int resolveEffectivePageSize(final int maxTextureSize, final int driverSafeLimit) {
        if (maxTextureSize <= 0 || driverSafeLimit <= 0) {
            return 0;
        }
        return Math.min(DESIRED_ATLAS_SIZE, Math.min(maxTextureSize, driverSafeLimit));
    }

    private static Map<String, String> collectSpecSpritePaths(final Set<String> excludedPaths) {
        final Map<String, String> paths = new LinkedHashMap<>();
        for (String hullId : ShipHullSpecStore.getIds()) {
            final ShipHullSpec hullSpec = ShipHullSpecStore.get(hullId);
            if (hullSpec != null && hullSpec.getSpriteSpec() != null) {
                add(paths, hullSpec.getSpriteSpec().getSpriteName(), "h/" + hullId);
            }
        }
        for (String weaponId : WeaponSpecStore.getWeaponSpecIds()) {
            final BaseWeaponSpec spec = WeaponSpecStore.getWeaponSpec(weaponId);
            final String group = "w/" + weaponId;
            add(paths, spec.getTurretSpriteName(), group);
            add(paths, spec.getHardpointSpriteName(), group);
            add(paths, spec.getTurretUnderSpriteName(), group);
            add(paths, spec.getHardpointUnderSpriteName(), group);
            if (spec instanceof ProjectileWeaponSpec projectile) {
                add(paths, projectile.getTurretGlowSpriteName(), group);
                add(paths, projectile.getHardpointGlowSpriteName(), group);
                add(paths, projectile.getTurretGunSpriteName(), group);
                add(paths, projectile.getHardpointGunSpriteName(), group);
                addAnimationFrames(paths, projectile.getTurretSpriteName(), projectile.getNumFrames(), group);
                addAnimationFrames(paths, projectile.getHardpointSpriteName(), projectile.getNumFrames(), group);
            } else if (spec instanceof BeamWeaponSpec beam) {
                add(paths, beam.getTurretGlowSpriteName(), group);
                add(paths, beam.getHardpointGlowSpriteName(), group);
                addAnimationFrames(paths, beam.getTurretSpriteName(), beam.getNumFrames(), group);
                addAnimationFrames(paths, beam.getHardpointSpriteName(), beam.getNumFrames(), group);
            }
        }
        for (String projectileId : WeaponSpecStore.getProjectileSpecIds()) {
            if (WeaponSpecStore.getProjectileSpec(projectileId) instanceof MissileSpec missile) {
                final String group = "m/" + projectileId;
                if (missile.getHullSpec() != null && missile.getHullSpec().getSpriteSpec() != null) {
                    add(paths, missile.getHullSpec().getSpriteSpec().getSpriteName(), group);
                }
                add(paths, missile.getGlowSpriteName(), group);
            }
        }
        // GraphicLib 材质与 settings.json graphics 贴图由裸 UV 消费，必须排除，避免图集页被当作单张贴图采样。
        final int beforeExclude = paths.size();
        paths.keySet().removeAll(excludedPaths);
        if (beforeExclude != paths.size()) {
            LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas: excluded "
                    + (beforeExclude - paths.size()) + " settings.json graphics sprite(s)");
        }
        return paths;
    }

    private static Map<String, String> collectDeltaSpecSpritePaths(final Set<String> excludedPaths,
                                                                   final Set<String> preparedPaths) {
        final Map<String, String> currentPaths = collectSpecSpritePaths(excludedPaths);
        currentPaths.keySet().removeAll(preparedPaths);
        return currentPaths;
    }

    private static Set<String> collectSettingsGraphicsPaths() {
        final JSONObject settings;
        try {
            settings = LoadingUtils.readJSON("data/config/settings.json");
        } catch (IOException | JSONException | RuntimeException e) {
            LOGGER.error("[SSOptimizer] Ship/weapon texture atlas: cannot read settings.json"
                    + " for graphics exclusion, no paths excluded", e);
            return Collections.emptySet();
        }
        return extractGraphicsSpritePaths(settings);
    }

    static Set<String> extractGraphicsSpritePaths(final JSONObject settings) {
        final Set<String> paths = new HashSet<>();
        final JSONObject graphics = settings.optJSONObject("graphics");
        if (graphics == null) {
            return paths;
        }
        final Iterator<String> categories = graphics.keys();
        while (categories.hasNext()) {
            if (graphics.opt(categories.next()) instanceof JSONObject category) {
                final Iterator<String> keys = category.keys();
                while (keys.hasNext()) {
                    final Object value = category.opt(keys.next());
                    if (value instanceof String path) {
                        paths.add(path);
                    } else if (value instanceof JSONArray array) {
                        for (int i = 0; i < array.length(); i++) {
                            final String path = array.optString(i, "");
                            if (!path.isEmpty()) {
                                paths.add(path);
                            }
                        }
                    }
                }
            }
        }
        return paths;
    }

    private static void add(final Map<String, String> paths, final String path, final String group) {
        if (path != null && !path.isEmpty()) {
            paths.putIfAbsent(path, group);
        }
    }

    private static void addAnimationFrames(final Map<String, String> paths, final String baseSprite,
                                           final int numFrames, final String group) {
        if (baseSprite == null || !baseSprite.endsWith("00.png")) {
            return;
        }
        final String base = baseSprite.substring(0, baseSprite.length() - "00.png".length());
        for (int frame = 1; frame < numFrames; frame++) {
            paths.putIfAbsent(String.format("%s%02d.png", base, frame), group);
        }
    }

    private static RawRgbaImage decodeFromResource(final String path,
                                                   final RawImageDecoder decoder,
                                                   final DecodeCounters counters,
                                                   final Map<String, String> sourceHashes) {
        final byte[] encodedBytes;
        try (InputStream stream = ResourceLoader.getInstance().openStream(path)) {
            if (stream == null) {
                counters.missing().incrementAndGet();
                LOGGER.debug("[SSOptimizer] Atlas: image resource missing, skipped: " + path);
                return null;
            }
            encodedBytes = stream.readAllBytes();
        } catch (IOException e) {
            counters.unreadable().incrementAndGet();
            LOGGER.debug("[SSOptimizer] Atlas: image not readable, skipped: " + path + " (" + e.getMessage() + ")");
            return null;
        } catch (RuntimeException e) {
            counters.missing().incrementAndGet();
            LOGGER.debug("[SSOptimizer] Atlas: image resource missing, skipped: " + path + " (" + e.getMessage() + ")");
            return null;
        }

        try {
            final RawRgbaImage image = decoder.decode(path, encodedBytes);
            if (image == null) {
                counters.undecodable().incrementAndGet();
                LOGGER.debug("[SSOptimizer] Atlas: undecodable image skipped: " + path);
            } else if (sourceHashes != null) {
                sourceHashes.put(path, Digests.sha256Hex(encodedBytes));
            }
            return image;
        } catch (IOException e) {
            counters.unreadable().incrementAndGet();
            LOGGER.debug("[SSOptimizer] Atlas: image decode failed, skipped: " + path + " (" + e.getMessage() + ")");
            return null;
        } catch (RuntimeException e) {
            counters.undecodable().incrementAndGet();
            LOGGER.warn("[SSOptimizer] Atlas: unexpected decode error, skipped: " + path, e);
            return null;
        }
    }
}
