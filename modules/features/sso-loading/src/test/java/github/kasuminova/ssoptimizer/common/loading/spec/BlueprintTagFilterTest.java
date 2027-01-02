package github.kasuminova.ssoptimizer.common.loading.spec;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BlueprintTagFilterTest {

    private record FakeSpec(String id, int sizeOrdinal, Set<String> tags) {

        boolean hasTag(final String tag) {
            return tags.contains(tag);
        }

    }

    private static final Comparator<FakeSpec> SIZE_DESC = Comparator.comparingInt(FakeSpec::sizeOrdinal).reversed();

    @Test
    void emptyTagsRespectEmptyTagsReturnsEmptyFlagAndSortStability() {
        final List<FakeSpec> specs = List.of(
                new FakeSpec("s_small_a", 1, Set.of("t1")),
                new FakeSpec("s_large_a", 3, Set.of("t1")),
                new FakeSpec("s_med_a", 2, Set.of("t2")),
                new FakeSpec("s_large_b", 3, Set.of("t2")),
                new FakeSpec("s_small_b", 1, Set.of())
        );

        final BlueprintTagFilter.TagIndex<FakeSpec> sortedIndex = new BlueprintTagFilter.TagIndex<>(
                specs, SIZE_DESC, FakeSpec::tags, FakeSpec::hasTag, FakeSpec::id
        );
        final BlueprintTagFilter.TagIndex<FakeSpec> unsortedIndex = new BlueprintTagFilter.TagIndex<>(
                specs, null, FakeSpec::tags, FakeSpec::hasTag, FakeSpec::id
        );

        assertTrue(BlueprintTagFilter.filterIds(specs, Set.of(), true, FakeSpec::hasTag, SIZE_DESC, FakeSpec::id).isEmpty());
        assertTrue(sortedIndex.queryIds(Set.of(), true).isEmpty());

        final List<String> expectedSorted = List.of("s_large_a", "s_large_b", "s_med_a", "s_small_a", "s_small_b");
        assertEquals(expectedSorted, BlueprintTagFilter.filterIds(specs, Set.of(), false, FakeSpec::hasTag, SIZE_DESC, FakeSpec::id));
        assertEquals(expectedSorted, sortedIndex.queryIds(Set.of(), false));

        final List<String> expectedUnsorted = List.of("s_small_a", "s_large_a", "s_med_a", "s_large_b", "s_small_b");
        assertEquals(expectedUnsorted, BlueprintTagFilter.filterIds(specs, Set.of(), false, FakeSpec::hasTag, null, FakeSpec::id));
        assertEquals(expectedUnsorted, unsortedIndex.queryIds(Set.of(), false));
    }

    @Test
    void handlesNegatedTagsMissingTagsPureExclusionAndConflicts() {
        final List<FakeSpec> specs = List.of(
                new FakeSpec("a", 1, Set.of("bp", "midline")),
                new FakeSpec("b", 3, Set.of("bp", "midline", "rare")),
                new FakeSpec("c", 2, Set.of("bp", "hightech")),
                new FakeSpec("d", 3, Set.of("bp", "midline")),
                new FakeSpec("e", 2, Set.of("", "bp"))
        );

        final BlueprintTagFilter.TagIndex<FakeSpec> index = new BlueprintTagFilter.TagIndex<>(
                specs, SIZE_DESC, FakeSpec::tags, FakeSpec::hasTag, FakeSpec::id
        );

        final List<Set<String>> queries = List.of(
                Set.of("bp", "midline", "!rare"),
                Set.of("!rare", "!hightech"),
                Set.of("bp", "missing_tag"),
                Set.of("bp", "!bp"),
                Set.of("bp", "!"),
                Set.of(""),
                Set.of("bp")
        );

        for (final Set<String> query : queries) {
            final List<String> vanilla = vanillaFilter(specs, query, false, SIZE_DESC);
            final List<String> linear = BlueprintTagFilter.filterIds(specs, query, false, FakeSpec::hasTag, SIZE_DESC, FakeSpec::id);
            final List<String> indexed = index.queryIds(query, false);
            assertEquals(vanilla, linear, "正向过滤与原版结果不一致: " + query);
            assertEquals(vanilla, indexed, "倒排索引与原版结果不一致: " + query);
        }
    }

    @Test
    void matchesVanillaSemanticsAcrossRandomizedQueriesWithAndWithoutSorting() {
        final Random rng = new Random(20261228L);
        final String[] tagPool = new String[16];
        for (int i = 0; i < tagPool.length; i++) {
            tagPool[i] = "tag_" + i;
        }

        final int specCount = 240;
        final List<FakeSpec> specs = new ArrayList<>(specCount);
        for (int i = 0; i < specCount; i++) {
            final Set<String> specTags = new LinkedHashSet<>();
            for (final String tag : tagPool) {
                if (rng.nextInt(4) == 0) {
                    specTags.add(tag);
                }
            }
            specs.add(new FakeSpec("spec_" + i, rng.nextInt(5), specTags));
        }

        final BlueprintTagFilter.TagIndex<FakeSpec> sortedIndex = new BlueprintTagFilter.TagIndex<>(
                specs, SIZE_DESC, FakeSpec::tags, FakeSpec::hasTag, FakeSpec::id
        );
        final BlueprintTagFilter.TagIndex<FakeSpec> unsortedIndex = new BlueprintTagFilter.TagIndex<>(
                specs, null, FakeSpec::tags, FakeSpec::hasTag, FakeSpec::id
        );

        for (int q = 0; q < 120; q++) {
            final Set<String> query = new LinkedHashSet<>();
            final int termCount = rng.nextInt(5);
            for (int t = 0; t < termCount; t++) {
                final String base = rng.nextInt(10) == 0 ? "absent_tag" : tagPool[rng.nextInt(tagPool.length)];
                query.add(rng.nextBoolean() ? base : "!" + base);
            }

            for (final boolean emptyReturnsEmpty : new boolean[] {false, true}) {
                final List<String> expectedSorted = vanillaFilter(specs, query, emptyReturnsEmpty, SIZE_DESC);
                assertEquals(
                        expectedSorted,
                        BlueprintTagFilter.filterIds(specs, query, emptyReturnsEmpty, FakeSpec::hasTag, SIZE_DESC, FakeSpec::id)
                );
                assertEquals(expectedSorted, sortedIndex.queryIds(query, emptyReturnsEmpty));

                final List<String> expectedUnsorted = vanillaFilter(specs, query, emptyReturnsEmpty, null);
                assertEquals(
                        expectedUnsorted,
                        BlueprintTagFilter.filterIds(specs, query, emptyReturnsEmpty, FakeSpec::hasTag, null, FakeSpec::id)
                );
                assertEquals(expectedUnsorted, unsortedIndex.queryIds(query, emptyReturnsEmpty));
            }
        }
    }

    private static List<String> vanillaFilter(final List<FakeSpec> specs,
                                              final Set<String> tags,
                                              final boolean emptyTagsReturnsEmpty,
                                              final @Nullable Comparator<FakeSpec> comparator) {
        final List<FakeSpec> list = new ArrayList<>(specs);
        if (!tags.isEmpty()) {
            list.removeIf(spec -> {
                for (String tag : tags) {
                    final boolean negated = tag.startsWith("!");
                    if (negated) {
                        tag = tag.substring(1);
                    }
                    final boolean has = spec.hasTag(tag);
                    if (negated == has) {
                        return true;
                    }
                }
                return false;
            });
        } else if (emptyTagsReturnsEmpty) {
            list.clear();
        }
        if (comparator != null) {
            list.sort(comparator);
        }
        final List<String> result = new ArrayList<>(list.size());
        for (final FakeSpec spec : list) {
            result.add(spec.id());
        }
        return result;
    }

}
