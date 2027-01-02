package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.loading.FighterWingSpecStore;
import com.fs.starfarer.loading.ShipHullSpecStore;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.WeaponSpecStore;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.FighterWingSpec;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public final class FactionTagIndexSession implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(FactionTagIndexSession.class);

    private static final List<String> BASE_BP_SINGLETON = List.of("base_bp");

    private static final ThreadLocal<@Nullable FactionTagIndexSession> ACTIVE = new ThreadLocal<>();

    private final @Nullable FactionTagIndexSession previous;

    private boolean closed;
    private boolean shipIndexFailed;
    private boolean weaponIndexFailed;
    private boolean fighterIndexFailed;
    private boolean hullModIndexFailed;

    private @Nullable OrderedTagIndex shipIndex;
    private @Nullable OrderedTagIndex weaponIndex;
    private @Nullable OrderedTagIndex fighterIndex;
    private @Nullable OrderedTagIndex hullModIndex;

    private long buildNanos;

    private FactionTagIndexSession(final @Nullable FactionTagIndexSession previous) {
        this.previous = previous;
    }

    public static FactionTagIndexSession open() {
        final FactionTagIndexSession session = new FactionTagIndexSession(ACTIVE.get());
        ACTIVE.set(session);
        return session;
    }

    public static @Nullable FactionTagIndexSession current() {
        return ACTIVE.get();
    }

    public boolean tryLoadFactionList(final @Nullable JSONObject factionJson,
                                      final @Nullable String sectionKey,
                                      final @Nullable String listKey,
                                      final boolean addBaseBpIfNone,
                                      final SpecStore.@Nullable StringListLoader loader)
            throws JSONException {
        if (closed || factionJson == null || sectionKey == null || listKey == null || loader == null) {
            return false;
        }
        // 只加速 SpecStore 原版内置的 StringListLoader，第三方自定义实现一律放行原版路径。
        if (loader.getClass().getNestHost() != SpecStore.class) {
            return false;
        }
        final OrderedTagIndex index = resolveIndex(listKey);
        if (index == null) {
            return false;
        }

        boolean addedAny = false;
        if (factionJson.has(sectionKey)) {
            final JSONObject section = factionJson.getJSONObject(sectionKey);
            if (section.has("tags")) {
                final JSONArray tagArray = section.getJSONArray("tags");
                final int len = tagArray.length();
                final List<String> tags = new ArrayList<>(len);
                for (int i = 0; i < len; i++) {
                    tags.add(tagArray.getString(i));
                }
                if (index.collectUnionInOrder(tags, loader::add)) {
                    addedAny = true;
                }
            }
            if (section.has(listKey)) {
                final JSONArray explicitArray = section.getJSONArray(listKey);
                final int len = explicitArray.length();
                for (int i = 0; i < len; i++) {
                    loader.add(explicitArray.getString(i));
                    addedAny = true;
                }
            }
        }
        if (!addedAny && addBaseBpIfNone) {
            index.collectUnionInOrder(BASE_BP_SINGLETON, loader::add);
        }
        return true;
    }

    private @Nullable OrderedTagIndex resolveIndex(final String listKey) {
        return switch (listKey) {
            case "hulls" -> getOrBuildShips();
            case "weapons" -> getOrBuildWeapons();
            case "fighters" -> getOrBuildFighters();
            case "hullMods" -> getOrBuildHullMods();
            default -> null;
        };
    }

    private @Nullable OrderedTagIndex getOrBuildShips() {
        if (shipIndex != null || shipIndexFailed) {
            return shipIndex;
        }
        final long start = System.nanoTime();
        final Collection<String> ids = ShipHullSpecStore.getIds();
        final OrderedTagIndex.Builder builder = OrderedTagIndex.builder(ids.size());
        for (final String id : ids) {
            final ShipHullSpec spec = (ShipHullSpec) SpecStore.getSpec(ShipHullSpec.class, id);
            if (spec == null) {
                LOGGER.warn("[SSOptimizer] 派系标签索引检测到缺失 ShipHullSpec (" + id + ")，本次舰船列表放行原版加载");
                shipIndexFailed = true;
                return null;
            }
            builder.add(id, spec.getTags(), false);
        }
        shipIndex = builder.build();
        buildNanos += System.nanoTime() - start;
        return shipIndex;
    }

    private @Nullable OrderedTagIndex getOrBuildWeapons() {
        if (weaponIndex != null || weaponIndexFailed) {
            return weaponIndex;
        }
        final long start = System.nanoTime();
        final Collection<String> ids = WeaponSpecStore.getWeaponSpecIds();
        final OrderedTagIndex.Builder builder = OrderedTagIndex.builder(ids.size());
        for (final String id : ids) {
            final BaseWeaponSpec spec = WeaponSpecStore.getWeaponSpec(id);
            if (spec == null) {
                LOGGER.warn("[SSOptimizer] 派系标签索引检测到缺失 BaseWeaponSpec (" + id + ")，本次武器列表放行原版加载");
                weaponIndexFailed = true;
                return null;
            }
            builder.add(id, spec.getTags(), false);
        }
        weaponIndex = builder.build();
        buildNanos += System.nanoTime() - start;
        return weaponIndex;
    }

    private @Nullable OrderedTagIndex getOrBuildFighters() {
        if (fighterIndex != null || fighterIndexFailed) {
            return fighterIndex;
        }
        final long start = System.nanoTime();
        final Collection<String> ids = FighterWingSpecStore.getFighterWingIds();
        final OrderedTagIndex.Builder builder = OrderedTagIndex.builder(ids.size());
        for (final String id : ids) {
            final FighterWingSpec spec = (FighterWingSpec) SpecStore.getSpec(FighterWingSpec.class, id);
            if (spec == null) {
                LOGGER.warn("[SSOptimizer] 派系标签索引检测到缺失 FighterWingSpec (" + id + ")，本次战机列表放行原版加载");
                fighterIndexFailed = true;
                return null;
            }
            builder.add(id, spec.getTags(), false);
        }
        fighterIndex = builder.build();
        buildNanos += System.nanoTime() - start;
        return fighterIndex;
    }

    private @Nullable OrderedTagIndex getOrBuildHullMods() {
        if (hullModIndex != null || hullModIndexFailed) {
            return hullModIndex;
        }
        final long start = System.nanoTime();
        final Collection<String> ids = SpecStore.getSpecIds(HullModSpec.class);
        final OrderedTagIndex.Builder builder = OrderedTagIndex.builder(ids.size());
        for (final String id : ids) {
            final HullModSpec spec = (HullModSpec) SpecStore.getSpec(HullModSpec.class, id);
            if (spec == null) {
                LOGGER.warn("[SSOptimizer] 派系标签索引检测到缺失 HullModSpec (" + id + ")，本次船插列表放行原版加载");
                hullModIndexFailed = true;
                return null;
            }
            builder.add(id, spec.getTags(), spec.isAlwaysUnlocked());
        }
        hullModIndex = builder.build();
        buildNanos += System.nanoTime() - start;
        return hullModIndex;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (previous == null) {
            ACTIVE.remove();
        } else {
            ACTIVE.set(previous);
        }
        if (buildNanos > 0L) {
            LOGGER.debug("[SSOptimizer] Faction tag index built in " + (buildNanos / 1_000_000L) + "ms"
                    + " (ships=" + (shipIndex != null ? shipIndex.entryCount() : 0)
                    + ", weapons=" + (weaponIndex != null ? weaponIndex.entryCount() : 0)
                    + ", fighters=" + (fighterIndex != null ? fighterIndex.entryCount() : 0)
                    + ", hullMods=" + (hullModIndex != null ? hullModIndex.entryCount() : 0) + ")");
        }
        shipIndex = null;
        weaponIndex = null;
        fighterIndex = null;
        hullModIndex = null;
    }

}
