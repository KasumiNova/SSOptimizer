package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class OrderedTagIndexTest {

    @Test
    void emptyTagsMatchNothingEvenWithAlwaysMatchedEntries() {
        final OrderedTagIndex index = OrderedTagIndex.build(
                List.of("a", "b", "c"),
                id -> Set.of("t1"),
                "a"::equals
        );

        final List<String> out = new ArrayList<>();
        assertFalse(index.collectUnionInOrder(List.of(), out::add));
        assertTrue(out.isEmpty());
    }

    @Test
    void singleAndMultiTagQueriesPreserveExactRegistrationOrderAndDeduplicate() {
        final Map<String, List<String>> tagsById = new LinkedHashMap<>();
        tagsById.put("ship_0", List.of("midline", "base_bp", "midline"));
        tagsById.put("ship_1", List.of("lowtech"));
        tagsById.put("ship_2", List.of("hightech", "rare_bp"));
        tagsById.put("ship_3", List.of("midline", "rare_bp"));
        tagsById.put("ship_4", List.of());

        final OrderedTagIndex index = OrderedTagIndex.build(
                tagsById.keySet(),
                tagsById::get,
                null
        );

        final List<String> singleOut = new ArrayList<>();
        assertTrue(index.collectUnionInOrder(List.of("midline"), singleOut::add));
        assertEquals(List.of("ship_0", "ship_3"), singleOut);

        final List<String> multiOut = new ArrayList<>();
        assertTrue(index.collectUnionInOrder(List.of("rare_bp", "lowtech", "midline"), multiOut::add));
        assertEquals(List.of("ship_0", "ship_1", "ship_2", "ship_3"), multiOut);

        final List<String> missOut = new ArrayList<>();
        assertFalse(index.collectUnionInOrder(List.of("unknown_tag"), missOut::add));
        assertTrue(missOut.isEmpty());
    }

    @Test
    void matchesVanillaLinearScanAcrossSparseAndDenseTagQueries() {
        final Random rng = new Random(20261228L);
        final int itemCount = 300;
        final List<String> ids = new ArrayList<>(itemCount);
        final Map<String, Set<String>> tagsById = new LinkedHashMap<>(itemCount);
        final Set<String> alwaysUnlocked = Set.of("mod_0", "mod_42", "mod_299");
        final String[] tagPool = new String[24];
        for (int i = 0; i < tagPool.length; i++) {
            tagPool[i] = "tag_" + i;
        }

        for (int i = 0; i < itemCount; i++) {
            final String id = "mod_" + i;
            ids.add(id);
            final List<String> assigned = new ArrayList<>();
            for (final String tag : tagPool) {
                if (rng.nextInt(10) == 0) {
                    assigned.add(tag);
                }
            }
            tagsById.put(id, Set.copyOf(assigned));
        }

        final OrderedTagIndex index = OrderedTagIndex.build(ids, tagsById::get, alwaysUnlocked::contains);

        final List<List<String>> queries = List.of(
                List.of("tag_0"),
                List.of("tag_3", "tag_7"),
                List.of("tag_1", "tag_2", "tag_3", "tag_4", "tag_5", "tag_6", "tag_7", "tag_8"),
                List.of("missing_only"),
                List.of("tag_15", "tag_15", "tag_2")
        );

        for (final List<String> query : queries) {
            final List<String> expected = new ArrayList<>();
            for (final String id : ids) {
                final Set<String> itemTags = tagsById.get(id);
                assertNotNull(itemTags);
                for (final String q : query) {
                    if (itemTags.contains(q) || alwaysUnlocked.contains(id)) {
                        expected.add(id);
                        break;
                    }
                }
            }

            final List<String> actual = new ArrayList<>();
            final boolean matched = index.collectUnionInOrder(query, actual::add);
            assertEquals(!expected.isEmpty(), matched);
            assertEquals(expected, actual, "查询 " + query + " 的结果顺序必须与原版线性扫描完全一致");
        }
    }

}
