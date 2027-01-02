package github.kasuminova.ssoptimizer.common.loading.spec;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 对多个查询标签求并集时，按条目注册时的原始序号严格升序去重输出，保证与全表线性扫描逐项一致。
 */
public final class OrderedTagIndex {

    private static final int[] EMPTY_INTS = new int[0];

    private final String[]           orderedIds;
    private final Map<String, int[]> tagToOrdinals;

    private final int[] alwaysMatchedOrdinals;

    private OrderedTagIndex(final String[] orderedIds,
                            final Map<String, int[]> tagToOrdinals,
                            final int[] alwaysMatchedOrdinals) {
        this.orderedIds = orderedIds;
        this.tagToOrdinals = tagToOrdinals;
        this.alwaysMatchedOrdinals = alwaysMatchedOrdinals;
    }

    public static Builder builder(final int expectedEntries) {
        return new Builder(expectedEntries);
    }

    public static OrderedTagIndex build(final Collection<String> orderedIdCollection,
                                        final Function<String, ? extends @Nullable Collection<String>> tagExtractor,
                                        final @Nullable Predicate<String> alwaysMatchPredicate) {
        Objects.requireNonNull(orderedIdCollection, "orderedIdCollection");
        Objects.requireNonNull(tagExtractor, "tagExtractor");

        final Builder builder = builder(orderedIdCollection.size());
        for (final String id : orderedIdCollection) {
            final boolean alwaysMatch = alwaysMatchPredicate != null && alwaysMatchPredicate.test(id);
            builder.add(id, tagExtractor.apply(id), alwaysMatch);
        }
        return builder.build();
    }

    public int entryCount() {
        return orderedIds.length;
    }

    public int tagCount() {
        return tagToOrdinals.size();
    }

    /**
     * 按原始顺序输出匹配任意查询标签（或处于 alwaysMatched 集合）的条目 ID。
     * 当查询标签列表为空时不匹配任何条目并返回 false，与原版空标签循环语义一致。
     */
    public boolean collectUnionInOrder(final @Nullable List<String> tags, final Consumer<String> sink) {
        Objects.requireNonNull(sink, "sink");
        if (tags == null || tags.isEmpty() || orderedIds.length == 0) {
            return false;
        }

        final List<int[]> matchedLists = new ArrayList<>(tags.size() + 1);
        long totalLength = 0L;
        if (alwaysMatchedOrdinals.length > 0) {
            matchedLists.add(alwaysMatchedOrdinals);
            totalLength += alwaysMatchedOrdinals.length;
        }
        for (int i = 0; i < tags.size(); i++) {
            final String tag = tags.get(i);
            if (tag == null) {
                continue;
            }
            final int[] ordinals = tagToOrdinals.get(tag);
            if (ordinals != null && ordinals.length > 0 && !containsSameArray(matchedLists, ordinals)) {
                matchedLists.add(ordinals);
                totalLength += ordinals.length;
            }
        }

        if (totalLength == 0L) {
            return false;
        }

        if (matchedLists.size() == 1) {
            final int[] single = matchedLists.get(0);
            for (final int ord : single) {
                sink.accept(orderedIds[ord]);
            }
            return true;
        }

        final int sparseThreshold = orderedIds.length / 4;
        if (totalLength <= sparseThreshold) {
            final int[] merged = new int[(int) totalLength];
            int offset = 0;
            for (int i = 0; i < matchedLists.size(); i++) {
                final int[] arr = matchedLists.get(i);
                System.arraycopy(arr, 0, merged, offset, arr.length);
                offset += arr.length;
            }
            Arrays.sort(merged);
            int last = -1;
            for (final int ord : merged) {
                if (ord != last) {
                    sink.accept(orderedIds[ord]);
                    last = ord;
                }
            }
            return true;
        }

        final BitSet marks = new BitSet(orderedIds.length);
        for (int i = 0; i < matchedLists.size(); i++) {
            final int[] arr = matchedLists.get(i);
            for (final int ord : arr) {
                marks.set(ord);
            }
        }
        for (int ord = marks.nextSetBit(0); ord >= 0; ord = marks.nextSetBit(ord + 1)) {
            sink.accept(orderedIds[ord]);
        }
        return true;
    }

    private static boolean containsSameArray(final List<int[]> lists, final int[] candidate) {
        for (int i = 0; i < lists.size(); i++) {
            if (lists.get(i) == candidate) {
                return true;
            }
        }
        return false;
    }

    public static final class Builder {

        private final List<String>        ids;
        private final Map<String, IntBag> buckets;

        private final IntBag alwaysMatched = new IntBag();

        private Builder(final int expectedEntries) {
            final int capacity = Math.max(16, expectedEntries);
            this.ids = new ArrayList<>(capacity);
            this.buckets = new HashMap<>(Math.max(16, capacity / 2));
        }

        public void add(final String id, final @Nullable Collection<String> tags, final boolean alwaysMatch) {
            final int ordinal = ids.size();
            ids.add(id);
            if (alwaysMatch) {
                alwaysMatched.addDistinctOrdered(ordinal);
            }
            if (tags == null || tags.isEmpty()) {
                return;
            }
            for (final String tag : tags) {
                if (tag == null) {
                    continue;
                }
                buckets.computeIfAbsent(tag, ignored -> new IntBag()).addDistinctOrdered(ordinal);
            }
        }

        public OrderedTagIndex build() {
            final Map<String, int[]> frozen = HashMap.newHashMap(buckets.size());
            for (final Map.Entry<String, IntBag> entry : buckets.entrySet()) {
                frozen.put(entry.getKey(), entry.getValue().toArray());
            }
            final int[] alwaysArr = alwaysMatched.size == 0 ? EMPTY_INTS : alwaysMatched.toArray();
            return new OrderedTagIndex(ids.toArray(new String[0]), frozen, alwaysArr);
        }

    }

    private static final class IntBag {

        private int[] data = new int[4];
        private int   size;

        void addDistinctOrdered(final int value) {
            if (size > 0 && data[size - 1] == value) {
                return;
            }
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length << 1);
            }
            data[size++] = value;
        }

        int[] toArray() {
            return size == data.length ? data : Arrays.copyOf(data, size);
        }

    }

}
