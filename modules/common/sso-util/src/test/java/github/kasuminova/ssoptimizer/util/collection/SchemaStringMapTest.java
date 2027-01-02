package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SchemaStringMapTest {

    @Test
    void duplicateColumnsCollapseToSameSlotAndSupportPromotion() {
        final StringKeySchema schema = StringKeySchema.of(new String[] {"id", "name", "id", "tier"});
        assertEquals(3, schema.slotCount());
        assertEquals(4, schema.columnCount());
        assertEquals(schema.slotForColumn(0), schema.slotForColumn(2));

        final SchemaStringMap<@Nullable String> row = new SchemaStringMap<>(schema);
        row.setAtSlot(schema.slotForColumn(0), "old_id");
        row.setAtSlot(schema.slotForColumn(1), "Onslaught");
        row.setAtSlot(schema.slotForColumn(2), "new_id");
        row.setAtSlot(schema.slotForColumn(3), null);

        assertEquals(3, row.size());
        assertEquals("new_id", row.get("id"));
        assertEquals("Onslaught", row.get("name"));
        assertTrue(row.containsKey("tier"));
        assertNull(row.get("tier"));
        assertNull(row.getOrDefault("tier", "fallback"));
        assertEquals("fallback", row.getOrDefault("unknown", "fallback"));

        assertArrayEquals(new String[] {"id", "name", "tier"}, row.sortedNonNullKeysArray());

        assertEquals("Onslaught", row.remove("name"));
        assertFalse(row.containsKey("name"));
        assertEquals(2, row.size());

        assertNull(row.put("extra", "promoted"));
        assertEquals(3, row.size());
        assertEquals("promoted", row.get("extra"));
        assertEquals("new_id", row.get("id"));
        assertTrue(row.containsKey("tier"));
        assertNull(row.get("tier"));
    }

    @Test
    void iteratorAndForEachMatchHashMapBeforeAndAfterPromotion() {
        final StringKeySchema schema = StringKeySchema.of(new String[] {"a", "b", "c", "d"});
        final SchemaStringMap<Integer> map = new SchemaStringMap<>(schema);
        map.put("a", 1);
        map.put("c", 3);
        map.put("d", 4);

        final Map<String, Integer> collected = new HashMap<>();
        map.forEach(collected::put);
        assertEquals(Map.of("a", 1, "c", 3, "d", 4), collected);

        final Iterator<String> it = map.keySet().iterator();
        while (it.hasNext()) {
            if ("c".equals(it.next())) {
                it.remove();
            }
        }
        assertEquals(Map.of("a", 1, "d", 4), map);

        map.put("z", 26);
        assertEquals(Map.of("a", 1, "d", 4, "z", 26), map);
    }

    @Test
    void entrySetValueRestoresCountAndIteratorFailsFastOnPromotion() {
        final StringKeySchema schema = StringKeySchema.of(new String[] {"a", "b"});
        final SchemaStringMap<Integer> map = new SchemaStringMap<>(schema);
        map.put("a", 1);
        final Map.Entry<String, Integer> entry = map.entrySet().iterator().next();
        map.remove("a");
        assertEquals(0, map.size());
        assertNull(entry.setValue(99));
        assertEquals(1, map.size());
        assertEquals(99, map.get("a"));
        assertArrayEquals(new String[] {"a"}, map.nonNullKeysArray());

        final Iterator<String> it = map.keySet().iterator();
        map.put("outside_schema", 7);
        assertTrue(it.hasNext());
        org.junit.jupiter.api.Assertions.assertThrows(java.util.ConcurrentModificationException.class, it::next);
    }

    @Test
    void optionalKeyReservesSlotWithoutChangingColumnCount() {
        final StringKeySchema schema = StringKeySchema.ofWithOptionalKey(new String[] {"id", "name"}, "fs_rowSource");
        assertEquals(2, schema.columnCount());
        assertEquals(3, schema.slotCount());
        assertTrue(schema.indexOf("fs_rowSource") >= 0);

        final SchemaStringMap<@Nullable String> row = new SchemaStringMap<>(schema);
        row.setAtSlot(schema.slotForColumn(0), "rule_1");
        row.setAtSlot(schema.slotForColumn(1), "trigger_1");
        assertEquals(2, row.size());
        assertFalse(row.containsKey("fs_rowSource"));

        assertNull(row.put("fs_rowSource", "core/data/campaign/rules.csv"));
        assertEquals(3, row.size());
        assertEquals("core/data/campaign/rules.csv", row.get("fs_rowSource"));

        final StringKeySchema dupSchema = StringKeySchema.ofWithOptionalKey(new String[] {"id", "fs_rowSource"}, "fs_rowSource");
        assertEquals(2, dupSchema.columnCount());
        assertEquals(2, dupSchema.slotCount());
        assertEquals(dupSchema.slotForColumn(1), dupSchema.indexOf("fs_rowSource"));
    }

}
