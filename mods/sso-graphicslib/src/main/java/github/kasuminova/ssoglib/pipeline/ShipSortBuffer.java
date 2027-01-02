package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI.ShipTypeHints;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

public final class ShipSortBuffer<T> {

    private static final int INSERTION_SORT_THRESHOLD = 24;

    public static final class Entry<T> {

        public @Nullable Object ship;
        public @Nullable T      cacheEntry;
        @Nullable
        Object                  parent;

        boolean underParent;
        int     childIndex;
        int     layerOrdinal;
        String  hullId = "";
        long    sortKey;

    }

    @SuppressWarnings("unchecked")
    private Entry<T>[] entries = (Entry<T>[]) new Entry<?>[128];
    @SuppressWarnings("unchecked")
    private Entry<T>[] scratch = (Entry<T>[]) new Entry<?>[128];
    private int        count;
    private boolean    hasModules;
    private boolean    scratchDirty;

    private final IdentityHashMap<ShipAPI, List<ShipAPI>> parentChildrenScratch = new IdentityHashMap<>(32);

    public ShipSortBuffer() {
        for (int i = 0; i < entries.length; i++) {
            entries[i] = new Entry<>();
        }
    }

    public static long computeHullPrefix(@Nullable String hullId) {
        if (hullId == null || hullId.isEmpty()) {
            return 0L;
        }
        int len = hullId.length();
        long prefix = 0L;
        for (int i = 0; i < 7; i++) {
            if (i < len) {
                char c = hullId.charAt(i);
                if (c < 128) {
                    prefix = (prefix << 8) | (c + 1);
                } else {
                    // 非 ASCII 字符统一写入哨兵并清零剩余字节，保证同位非 ASCII 字符串键相等并转由完整 String.compareTo 比较。
                    prefix = ((prefix << 8) | 255L) << ((6 - i) << 3);
                    return prefix;
                }
            } else {
                prefix <<= 8;
            }
        }
        return prefix;
    }

    public void reset() {
        for (int i = 0; i < count; i++) {
            Entry<T> entry = entries[i];
            entry.ship = null;
            entry.cacheEntry = null;
            entry.parent = null;
            entry.hullId = "";
        }
        if (scratchDirty) {
            Arrays.fill(scratch, 0, Math.min(count, scratch.length), null);
            scratchDirty = false;
        }
        count = 0;
        hasModules = false;
        if (!parentChildrenScratch.isEmpty()) {
            parentChildrenScratch.clear();
        }
    }

    public void add(ShipAPI ship) {
        String hullId = ship.getHullSpec().getHullId();
        String safeHullId = hullId != null ? hullId : "";
        boolean underParent = ship.getHullSpec().getHints().contains(ShipTypeHints.UNDER_PARENT);
        add(ship, null, safeHullId, computeHullPrefix(safeHullId), underParent);
    }

    public void add(ShipAPI ship, @Nullable T cacheEntry, @Nullable String hullId, long hullSortPrefix, boolean underParent) {
        Entry<T> entry = allocateEntry();
        entry.ship = ship;
        entry.cacheEntry = cacheEntry;
        ShipAPI parent = ship.getParentStation();
        entry.parent = parent;
        entry.underParent = underParent;
        if (parent != null) {
            hasModules = true;
            List<ShipAPI> children = parentChildrenScratch.get(parent);
            if (children == null) {
                children = parent.getChildModulesCopy();
                parentChildrenScratch.put(parent, children);
            }
            entry.childIndex = children.indexOf(ship);
        } else {
            entry.childIndex = -1;
        }
        int layerOrdinal = ship.getLayer().ordinal();
        entry.layerOrdinal = layerOrdinal;
        String safeHullId = hullId != null ? hullId : "";
        entry.hullId = safeHullId;
        entry.sortKey = packSortKey(layerOrdinal, hullSortPrefix);
    }

    void addRaw(Object ship, @Nullable T cacheEntry, @Nullable Object parent, boolean underParent,
                int childIndex, int layerOrdinal, @Nullable String hullId) {
        Entry<T> entry = allocateEntry();
        entry.ship = ship;
        entry.cacheEntry = cacheEntry;
        entry.parent = parent;
        entry.underParent = underParent;
        if (parent != null) {
            hasModules = true;
        }
        entry.childIndex = childIndex;
        entry.layerOrdinal = layerOrdinal;
        String safeHullId = hullId != null ? hullId : "";
        entry.hullId = safeHullId;
        entry.sortKey = packSortKey(layerOrdinal, computeHullPrefix(safeHullId));
    }

    private Entry<T> allocateEntry() {
        if (count == entries.length) {
            int oldLen = entries.length;
            entries = Arrays.copyOf(entries, oldLen << 1);
            for (int i = oldLen; i < entries.length; i++) {
                entries[i] = new Entry<>();
            }
        }
        return entries[count++];
    }

    private static long packSortKey(int layerOrdinal, long hullPrefix56) {
        int clampedLayer = (layerOrdinal >= 0 && layerOrdinal < 127) ? layerOrdinal : 127;
        return ((long) clampedLayer << 56) | (hullPrefix56 & 0x00FFFFFFFFFFFFFFL);
    }

    public void sort() {
        int n = count;
        if (n <= 1) {
            return;
        }
        Entry<T>[] arr = entries;
        if (!hasModules) {
            if (isAlreadySortedNoModules(arr, n)) {
                return;
            }
            if (n <= INSERTION_SORT_THRESHOLD) {
                insertionSortNoModules(arr, 0, n);
                return;
            }
            ensureScratchCapacity(n);
            mergeSortNoModules(arr, scratch, 0, n);
            scratchDirty = true;
        } else {
            if (isAlreadySortedWithModules(arr, n)) {
                return;
            }
            if (n <= INSERTION_SORT_THRESHOLD) {
                insertionSortWithModules(arr, 0, n);
                return;
            }
            ensureScratchCapacity(n);
            mergeSortWithModules(arr, scratch, 0, n);
            scratchDirty = true;
        }
    }

    @SuppressWarnings("unchecked")
    private void ensureScratchCapacity(int required) {
        if (scratch.length < required) {
            int next = scratch.length;
            while (next < required) {
                next <<= 1;
            }
            scratch = (Entry<T>[]) new Entry<?>[next];
        }
    }

    private static <T> int compareNoModules(Entry<T> a, Entry<T> b) {
        long ka = a.sortKey;
        long kb = b.sortKey;
        if (ka != kb) {
            return ka < kb ? -1 : 1;
        }
        int layerCmp = Integer.compare(a.layerOrdinal, b.layerOrdinal);
        if (layerCmp != 0) {
            return layerCmp;
        }
        if (a.hullId == b.hullId) {
            return 0;
        }
        return a.hullId.compareTo(b.hullId);
    }

    private static <T> int compareWithModules(Entry<T> a, Entry<T> b) {
        if (a.parent != null || b.parent != null) {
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
        }
        return compareNoModules(a, b);
    }

    private static <T> boolean isAlreadySortedNoModules(Entry<T>[] arr, int n) {
        for (int i = 1; i < n; i++) {
            if (compareNoModules(arr[i - 1], arr[i]) > 0) {
                return false;
            }
        }
        return true;
    }

    private static <T> boolean isAlreadySortedWithModules(Entry<T>[] arr, int n) {
        for (int i = 1; i < n; i++) {
            if (compareWithModules(arr[i - 1], arr[i]) > 0) {
                return false;
            }
        }
        return true;
    }

    private static <T> void insertionSortNoModules(Entry<T>[] arr, int lo, int hi) {
        for (int i = lo + 1; i < hi; i++) {
            Entry<T> pivot = arr[i];
            int j = i - 1;
            while (j >= lo && compareNoModules(arr[j], pivot) > 0) {
                arr[j + 1] = arr[j];
                j--;
            }
            arr[j + 1] = pivot;
        }
    }

    private static <T> void insertionSortWithModules(Entry<T>[] arr, int lo, int hi) {
        for (int i = lo + 1; i < hi; i++) {
            Entry<T> pivot = arr[i];
            int j = i - 1;
            while (j >= lo && compareWithModules(arr[j], pivot) > 0) {
                arr[j + 1] = arr[j];
                j--;
            }
            arr[j + 1] = pivot;
        }
    }

    private static <T> void mergeSortNoModules(Entry<T>[] arr, Entry<T>[] aux, int lo, int hi) {
        int len = hi - lo;
        if (len <= INSERTION_SORT_THRESHOLD) {
            insertionSortNoModules(arr, lo, hi);
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSortNoModules(arr, aux, lo, mid);
        mergeSortNoModules(arr, aux, mid, hi);
        if (compareNoModules(arr[mid - 1], arr[mid]) <= 0) {
            return;
        }
        int leftLen = mid - lo;
        System.arraycopy(arr, lo, aux, lo, leftLen);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (compareNoModules(aux[i], arr[j]) <= 0) {
                arr[k++] = aux[i++];
            } else {
                arr[k++] = arr[j++];
            }
        }
        if (i < mid) {
            System.arraycopy(aux, i, arr, k, mid - i);
        }
    }

    private static <T> void mergeSortWithModules(Entry<T>[] arr, Entry<T>[] aux, int lo, int hi) {
        int len = hi - lo;
        if (len <= INSERTION_SORT_THRESHOLD) {
            insertionSortWithModules(arr, lo, hi);
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSortWithModules(arr, aux, lo, mid);
        mergeSortWithModules(arr, aux, mid, hi);
        if (compareWithModules(arr[mid - 1], arr[mid]) <= 0) {
            return;
        }
        int leftLen = mid - lo;
        System.arraycopy(arr, lo, aux, lo, leftLen);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (compareWithModules(aux[i], arr[j]) <= 0) {
                arr[k++] = aux[i++];
            } else {
                arr[k++] = arr[j++];
            }
        }
        if (i < mid) {
            System.arraycopy(aux, i, arr, k, mid - i);
        }
    }

    public int size() {
        return count;
    }

    public ShipAPI get(int index) {
        Object ship = entries[index].ship;
        if (ship == null) {
            throw new IllegalStateException("ShipSortBuffer 槽位为空: index=" + index);
        }
        return (ShipAPI) ship;
    }

    @Nullable
    Object getRaw(int index) {
        return entries[index].ship;
    }

    public @Nullable T getCacheEntry(int index) {
        return entries[index].cacheEntry;
    }

}
