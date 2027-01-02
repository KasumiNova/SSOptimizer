package github.kasuminova.ssoptimizer.util.mod;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModClassIndexTest {

    @Test
    void sharedPackagesAndInnerClassesRetainOnlyUniqueOwners() {
        var index = new ModClassIndex();
        var a = new ModClassIndex.Owner("a", "Alpha");
        var b = new ModClassIndex.Owner("b", "Beta");
        index.record("data/scripts/A.class", a);
        index.record("data/scripts/A.class", new ModClassIndex.Owner("a", "Alpha"));
        index.record("data/scripts/A$Inner.class", b);
        index.record("data/scripts/Shared.class", a);
        index.record("data/scripts/Shared.class", b);
        index.record("data/scripts/Shared.class", a);
        index.record("com/fs/Game.class", ModClassIndex.Owner.UNKNOWN);
        index.record("com/fs/Game.class", b);
        index.record("com/fs/Ship.class", a);
        index.record("com/fs/Ship.class", ModClassIndex.Owner.UNKNOWN);
        var classes = new HashMap<String, ModClassIndex.Owner>();
        index.forEachChange(new HashSet<>(), classes::put);
        assertEquals(Map.of("data/scripts/A", a, "data/scripts/A$Inner", b), classes);
    }

    @Test
    void laterConflictsRevokeEarlierOwnershipWithoutRepeatingKnownClasses() {
        var index = new ModClassIndex();
        var seen = new HashSet<String>();
        var changed = new HashMap<String, ModClassIndex.Owner>();
        var owner = new ModClassIndex.Owner("a", "Alpha");
        index.record("data/Foo.class", owner);
        index.record("data/Bar.class", owner);
        index.forEachChange(seen, changed::put);
        assertEquals(Map.of("data/Foo", owner, "data/Bar", owner), changed);
        changed.clear();
        index.record("data/Foo.class", ModClassIndex.Owner.UNKNOWN);
        index.record("data/Baz.class", owner);
        index.forEachChange(seen, changed::put);
        assertEquals(Map.of("data/Foo", ModClassIndex.Owner.UNKNOWN, "data/Baz", owner), changed);
        changed.clear();
        index.forEachChange(seen, changed::put);
        assertEquals(Map.of(), changed);
    }

}
