package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.api.combat.BaseHullMod;
import com.fs.starfarer.api.combat.ShipAPI;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShipAdvanceAllocHelperTest {

    static final class PassiveHullMod extends BaseHullMod {
    }

    static final class ActiveCombatHullMod extends BaseHullMod {
        @Override
        public void advanceInCombat(final ShipAPI ship, final float amount) {
            // active override
        }
    }

    @Test
    void classifierSkipsUnoverriddenBaseHullModAndKeepsActiveOverrides() {
        assertFalse(CombatHullModClassifier.hasShipCombatAdvance(null));
        assertFalse(CombatHullModClassifier.hasShipCombatAdvance(new PassiveHullMod()));
        assertTrue(CombatHullModClassifier.hasShipCombatAdvance(new ActiveCombatHullMod()));
    }

    @Test
    void reusableFastHashSetMatchesHashSetSemanticsAcrossReuse() {
        final HashSet<Object> set = new ReusableFastHashSet(4);
        final List<String> randomAccess = new ArrayList<>(Arrays.asList("a", "b", "a", "c", null));
        assertTrue(set.addAll(randomAccess));
        assertFalse(set.addAll(randomAccess));
        assertEquals(4, set.size());
        assertTrue(set.contains("a"));
        assertTrue(set.contains(null));
        assertFalse(set.contains("z"));
        assertEquals(4L, set.stream().count());
        final List<Object> visited = new ArrayList<>();
        set.forEach(visited::add);
        assertEquals(4, visited.size());
        assertEquals(set, set.clone());

        ((ReusableFastHashSet) set).clearAndTrim(16);
        assertTrue(set.isEmpty());
        assertEquals(0, set.size());
        assertFalse(set.contains("a"));

        final LinkedList<String> nonRandomAccess = new LinkedList<>(Arrays.asList("x", "y", "x"));
        assertTrue(set.addAll(nonRandomAccess));
        assertEquals(2, set.size());
        assertTrue(set.remove("x"));
        assertEquals(1, set.size());
        assertFalse(set.contains("x"));
        assertTrue(set.contains("y"));
    }
}
