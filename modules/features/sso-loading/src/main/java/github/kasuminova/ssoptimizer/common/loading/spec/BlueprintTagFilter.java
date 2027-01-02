package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

public final class BlueprintTagFilter {

    private static final Comparator<WeaponSpecAPI>   WEAPON_SIZE_DESC = Comparator.comparingInt((WeaponSpecAPI spec) -> spec.getSize().ordinal())
            .reversed();
    private static final Comparator<ShipHullSpecAPI> SHIP_SIZE_DESC   = Comparator
            .comparingInt((ShipHullSpecAPI spec) -> spec.getHullSize().ordinal()).reversed();

    private static final ThreadLocal<@Nullable Session> ACTIVE_SESSION = new ThreadLocal<>();

    private BlueprintTagFilter() {
    }

    public static Session openCodexSession() {
        final Session session = new Session(ACTIVE_SESSION.get());
        ACTIVE_SESSION.set(session);
        return session;
    }

    public static List<String> getWeaponIds(final @Nullable Set<String> tags) {
        final Session session = ACTIVE_SESSION.get();
        if (session != null && !session.closed) {
            return session.getWeaponIndex().queryIds(tags, false);
        }
        return filterIds(
                Global.getSettings().getAllWeaponSpecs(),
                tags,
                false,
                WeaponSpecAPI::hasTag,
                WEAPON_SIZE_DESC,
                WeaponSpecAPI::getWeaponId
        );
    }

    public static List<String> getShipIds(final @Nullable Set<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return new ArrayList<>(0);
        }
        final Session session = ACTIVE_SESSION.get();
        if (session != null && !session.closed) {
            return session.getShipIndex().queryIds(tags, true);
        }
        return filterIds(
                Global.getSettings().getAllShipHullSpecs(),
                tags,
                true,
                ShipHullSpecAPI::hasTag,
                SHIP_SIZE_DESC,
                ShipHullSpecAPI::getHullId
        );
    }

    public static List<String> getWingIds(final @Nullable Set<String> tags) {
        final Session session = ACTIVE_SESSION.get();
        if (session != null && !session.closed) {
            return session.getWingIndex().queryIds(tags, false);
        }
        return filterIds(
                Global.getSettings().getAllFighterWingSpecs(),
                tags,
                false,
                FighterWingSpecAPI::hasTag,
                null,
                FighterWingSpecAPI::getId
        );
    }

    public static <T> List<String> filterIds(final List<T> specs,
                                             final @Nullable Set<String> tags,
                                             final boolean emptyTagsReturnsEmpty,
                                             final BiPredicate<T, String> hasTag,
                                             final @Nullable Comparator<T> comparator,
                                             final Function<T, String> idExtractor) {
        if (tags == null || tags.isEmpty()) {
            if (emptyTagsReturnsEmpty) {
                return new ArrayList<>(0);
            }
            final List<T> ordered;
            if (comparator != null && specs.size() > 1) {
                ordered = new ArrayList<>(specs);
                ordered.sort(comparator);
            } else {
                ordered = specs;
            }
            final List<String> result = new ArrayList<>(ordered.size());
            for (final T spec : ordered) {
                result.add(idExtractor.apply(spec));
            }
            return result;
        }

        final ParsedTagQuery query = ParsedTagQuery.parse(tags);
        final String[] required = query.required;
        final String[] excluded = query.excluded;
        final List<T> matched = new ArrayList<>();
        for (final T spec : specs) {
            if (matchesAll(spec, required, excluded, hasTag)) {
                matched.add(spec);
            }
        }

        if (comparator != null && matched.size() > 1) {
            matched.sort(comparator);
        }

        final List<String> result = new ArrayList<>(matched.size());
        for (int i = 0; i < matched.size(); i++) {
            result.add(idExtractor.apply(matched.get(i)));
        }
        return result;
    }

    private static <T> boolean matchesAll(final T spec,
                                          final String[] required,
                                          final String[] excluded,
                                          final BiPredicate<T, String> hasTag) {
        for (final String tag : required) {
            if (!hasTag.test(spec, tag)) {
                return false;
            }
        }
        return matchesExcluded(spec, excluded, hasTag);
    }

    private static <T> boolean matchesRemainingRequired(final T spec,
                                                        final String[] required,
                                                        final int skipIndex,
                                                        final BiPredicate<T, String> hasTag) {
        for (int i = 0; i < required.length; i++) {
            if (i != skipIndex && !hasTag.test(spec, required[i])) {
                return false;
            }
        }
        return true;
    }

    private static <T> boolean matchesExcluded(final T spec,
                                               final String[] excluded,
                                               final BiPredicate<T, String> hasTag) {
        for (final String tag : excluded) {
            if (hasTag.test(spec, tag)) {
                return false;
            }
        }
        return true;
    }

    static final class ParsedTagQuery {

        private static final String[] EMPTY = new String[0];

        final String[] required;
        final String[] excluded;

        private ParsedTagQuery(final String[] required, final String[] excluded) {
            this.required = required;
            this.excluded = excluded;
        }

        static ParsedTagQuery parse(final Set<String> tags) {
            final int total = tags.size();
            final String[] reqBuf = new String[total];
            final String[] exclBuf = new String[total];
            int reqCount = 0;
            int exclCount = 0;
            for (final String tag : tags) {
                if (tag.startsWith("!")) {
                    exclBuf[exclCount++] = tag.substring(1);
                } else {
                    reqBuf[reqCount++] = tag;
                }
            }
            final String[] req = reqCount == 0
                    ? EMPTY
                    : (reqCount == total ? reqBuf : Arrays.copyOf(reqBuf, reqCount));
            final String[] excl = exclCount == 0
                    ? EMPTY
                    : (exclCount == total ? exclBuf : Arrays.copyOf(exclBuf, exclCount));
            return new ParsedTagQuery(req, excl);
        }

    }

    public static final class TagIndex<T> {

        private final List<T>      orderedSpecs;
        private final List<String> orderedIds;

        private final Map<String, List<T>> byTag;

        private final BiPredicate<T, String> hasTag;
        private final Function<T, String>    idExtractor;

        public TagIndex(final List<T> specs,
                        final @Nullable Comparator<T> comparator,
                        final Function<T, Set<String>> tagsExtractor,
                        final BiPredicate<T, String> hasTag,
                        final Function<T, String> idExtractor) {
            final List<T> copy = new ArrayList<>(specs);
            if (comparator != null && copy.size() > 1) {
                copy.sort(comparator);
            }
            this.orderedSpecs = copy;
            this.orderedIds = new ArrayList<>(copy.size());
            this.byTag = new HashMap<>(Math.max(16, copy.size() / 2));
            this.hasTag = hasTag;
            this.idExtractor = idExtractor;

            for (int i = 0; i < copy.size(); i++) {
                final T spec = copy.get(i);
                this.orderedIds.add(idExtractor.apply(spec));
                final Set<String> specTags = tagsExtractor.apply(spec);
                if (specTags == null || specTags.isEmpty()) {
                    continue;
                }
                for (final String tag : specTags) {
                    final List<T> bucket = this.byTag.computeIfAbsent(tag, ignored -> new ArrayList<>(4));
                    if (bucket.isEmpty() || bucket.get(bucket.size() - 1) != spec) {
                        bucket.add(spec);
                    }
                }
            }
        }

        public List<String> queryIds(final @Nullable Set<String> tags, final boolean emptyTagsReturnsEmpty) {
            if (tags == null || tags.isEmpty()) {
                return emptyTagsReturnsEmpty ? new ArrayList<>(0) : new ArrayList<>(orderedIds);
            }

            final ParsedTagQuery query = ParsedTagQuery.parse(tags);
            final String[] required = query.required;
            final String[] excluded = query.excluded;

            if (required.length == 0) {
                final List<String> result = new ArrayList<>();
                for (int i = 0; i < orderedSpecs.size(); i++) {
                    final T spec = orderedSpecs.get(i);
                    if (matchesExcluded(spec, excluded, hasTag)) {
                        result.add(idExtractor.apply(spec));
                    }
                }
                return result;
            }

            List<T> smallest = null;
            int smallestIdx = -1;
            for (int i = 0; i < required.length; i++) {
                final List<T> bucket = byTag.get(required[i]);
                if (bucket == null || bucket.isEmpty()) {
                    return new ArrayList<>(0);
                }
                if (smallest == null || bucket.size() < smallest.size()) {
                    smallest = bucket;
                    smallestIdx = i;
                }
            }

            if (smallest == null) {
                return new ArrayList<>(0);
            }
            final List<String> result = new ArrayList<>(smallest.size());
            if (required.length == 1 && excluded.length == 0) {
                for (int i = 0; i < smallest.size(); i++) {
                    result.add(idExtractor.apply(smallest.get(i)));
                }
                return result;
            }

            for (int i = 0; i < smallest.size(); i++) {
                final T spec = smallest.get(i);
                if (matchesRemainingRequired(spec, required, smallestIdx, hasTag)
                        && matchesExcluded(spec, excluded, hasTag)) {
                    result.add(idExtractor.apply(spec));
                }
            }
            return result;
        }

    }

    /**
     * 仅限单线程顺序扫描期间使用（如 {@code CodexDataV2.linkRelatedEntries()}），
     * 退出 {@link #close()} 时恢复上一层会话并清空全部索引引用。
     */
    public static final class Session implements AutoCloseable {

        private final @Nullable Session previous;

        private boolean closed;

        private @Nullable TagIndex<ShipHullSpecAPI>    shipIndex;
        private @Nullable TagIndex<WeaponSpecAPI>      weaponIndex;
        private @Nullable TagIndex<FighterWingSpecAPI> wingIndex;

        private Session(final @Nullable Session previous) {
            this.previous = previous;
        }

        private TagIndex<ShipHullSpecAPI> getShipIndex() {
            TagIndex<ShipHullSpecAPI> index = shipIndex;
            if (index == null) {
                index = new TagIndex<>(
                        Global.getSettings().getAllShipHullSpecs(),
                        SHIP_SIZE_DESC,
                        ShipHullSpecAPI::getTags,
                        ShipHullSpecAPI::hasTag,
                        ShipHullSpecAPI::getHullId
                );
                shipIndex = index;
            }
            return index;
        }

        private TagIndex<WeaponSpecAPI> getWeaponIndex() {
            TagIndex<WeaponSpecAPI> index = weaponIndex;
            if (index == null) {
                index = new TagIndex<>(
                        Global.getSettings().getAllWeaponSpecs(),
                        WEAPON_SIZE_DESC,
                        WeaponSpecAPI::getTags,
                        WeaponSpecAPI::hasTag,
                        WeaponSpecAPI::getWeaponId
                );
                weaponIndex = index;
            }
            return index;
        }

        private TagIndex<FighterWingSpecAPI> getWingIndex() {
            TagIndex<FighterWingSpecAPI> index = wingIndex;
            if (index == null) {
                index = new TagIndex<>(
                        Global.getSettings().getAllFighterWingSpecs(),
                        null,
                        FighterWingSpecAPI::getTags,
                        FighterWingSpecAPI::hasTag,
                        FighterWingSpecAPI::getId
                );
                wingIndex = index;
            }
            return index;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (previous == null) {
                ACTIVE_SESSION.remove();
            } else {
                ACTIVE_SESSION.set(previous);
            }
            shipIndex = null;
            weaponIndex = null;
            wingIndex = null;
        }

    }

}
