package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FastRemovalIdListTest {

    @Test
    void preservesInsertionOrderAndDeduplicatesSourceElements() {
        final FastRemovalIdList list = new FastRemovalIdList(List.of("w_3", "w_1", "w_2", "w_1", "w_4"));

        assertEquals(4, list.size());
        assertFalse(list.isEmpty());
        assertEquals(List.of("w_3", "w_1", "w_2", "w_4"), collectByIterator(list));
    }

    @Test
    void removeExistingAndMissingElementsKeepsRemainingOrder() {
        final FastRemovalIdList list = new FastRemovalIdList(List.of("a", "b", "c", "d", "e"));

        assertTrue(list.remove("c"));
        assertFalse(list.remove("c"));
        assertFalse(list.remove("missing"));
        assertTrue(list.remove("a"));
        assertTrue(list.remove("e"));

        assertEquals(2, list.size());
        assertFalse(list.isEmpty());
        assertTrue(list.contains("b"));
        assertTrue(list.contains("d"));
        assertFalse(list.contains("a"));
        assertFalse(list.contains("c"));
        assertEquals(List.of("b", "d"), collectByIterator(list));
    }

    @Test
    void iteratorRemoveAddAndClearUpdateBackingStateConsistently() {
        final FastRemovalIdList list = new FastRemovalIdList(List.of("id_1", "id_2", "id_3", "id_4"));

        final Iterator<String> it = list.iterator();
        while (it.hasNext()) {
            final String id = it.next();
            if ("id_2".equals(id) || "id_4".equals(id)) {
                it.remove();
            }
        }
        assertEquals(List.of("id_1", "id_3"), collectByIterator(list));
        assertEquals(2, list.size());

        assertTrue(list.add("id_5"));
        assertFalse(list.add("id_1"));
        assertEquals(List.of("id_1", "id_3", "id_5"), collectByIterator(list));

        list.clear();
        assertTrue(list.isEmpty());
        assertEquals(0, list.size());
        assertFalse(list.contains("id_1"));
        assertTrue(collectByIterator(list).isEmpty());
    }

    @Test
    void handlesEmptySourceAndLargeBulkRemovals() {
        final FastRemovalIdList empty = new FastRemovalIdList(List.of());
        assertTrue(empty.isEmpty());
        assertEquals(0, empty.size());
        assertFalse(empty.remove("anything"));

        final int total = 5000;
        final List<String> ids = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            ids.add("spec_" + i);
        }
        final FastRemovalIdList large = new FastRemovalIdList(ids);
        for (int i = 0; i < total; i++) {
            if (i % 2 == 0) {
                assertTrue(large.remove("spec_" + i));
            }
        }
        assertEquals(total / 2, large.size());
        final List<String> remaining = collectByIterator(large);
        assertEquals(total / 2, remaining.size());
        for (int i = 0; i < remaining.size(); i++) {
            assertEquals("spec_" + (i * 2 + 1), remaining.get(i));
        }
    }

    private static List<String> collectByIterator(final FastRemovalIdList list) {
        final List<String> out = new ArrayList<>(list.size());
        for (final String id : list) {
            out.add(id);
        }
        return out;
    }

}
