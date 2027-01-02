package github.kasuminova.ssomagiclib.pipeline;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaintjobSpecIndexTest {

    private record Entry(String id, int ordinal) {
    }

    @Test
    void preservesFirstMatchOrderAndSkipsNullAndMissingIds() {
        PaintjobSpecIndex<Entry> index = new PaintjobSpecIndex<>();
        Entry firstA = new Entry("a", 1);
        Entry duplicateA = new Entry("a", 2);
        Entry entryB = new Entry("b", 3);

        List<@Nullable Entry> specs = new ArrayList<>();
        specs.add(null);
        specs.add(firstA);
        specs.add(duplicateA);
        specs.add(entryB);

        assertSame(firstA, index.findById("a", specs, Entry::id));
        assertSame(entryB, index.findById("b", specs, Entry::id));
        assertNull(index.findById("missing", specs, Entry::id));
        assertFalse(index.needsRebuild(specs.size()));

        List<Entry> resolved = index.resolveAll(List.of("b", "missing", "a"), specs, Entry::id);
        assertEquals(List.of(entryB, firstA), resolved);
    }

    @Test
    void rebuildsOnVersionInvalidationAndSizeChange() {
        PaintjobSpecIndex<Entry> index = new PaintjobSpecIndex<>();
        Entry v1 = new Entry("x", 1);
        Entry v2 = new Entry("x", 2);
        Entry y = new Entry("y", 3);

        List<@Nullable Entry> specs = new ArrayList<>();
        specs.add(v1);

        assertSame(v1, index.findById("x", specs, Entry::id));
        assertFalse(index.needsRebuild(specs.size()));

        // 同长度替换需要靠版本号失效触发重建
        specs.set(0, v2);
        index.invalidate();
        assertTrue(index.needsRebuild(specs.size()));
        assertSame(v2, index.findById("x", specs, Entry::id));

        // 绕过 invalidate 直接增删时靠集合长度变化触发重建
        specs.add(y);
        assertTrue(index.needsRebuild(specs.size()));
        assertSame(y, index.findById("y", specs, Entry::id));
    }

    @Test
    void returnsEmptyListForEmptyQueryWithoutRebuilding() {
        PaintjobSpecIndex<Entry> index = new PaintjobSpecIndex<>();
        List<Entry> specs = List.of(new Entry("a", 1));

        List<Entry> resolved = index.resolveAll(List.of(), specs, Entry::id);
        assertTrue(resolved.isEmpty());
        assertTrue(index.needsRebuild(specs.size()));
    }

}
