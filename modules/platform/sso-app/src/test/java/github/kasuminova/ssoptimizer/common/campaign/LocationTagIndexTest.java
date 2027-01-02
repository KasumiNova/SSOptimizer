package github.kasuminova.ssoptimizer.common.campaign;

import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocationTagIndexTest {

    private static final class FakeEntity {

        final String      name;
        final boolean     managed;
        final Set<String> tags = new HashSet<>();

        FakeEntity(final String name, final boolean managed, final String... initialTags) {
            this.name = name;
            this.managed = managed;
            for (final String tag : initialTags) {
                this.tags.add(tag);
            }
        }

    }

    @Test
    void maintainsOrderAndUpdatesAcrossAddRemoveClearAndUnindexedFallback() {
        final LocationTagIndex<FakeEntity> index = new LocationTagIndex<>();
        final FakeEntity e1 = new FakeEntity("e1", true, "derelict", "salvage");
        final FakeEntity e2 = new FakeEntity("e2", true, "derelict");
        final FakeEntity unindexed = new FakeEntity("u1", false, "derelict");

        index.initialize(List.of(e1, e2, unindexed), e -> e.managed, e -> e.tags);

        assertEquals(List.of(e1, e2, unindexed), index.query("derelict", (e, t) -> e.tags.contains(t)));
        assertEquals(List.of(e1), index.query("salvage", (e, t) -> e.tags.contains(t)));

        // 非受管实体后续新增标签也能在查询补扫中命中
        unindexed.tags.add("salvage");
        assertEquals(List.of(e1, unindexed), index.query("salvage", (e, t) -> e.tags.contains(t)));

        // 受管实体动态增删与清空标签
        e2.tags.add("salvage");
        index.onTagAdded(e2, "salvage");
        assertEquals(List.of(e1, e2, unindexed), index.query("salvage", (e, t) -> e.tags.contains(t)));

        index.onTagRemoved(e1, "derelict");
        e1.tags.remove("derelict");
        assertEquals(List.of(e2, unindexed), index.query("derelict", (e, t) -> e.tags.contains(t)));

        index.onTagsCleared(e2, e2.tags);
        e2.tags.clear();
        assertEquals(List.of(unindexed), index.query("derelict", (e, t) -> e.tags.contains(t)));

        // 实体移出位置后不再命中，且离位实体后续加标签不会污染索引
        index.onEntityRemoved(e1, e1.tags);
        index.onTagAdded(e1, "derelict");
        assertEquals(List.of(unindexed), index.query("derelict", (e, t) -> e.tags.contains(t)));
        assertEquals(List.of(unindexed), index.query("salvage", (e, t) -> e.tags.contains(t)));
    }

    @Test
    void tagSetViewSynchronizesDirectCollectionMutations() {
        final LocationTagIndex<FakeEntity> index = new LocationTagIndex<>();
        final FakeEntity entity = new FakeEntity("e1", true, "alpha", "beta");
        index.initialize(List.of(entity), e -> true, e -> e.tags);

        final LocationTagIndex.TagSetView view = new LocationTagIndex.TagSetView(
                entity.tags,
                new LocationTagIndex.TagMutationSink() {

                    @Override
                    public void onTagAdded(final String tag) {
                        index.onTagAdded(entity, tag);
                    }

                    @Override
                    public void onTagRemoved(final String tag) {
                        index.onTagRemoved(entity, tag);
                    }

                    @Override
                    public void onTagsCleared(final Collection<String> previousTags) {
                        index.onTagsCleared(entity, previousTags);
                    }

                });

        view.add("gamma");
        assertEquals(List.of(entity), index.query("gamma", (e, t) -> false));

        view.remove("alpha");
        assertTrue(index.query("alpha", (e, t) -> false).isEmpty());

        final Iterator<String> it = view.iterator();
        while (it.hasNext()) {
            if ("beta".equals(it.next())) {
                it.remove();
            }
        }
        assertTrue(index.query("beta", (e, t) -> false).isEmpty());
        assertEquals(List.of(entity), index.query("gamma", (e, t) -> false));

        view.clear();
        assertTrue(index.query("gamma", (e, t) -> false).isEmpty());
        assertTrue(entity.tags.isEmpty());
    }

}
