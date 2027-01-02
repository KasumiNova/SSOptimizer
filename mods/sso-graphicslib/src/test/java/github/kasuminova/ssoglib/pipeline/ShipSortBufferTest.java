package github.kasuminova.ssoglib.pipeline;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShipSortBufferTest {

    private record RawSpec(
            Object ship, Integer tag, @Nullable Object parent, boolean underParent,
            int childIndex, int layerOrdinal, String hullId
    ) {
    }

    private static final Comparator<RawSpec> REFERENCE_COMPARATOR = (a, b) -> {
        if (a.parent == b.ship) {
            return a.underParent ? -1 : 1;
        }
        if (b.parent == a.ship) {
            return b.underParent ? 1 : -1;
        }
        if (a.parent != null && a.parent == b.parent) {
            if (a.underParent != b.underParent) {
                return a.underParent ? -1 : 1;
            }
            return Integer.compare(a.childIndex, b.childIndex);
        }
        int layerCmp = Integer.compare(a.layerOrdinal, b.layerOrdinal);
        if (layerCmp != 0) {
            return layerCmp;
        }
        return a.hullId.compareTo(b.hullId);
    };

    @Test
    void computeHullPrefixRespectsLexicographicOrderAcrossEdgeStrings() {
        String[] samples = {
                "",
                "a",
                "ab",
                "abc",
                "abcdefg",
                "abcdefg_a",
                "abcdefg_b",
                "abcdefh",
                "eagle",
                "eagle_d",
                "onslaught",
                "onslaught_xiv",
                "paragon",
                "z",
                "~",
                "\u0080",
                "\u0080a",
                "\u4e2d",
                "\u4e2d\u6587",
                "\uffff"
        };
        for (int i = 0; i < samples.length; i++) {
            long pi = ShipSortBuffer.computeHullPrefix(samples[i]);
            for (int j = 0; j < samples.length; j++) {
                long pj = ShipSortBuffer.computeHullPrefix(samples[j]);
                int strCmp = samples[i].compareTo(samples[j]);
                if (pi < pj) {
                    assertTrue(strCmp < 0, samples[i] + " vs " + samples[j]);
                } else if (pi > pj) {
                    assertTrue(strCmp > 0, samples[i] + " vs " + samples[j]);
                }
            }
        }
    }

    @Test
    void sortMatchesReferenceAndPreservesStabilityForSmallAndLargeInputs() {
        String[] hullPool = {
                "paragon", "onslaught", "onslaught_xiv", "onslaught_mk1",
                "eagle", "falcon", "broadsword", "broadsword_wing",
                "xyphos", "claw", "", "mod_\u4e2d_1", "mod_\u4e2d_2"
        };
        Random rng = new Random(20261226L);
        ShipSortBuffer<Integer> buffer = new ShipSortBuffer<>();

        int[] sizes = {0, 1, 2, 7, 24, 25, 64, 200};
        for (int n : sizes) {
            buffer.reset();
            List<RawSpec> expected = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                Object ship = new Object();
                int layer = rng.nextInt(5);
                String hullId = hullPool[rng.nextInt(hullPool.length)];
                RawSpec spec = new RawSpec(ship, i, null, false, -1, layer, hullId);
                expected.add(spec);
                buffer.addRaw(ship, i, null, false, -1, layer, hullId);
            }

            expected.sort(REFERENCE_COMPARATOR);
            buffer.sort();

            assertEquals(n, buffer.size());
            for (int i = 0; i < n; i++) {
                assertSame(expected.get(i).ship, buffer.getRaw(i));
                assertEquals(expected.get(i).tag, buffer.getCacheEntry(i));
            }

            buffer.sort();
            for (int i = 0; i < n; i++) {
                assertSame(expected.get(i).ship, buffer.getRaw(i));
                assertEquals(expected.get(i).tag, buffer.getCacheEntry(i));
            }
        }
    }

    @Test
    void sortOrdersStationModulesRelativeToParentAndSiblingIndex() {
        ShipSortBuffer<Integer> buffer = new ShipSortBuffer<>();
        Object parent = new Object();
        Object under0 = new Object();
        Object under1 = new Object();
        Object over0 = new Object();
        Object over1 = new Object();
        Object otherLow = new Object();
        Object otherHigh = new Object();

        List<RawSpec> specs = List.of(
                new RawSpec(otherHigh, 1, null, false, -1, 3, "zzz"),
                new RawSpec(over1, 2, parent, false, 1, 2, "station_mod"),
                new RawSpec(parent, 3, null, false, -1, 2, "station_mod"),
                new RawSpec(under1, 4, parent, true, 1, 2, "station_mod"),
                new RawSpec(otherLow, 5, null, false, -1, 1, "aaa"),
                new RawSpec(over0, 6, parent, false, 0, 2, "station_mod"),
                new RawSpec(under0, 7, parent, true, 0, 2, "station_mod")
        );
        List<RawSpec> expected = new ArrayList<>(specs);
        expected.sort(REFERENCE_COMPARATOR);

        for (RawSpec s : specs) {
            buffer.addRaw(s.ship, s.tag, s.parent, s.underParent, s.childIndex, s.layerOrdinal, s.hullId);
        }
        buffer.sort();

        assertEquals(expected.size(), buffer.size());
        for (int i = 0; i < expected.size(); i++) {
            assertSame(expected.get(i).ship, buffer.getRaw(i));
            assertEquals(expected.get(i).tag, buffer.getCacheEntry(i));
        }
    }

}
