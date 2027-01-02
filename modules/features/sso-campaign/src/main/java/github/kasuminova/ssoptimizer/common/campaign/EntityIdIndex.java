package github.kasuminova.ssoptimizer.common.campaign;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

public final class EntityIdIndex<T> {

    private final BucketMap<T> exact = new BucketMap<>();
    private final BucketMap<T> lower = new BucketMap<>();

    private Set<T> unmanaged;

    public void clear() {
        exact.clear();
        lower.clear();
        if (unmanaged != null) {
            unmanaged.clear();
        }
    }

    public void put(final String id, final T entity, final boolean managed) {
        if (entity == null) {
            return;
        }
        if (!managed) {
            if (unmanaged == null) {
                unmanaged = Collections.newSetFromMap(new IdentityHashMap<>());
            }
            unmanaged.add(entity);
            return;
        }
        if (id == null) {
            return;
        }
        exact.put(id, entity);
        lower.put(fold(id), entity);
    }

    public void putAll(final Collection<? extends T> entities,
                       final Predicate<? super T> isManaged,
                       final Function<? super T, String> idExtractor) {
        if (entities == null) {
            return;
        }
        for (final T entity : entities) {
            if (entity == null) {
                continue;
            }
            final boolean managed = isManaged.test(entity);
            put(managed ? idExtractor.apply(entity) : null, entity, managed);
        }
    }

    public void remove(final String id, final T entity) {
        if (entity == null) {
            return;
        }
        if (unmanaged != null && unmanaged.remove(entity)) {
            return;
        }
        if (id == null) {
            return;
        }
        exact.remove(id, entity);
        lower.remove(fold(id), entity);
    }

    public void rename(final T entity, final String oldId, final String newId) {
        if (entity == null || Objects.equals(oldId, newId)) {
            return;
        }
        if (unmanaged != null && unmanaged.contains(entity)) {
            return;
        }
        if (oldId != null) {
            exact.remove(oldId, entity);
            lower.remove(fold(oldId), entity);
        }
        if (newId != null) {
            exact.put(newId, entity);
            lower.put(fold(newId), entity);
        }
    }

    public T getExact(final String id) {
        return id == null ? null : exact.get(id);
    }

    public static <T> void syncExactMapOnRemove(final EntityIdIndex<T> index,
                                                final Map<String, T> exactMap,
                                                final String id,
                                                final T entity) {
        if (exactMap == null || id == null || entity == null) {
            return;
        }
        exactMap.remove(id, entity);
        if (index != null) {
            final T remaining = index.getExact(id);
            if (remaining != null) {
                exactMap.put(id, remaining);
            }
        }
    }

    public static <T> void syncExactMapOnRename(final EntityIdIndex<T> index,
                                                final Map<String, T> exactMap,
                                                final T entity,
                                                final String oldId,
                                                final String newId) {
        if (exactMap == null || entity == null || Objects.equals(oldId, newId)) {
            return;
        }
        if (oldId != null) {
            syncExactMapOnRemove(index, exactMap, oldId, entity);
        }
        if (newId != null) {
            exactMap.put(newId, entity);
        }
    }

    public T get(final String id, final Function<? super T, String> unmanagedIdExtractor) {
        if (id == null) {
            return null;
        }
        T hit = exact.get(id);
        if (hit != null) {
            return hit;
        }
        final String folded = fold(id);
        hit = lower.get(folded);
        if (hit != null) {
            return hit;
        }
        if (unmanaged != null && !unmanaged.isEmpty()) {
            for (final T candidate : unmanaged) {
                final String candidateId = unmanagedIdExtractor.apply(candidate);
                if (candidateId != null && fold(candidateId).equals(folded)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static String fold(final String id) {
        return id.toLowerCase(Locale.ROOT);
    }

    private static final class BucketMap<T> {

        private final Map<String, T>      primary = new HashMap<>();
        private Map<String, ArrayList<T>> overflow;

        T get(final String key) {
            return primary.get(key);
        }

        void put(final String key, final T entity) {
            final T current = primary.get(key);
            if (current == null) {
                primary.put(key, entity);
                return;
            }
            if (current == entity) {
                return;
            }
            if (overflow == null) {
                overflow = new HashMap<>(4);
            }
            ArrayList<T> bucket = overflow.get(key);
            if (bucket == null) {
                bucket = new ArrayList<>(2);
                bucket.add(current);
                overflow.put(key, bucket);
            } else {
                removeIdentity(bucket, entity);
            }
            bucket.add(entity);
            primary.put(key, entity);
        }

        void remove(final String key, final T entity) {
            if (overflow != null) {
                final ArrayList<T> bucket = overflow.get(key);
                if (bucket != null) {
                    removeIdentity(bucket, entity);
                    if (bucket.isEmpty()) {
                        overflow.remove(key);
                        primary.remove(key);
                    } else {
                        primary.put(key, bucket.get(bucket.size() - 1));
                        if (bucket.size() == 1) {
                            overflow.remove(key);
                        }
                    }
                    return;
                }
            }
            if (primary.get(key) == entity) {
                primary.remove(key);
            }
        }

        void clear() {
            primary.clear();
            if (overflow != null) {
                overflow.clear();
            }
        }

        private static <T> void removeIdentity(final ArrayList<T> list, final T target) {
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i) == target) {
                    list.remove(i);
                    return;
                }
            }
        }

    }

}
