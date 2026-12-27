package github.kasuminova.ssoptimizer.util.mod;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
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
        index.forEachOwner(classes::put);
        assertEquals(Map.of("data/scripts/A", a, "data/scripts/A$Inner", b), classes);
    }
}
