package github.kasuminova.ssoptimizer.common.campaign;

import org.jspecify.annotations.Nullable;

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 维护星系/超空间实体的标签倒排索引，将 {@code getEntitiesWithTag} 从全实体线性扫描降至桶内查询。
 * 非受管实体类型保留在 {@code unindexedEntities} 中并在查询时补扫，保证不漏检。
 */
public final class LocationTagIndex<T> {

    private final Map<String, LinkedHashSet<T>> byTag = new HashMap<>();

    private final Set<T>           indexedEntities   = Collections.newSetFromMap(new IdentityHashMap<>());
    private final LinkedHashSet<T> unindexedEntities = new LinkedHashSet<>();

    private boolean initialized;

    public boolean isInitialized() {
        return initialized;
    }

    public void reset() {
        byTag.clear();
        indexedEntities.clear();
        unindexedEntities.clear();
        initialized = false;
    }

    public void initialize(final @Nullable Collection<? extends @Nullable T> entities,
                           final Predicate<? super T> isManaged,
                           final Function<? super T, ? extends @Nullable Collection<? extends @Nullable String>> tagExtractor) {
        byTag.clear();
        indexedEntities.clear();
        unindexedEntities.clear();
        initialized = true;
        if (entities == null) {
            return;
        }
        for (final T entity : entities) {
            if (entity == null) {
                continue;
            }
            addEntityInternal(entity, isManaged.test(entity), tagExtractor);
        }
    }

    public void onEntityAdded(final @Nullable T entity,
                              final boolean managed,
                              final Function<? super T, ? extends @Nullable Collection<? extends @Nullable String>> tagExtractor) {
        if (!initialized || entity == null) {
            return;
        }
        addEntityInternal(entity, managed, tagExtractor);
    }

    public void onEntityRemoved(final @Nullable T entity,
                                final @Nullable Collection<? extends @Nullable String> currentTags) {
        if (!initialized || entity == null) {
            return;
        }
        if (indexedEntities.remove(entity)) {
            if (currentTags != null) {
                for (final String tag : currentTags) {
                    removeFromBucket(tag, entity);
                }
            }
        } else {
            unindexedEntities.remove(entity);
        }
    }

    public void onTagAdded(final @Nullable T entity, final @Nullable String tag) {
        if (!initialized || entity == null || tag == null || !indexedEntities.contains(entity)) {
            return;
        }
        addToBucket(tag, entity);
    }

    public void onTagRemoved(final @Nullable T entity, final @Nullable String tag) {
        if (!initialized || entity == null || tag == null || !indexedEntities.contains(entity)) {
            return;
        }
        removeFromBucket(tag, entity);
    }

    public void onTagsCleared(final @Nullable T entity, final @Nullable Collection<? extends @Nullable String> previousTags) {
        if (!initialized || entity == null || previousTags == null || !indexedEntities.contains(entity)) {
            return;
        }
        for (final String tag : previousTags) {
            removeFromBucket(tag, entity);
        }
    }

    public List<T> query(final @Nullable String tag, final BiPredicate<? super T, String> unindexedHasTag) {
        if (tag == null) {
            return new ArrayList<>(0);
        }
        final LinkedHashSet<T> bucket = byTag.get(tag);
        final int initialCap = (bucket == null ? 0 : bucket.size()) + unindexedEntities.size();
        if (initialCap == 0) {
            return new ArrayList<>(0);
        }
        final List<T> result = new ArrayList<>(initialCap);
        if (bucket != null) {
            result.addAll(bucket);
        }
        if (!unindexedEntities.isEmpty()) {
            for (final T entity : unindexedEntities) {
                if (unindexedHasTag.test(entity, tag)) {
                    result.add(entity);
                }
            }
        }
        return result;
    }

    private void addEntityInternal(final T entity,
                                   final boolean managed,
                                   final Function<? super T, ? extends @Nullable Collection<? extends @Nullable String>> tagExtractor) {
        if (managed) {
            if (indexedEntities.add(entity)) {
                final Collection<? extends @Nullable String> tags = tagExtractor.apply(entity);
                if (tags != null) {
                    for (final String tag : tags) {
                        if (tag != null) {
                            addToBucket(tag, entity);
                        }
                    }
                }
            }
        } else {
            unindexedEntities.add(entity);
        }
    }

    private void addToBucket(final String tag, final T entity) {
        LinkedHashSet<T> bucket = byTag.get(tag);
        if (bucket == null) {
            bucket = new LinkedHashSet<>(4);
            byTag.put(tag, bucket);
        }
        bucket.add(entity);
    }

    private void removeFromBucket(final @Nullable String tag, final T entity) {
        if (tag == null) {
            return;
        }
        final LinkedHashSet<T> bucket = byTag.get(tag);
        if (bucket == null) {
            return;
        }
        bucket.remove(entity);
        if (bucket.isEmpty()) {
            byTag.remove(tag);
        }
    }

    /**
     * 实体标签集的瞬态包装视图：底层仍保持原版 {@link java.util.HashSet} 以便 XStream 原样持久化，
     * 外部直接通过 {@code getTags()} 增删时同步通知所属位置索引。
     */
    public static final class TagSetView extends AbstractSet<String> {

        private final Set<String>     backing;
        private final TagMutationSink sink;

        public TagSetView(final Set<String> backing, final TagMutationSink sink) {
            this.backing = backing;
            this.sink = sink;
        }

        public Set<String> backing() {
            return backing;
        }

        @Override
        public int size() {
            return backing.size();
        }

        @Override
        public boolean contains(final @Nullable Object o) {
            return backing.contains(o);
        }

        @Override
        public boolean add(final String tag) {
            final boolean added = backing.add(tag);
            if (added) {
                sink.onTagAdded(tag);
            }
            return added;
        }

        @Override
        public boolean remove(final @Nullable Object o) {
            final boolean removed = backing.remove(o);
            if (removed && o instanceof String tag) {
                sink.onTagRemoved(tag);
            }
            return removed;
        }

        @Override
        public void clear() {
            if (backing.isEmpty()) {
                return;
            }
            sink.onTagsCleared(backing);
            backing.clear();
        }

        @Override
        public Iterator<String> iterator() {
            final Iterator<String> delegate = backing.iterator();
            return new Iterator<>() {

                private @Nullable String lastReturned;

                @Override
                public boolean hasNext() {
                    return delegate.hasNext();
                }

                @Override
                public String next() {
                    final String next = delegate.next();
                    lastReturned = next;
                    return next;
                }

                @Override
                public void remove() {
                    delegate.remove();
                    if (lastReturned != null) {
                        sink.onTagRemoved(lastReturned);
                        lastReturned = null;
                    }
                }

            };
        }

    }

    public interface TagMutationSink {

        void onTagAdded(String tag);

        void onTagRemoved(String tag);

        void onTagsCleared(Collection<String> previousTags);

    }

}
