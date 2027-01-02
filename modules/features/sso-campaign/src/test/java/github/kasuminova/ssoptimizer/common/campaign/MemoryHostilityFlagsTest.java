package github.kasuminova.ssoptimizer.common.campaign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryHostilityFlagsTest {

    @Test
    void classifiesTargetPrefixesAndExactTraderKey() {
        assertEquals(
                MemoryHostilityFlagsBridge.FLAG_MAKE_NON_HOSTILE_PREFIX,
                MemoryHostilityFlags.classifyKey("$cfai_makeNonHostile_hegemony"));
        assertEquals(
                MemoryHostilityFlagsBridge.FLAG_MAKE_NON_HOSTILE_PREFIX,
                MemoryHostilityFlags.classifyKey("$cfai_makeNonHostile_"));

        assertEquals(
                MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_PREFIX,
                MemoryHostilityFlags.classifyKey("$cfai_makeHostile_pirates"));
        assertEquals(
                MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_PREFIX,
                MemoryHostilityFlags.classifyKey("$cfai_makeHostile_"));

        assertEquals(
                MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_TO_ALL_TRADERS,
                MemoryHostilityFlags.classifyKey("$cfai_makeHostileToAllTradeFleets"));
    }

    @Test
    void rejectsNonTargetAndNearMissKeys() {
        assertEquals(0, MemoryHostilityFlags.classifyKey(null));
        assertEquals(0, MemoryHostilityFlags.classifyKey(""));
        assertEquals(0, MemoryHostilityFlags.classifyKey("$isTradeFleet"));
        assertEquals(0, MemoryHostilityFlags.classifyKey("$cfai_makeHostile"));
        assertEquals(0, MemoryHostilityFlags.classifyKey("$cfai_makeNonHostile"));
        assertEquals(0, MemoryHostilityFlags.classifyKey("$cfai_makeHostileWhileTOff"));
        assertEquals(0, MemoryHostilityFlags.classifyKey("$cfai_makeHostileToPlayerTradeFleets"));
        assertEquals(0, MemoryHostilityFlags.classifyKey("$cfai_makeHostileToAllTradeFleets_extra"));
        assertEquals(0, MemoryHostilityFlags.classifyKey("cfai_makeHostile_pirates"));
    }

}
