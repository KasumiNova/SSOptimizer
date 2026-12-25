package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI.ShipTypeHints;

import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;

public final class ShipSortBuffer<T> {
    public static final class Entry<T> {
        public ShipAPI ship;
        public T cacheEntry;
        ShipAPI parent;
        boolean underParent;
        int childIndex;
        int layerOrdinal;
        String hullId;
    }

    private static final Comparator<Entry<?>> ENTRY_COMPARATOR = (a, b) -> {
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
        if (a.hullId == b.hullId) {
            return 0;
        }
        return a.hullId.compareTo(b.hullId);
    };

    @SuppressWarnings("unchecked")
    private Entry<T>[] entries = (Entry<T>[]) new Entry<?>[128];
    private int count;
    private final IdentityHashMap<ShipAPI, List<ShipAPI>> parentChildrenScratch = new IdentityHashMap<>(32);

    public ShipSortBuffer() {
        for (int i = 0; i < entries.length; i++) {
            entries[i] = new Entry<>();
        }
    }

    public void reset() {
        for (int i = 0; i < count; i++) {
            entries[i].ship = null;
            entries[i].cacheEntry = null;
            entries[i].parent = null;
            entries[i].hullId = null;
        }
        count = 0;
        parentChildrenScratch.clear();
    }

    public void add(ShipAPI ship) {
        String hullId = ship.getHullSpec().getHullId();
        boolean underParent = ship.getHullSpec().getHints().contains(ShipTypeHints.UNDER_PARENT);
        add(ship, null, hullId != null ? hullId : "", underParent);
    }

    public void add(ShipAPI ship, T cacheEntry, String hullId, boolean underParent) {
        if (count == entries.length) {
            int oldLen = entries.length;
            entries = Arrays.copyOf(entries, oldLen << 1);
            for (int i = oldLen; i < entries.length; i++) {
                entries[i] = new Entry<>();
            }
        }
        Entry<T> entry = entries[count++];
        entry.ship = ship;
        entry.cacheEntry = cacheEntry;
        ShipAPI parent = ship.getParentStation();
        entry.parent = parent;
        entry.underParent = underParent;
        if (parent != null) {
            List<ShipAPI> children = parentChildrenScratch.get(parent);
            if (children == null) {
                children = parent.getChildModulesCopy();
                parentChildrenScratch.put(parent, children);
            }
            entry.childIndex = children.indexOf(ship);
        } else {
            entry.childIndex = -1;
        }
        entry.layerOrdinal = ship.getLayer().ordinal();
        entry.hullId = hullId != null ? hullId : "";
    }

    public void sort() {
        if (count > 1) {
            Arrays.sort(entries, 0, count, ENTRY_COMPARATOR);
        }
    }

    public int size() {
        return count;
    }

    public ShipAPI get(int index) {
        return entries[index].ship;
    }

    public T getCacheEntry(int index) {
        return entries[index].cacheEntry;
    }
}
