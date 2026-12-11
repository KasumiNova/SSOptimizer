package github.kasuminova.ssoptimizer.common.render.atlas;

import com.fs.starfarer.loading.LoadingUtils;
import com.fs.starfarer.loading.ShipHullSpecStore;
import com.fs.starfarer.loading.WeaponSpecStore;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.BeamWeaponSpec;
import com.fs.starfarer.loading.specs.MissileSpec;
import com.fs.starfarer.loading.specs.ProjectileWeaponSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.api.loading.WeaponAtlasTextureUpload;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.concurrent.VtWorkers;
import github.kasuminova.ssoptimizer.common.loading.LazyTextureManager;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

public final class ShipWeaponAtlas {
    public static final String ENABLED_PROPERTY = "ssoptimizer.atlas.shipweapon";
    public static final String DUMP_DIR_PROPERTY = "ssoptimizer.atlas.shipweapon.dumpdir";
    private static final String PARALLEL_COMPOSE_PROPERTY = "ssoptimizer.atlas.shipweapon.parallelCompose";

    private static final Logger LOGGER = Logger.getLogger(ShipWeaponAtlas.class);

    private static final boolean ENABLED = Boolean.parseBoolean(
            System.getProperty(ENABLED_PROPERTY, "true"));
    private static final int DESIRED_ATLAS_SIZE = 8192;
    private static final int PADDING = 16;

    private static volatile Map<String, Region> regions = Map.of();
    private static volatile boolean built = false;

    public record Region(int textureId, int atlasSize, int x, int y) {
    }

    private ShipWeaponAtlas() {
    }

    public static Region lookup(final String texturePath) {
        return texturePath == null ? null : regions.get(texturePath);
    }

    /** 由加载线程调用，纹理操作按当前渲染模式执行。 */
    public static void build() {
        if (built) {
            return;
        }
        built = true;
        if (!ENABLED) {
            LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas disabled via -D" + ENABLED_PROPERTY + "=false");
            return;
        }
        if (LazyTextureManager.isOriginalLazyModeEnabled()) {
            LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas skipped: original lazy loading mode "
                    + "has no texture metadata at setTexture time");
            return;
        }

        final long startNanos = System.nanoTime();
        final Map<String, String> pathAffinity = collectSpritePaths();
        final Map<String, BufferedImage> images = decodeAll(pathAffinity.keySet());
        if (images.isEmpty()) {
            LOGGER.warn("[SSOptimizer] Ship/weapon texture atlas: no sprite decoded, atlas disabled");
            return;
        }

        final List<AtlasPacker.Entry> entries = new ArrayList<>(images.size());
        images.forEach((path, image) -> entries.add(
                new AtlasPacker.Entry(path, image.getWidth(), image.getHeight(),
                        pathAffinity.getOrDefault(path, ""))));
        final int pageSize = resolvePageSize();
        final AtlasPacker.Result packed = AtlasPacker.pack(entries, pageSize, PADDING);
        final Path dumpDir = resolveDumpDir();
        final List<AtlasPacker.Page> pages = packed.pages();
        final Map<String, Region> readyRegions = new HashMap<>(images.size());
        final boolean parallel = Runtime.getRuntime().availableProcessors() > 1
                && Boolean.parseBoolean(System.getProperty(PARALLEL_COMPOSE_PROPERTY, "true"));
        final WeaponAtlasTextureUpload textureUpload = ServiceRegistry.require(WeaponAtlasTextureUpload.class);
        final int[] textureIds = new int[pages.size()];
        int regionCount = 0;
        long contentArea = 0L;
        long cellArea = 0L;
        Future<BufferedImage> prepared = null;
        try {
            for (int i = 0; i < pages.size(); i++) {
                final AtlasPacker.Page page = pages.get(i);
                final ByteBuffer pixels = prepareUpload(page, images, pageSize, dumpDir, prepared);
                prepared = null;
                if (parallel && i + 1 < pages.size()) {
                    final AtlasPacker.Page nextPage = pages.get(i + 1);
                    prepared = VtWorkers.submit(() -> composePage(nextPage, images, pageSize, dumpDir));
                }
                final int textureId = textureUpload.upload(pageSize, pixels);
                textureIds[i] = textureId;
                LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas page " + page.index()
                        + " uploaded: textureId=" + textureId + " regions=" + page.placements().size());
                for (AtlasPacker.Placement placement : page.placements()) {
                    readyRegions.put(placement.path(), new Region(
                            textureId, pageSize, placement.x(), pageSize - placement.y() - placement.height()));
                    regionCount++;
                    contentArea += (long) placement.width() * placement.height();
                    cellArea += (long) (placement.width() + PADDING * 2) * (placement.height() + PADDING * 2);
                }
            }
            regions = Collections.unmodifiableMap(readyRegions);
        } catch (RuntimeException | Error failure) {
            if (prepared != null) {
                prepared.cancel(true);
            }
            try {
                textureUpload.delete(textureIds);
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != failure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
        images.clear();

        final double totalArea = (double) packed.pages().size() * pageSize * pageSize;
        LOGGER.debug(String.format(
                "[SSOptimizer] Ship/weapon texture atlas built: %d regions in %d page(s) of %d², %d skipped (oversize),"
                        + " fill=%.1f%% (cell), content=%.1f%%, %d ms",
                regionCount, packed.pages().size(), pageSize, packed.skipped().size(),
                cellArea / totalArea * 100.0, contentArea / totalArea * 100.0,
                (System.nanoTime() - startNanos) / 1_000_000L));
    }

    private static java.nio.file.Path resolveDumpDir() {
        final String configured = System.getProperty(DUMP_DIR_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return null;
        }
        return java.nio.file.Paths.get(configured.trim());
    }

    private static int resolvePageSize() {
        final int maxTextureSize = GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
        final int pageSize = Math.min(DESIRED_ATLAS_SIZE, maxTextureSize);
        if (pageSize < DESIRED_ATLAS_SIZE) {
            LOGGER.warn("[SSOptimizer] Ship/weapon texture atlas: GL_MAX_TEXTURE_SIZE=" + maxTextureSize
                    + ", page size limited to " + pageSize);
        }
        return pageSize;
    }

    private static Map<String, String> collectSpritePaths() {
        final Map<String, String> paths = new java.util.LinkedHashMap<>();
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
        final Set<String> settingsGraphics = collectSettingsGraphicsPaths();
        final int beforeExclude = paths.size();
        paths.keySet().removeAll(settingsGraphics);
        if (beforeExclude != paths.size()) {
            LOGGER.debug("[SSOptimizer] Ship/weapon texture atlas: excluded "
                    + (beforeExclude - paths.size()) + " settings.json graphics sprite(s)");
        }
        return paths;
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

    private static Map<String, BufferedImage> decodeAll(final Set<String> paths) {
        final Map<String, BufferedImage> images = new ConcurrentHashMap<>();
        final Semaphore gate = new Semaphore(Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors())));
        final AtomicInteger missingCount = new AtomicInteger();
        final AtomicInteger unreadableCount = new AtomicInteger();
        final AtomicInteger undecodableCount = new AtomicInteger();
        final List<Future<?>> futures = new ArrayList<>(paths.size());
        for (String path : paths) {
            futures.add(VtWorkers.submit(() -> {
                try {
                    gate.acquire();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("[SSOptimizer] Atlas decode interrupted", e);
                }
                try {
                    final BufferedImage image = decode(path, missingCount, unreadableCount, undecodableCount);
                    if (image != null) {
                        images.put(path, image);
                    }
                } finally {
                    gate.release();
                }
            }));
        }
        VtWorkers.awaitAll(futures.toArray(new Future[0]));
        final int missing = missingCount.get();
        final int unreadable = unreadableCount.get();
        final int undecodable = undecodableCount.get();
        final int totalSkipped = missing + unreadable + undecodable;
        if (totalSkipped > 0) {
            LOGGER.warn("[SSOptimizer] Ship/weapon texture atlas skipped " + totalSkipped
                    + " sprite(s) (missing=" + missing
                    + ", unreadable=" + unreadable
                    + ", undecodable=" + undecodable + ")");
        }
        return images;
    }

    private static BufferedImage decode(final String path,
                                        final AtomicInteger missingCount,
                                        final AtomicInteger unreadableCount,
                                        final AtomicInteger undecodableCount) {
        try (InputStream stream = ResourceLoader.getInstance().openStream(path)) {
            final BufferedImage image = ImageIO.read(stream);
            if (image == null) {
                undecodableCount.incrementAndGet();
                LOGGER.debug("[SSOptimizer] Atlas: undecodable image skipped: " + path);
            }
            return image;
        } catch (IOException e) {
            unreadableCount.incrementAndGet();
            LOGGER.debug("[SSOptimizer] Atlas: image not readable, skipped: " + path + " (" + e.getMessage() + ")");
            return null;
        } catch (RuntimeException e) {
            missingCount.incrementAndGet();
            LOGGER.debug("[SSOptimizer] Atlas: image resource missing, skipped: " + path + " (" + e.getMessage() + ")");
            return null;
        }
    }

    private static ByteBuffer prepareUpload(final AtlasPacker.Page page, final Map<String, BufferedImage> images,
                                            final int pageSize, final Path dumpDir, final Future<BufferedImage> prepared) {
        final BufferedImage atlas = prepared == null ? composePage(page, images, pageSize, dumpDir) : awaitPage(prepared);
        return AtlasPagePixels.encode(atlas, page.placements(), PADDING);
    }

    private static BufferedImage composePage(final AtlasPacker.Page page, final Map<String, BufferedImage> images,
                                             final int pageSize, final Path dumpDir) {
        final BufferedImage atlas = AtlasPagePixels.compose(page, images, pageSize, PADDING);
        dumpPage(atlas, dumpDir, page.index());
        return atlas;
    }

    private static BufferedImage awaitPage(final Future<BufferedImage> prepared) {
        try {
            return prepared.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("[SSOptimizer] Atlas page composition interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("[SSOptimizer] Atlas page composition failed", e.getCause());
        }
    }

    private static void dumpPage(final BufferedImage atlasImage, final Path dumpDir,
                                 final int pageIndex) {
        if (dumpDir == null) {
            return;
        }
        try {
            java.nio.file.Files.createDirectories(dumpDir);
            final java.nio.file.Path file = dumpDir.resolve(String.format("atlas-page-%02d.png", pageIndex));
            ImageIO.write(atlasImage, "PNG", file.toFile());
        } catch (IOException e) {
            LOGGER.error("[SSOptimizer] Ship/weapon texture atlas: failed to dump page " + pageIndex
                    + " to " + dumpDir, e);
        }
    }
}
