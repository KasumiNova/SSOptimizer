package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.combat.BoundsAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import github.kasuminova.ssoptimizer.api.geometry.PolygonTriangulator;
import org.lwjgl.util.vector.Vector2f;

import java.util.IdentityHashMap;
import java.util.List;

public final class ShipGlibCache<T> {
    private static final int MAX_ENTRIES = 2048;
    private static final WeaponAPI[] EMPTY_WEAPONS = new WeaponAPI[0];
    private static final float[] EMPTY_TRIS = new float[0];

    public static final class ChannelTexEntry<T> {
        public int mask = -1;
        public T matEntry;
        public T normEntry;
        public T surfEntry;
        public int matTexId;
        public int normTexId;
        public int surfTexId;
        public float normMagnitude = 1.0f;
        public boolean allLoaded;
    }

    public static final class WeaponCacheEntry<T> {
        public final WeaponAPI weapon;
        public boolean isHardpoint;
        public boolean isDecoBeam;
        public boolean hasBarrel;
        public boolean hasUnder;
        public boolean hasMain;

        public String lastWpnOvd;
        public int lastWpnMask = -1;
        public int lastAnimFrame = -1;

        public T underMat;
        public T underNorm;
        public T underSurf;
        public int underMatTexId;
        public int underNormTexId;
        public int underSurfTexId;
        public float underNormMagnitude = 1.0f;

        public T barrelMat;
        public T barrelNorm;
        public T barrelSurf;
        public int barrelMatTexId;
        public int barrelNormTexId;
        public int barrelSurfTexId;
        public float barrelNormMagnitude = 1.0f;

        public T mainMat;
        public T mainNorm;
        public T mainSurf;
        public int mainMatTexId;
        public int mainNormTexId;
        public int mainSurfTexId;
        public float mainNormMagnitude = 1.0f;

        public boolean staticAllLoaded;
        public boolean mainAllLoaded;

        public WeaponCacheEntry(WeaponAPI weapon) {
            this.weapon = weapon;
        }
    }

    public static final class ShipCacheEntry<T> {
        public T shipMat;
        public T shipNorm;
        public T shipSurf;
        public int shipMatTexId;
        public int shipNormTexId;
        public int shipSurfTexId;
        public float shipNormMagnitude = 1.0f;
        public String lastShipOvd;
        public int lastShipMask = -1;
        public boolean shipAllLoaded;

        public BoundsAPI lastBounds;
        public int lastBoundsSegCount = -1;
        public double lastBoundsChecksum = Double.NaN;
        public float[] stencilLocalTrisXy;

        public int lastAllWeaponCount = -1;
        public WeaponAPI lastFirstWeapon;
        public WeaponAPI lastLastWeapon;
        public WeaponAPI[] visibleWeapons = EMPTY_WEAPONS;
        public WeaponCacheEntry<T>[] weaponEntries;
    }

    private final IdentityHashMap<ShipAPI, ShipCacheEntry<T>> shipMap = new IdentityHashMap<>(256);
    private int cachedEpoch = -1;

    public void syncEpoch(int textureEpoch) {
        if (cachedEpoch != textureEpoch) {
            shipMap.clear();
            cachedEpoch = textureEpoch;
        }
    }

    public void clear() {
        shipMap.clear();
    }

    public ShipCacheEntry<T> getOrCreate(ShipAPI ship) {
        if (shipMap.size() > MAX_ENTRIES) {
            shipMap.clear();
        }
        ShipCacheEntry<T> entry = shipMap.get(ship);
        if (entry == null) {
            entry = new ShipCacheEntry<>();
            shipMap.put(ship, entry);
        }
        return entry;
    }

    public static float[] resolveStencilTriangles(ShipCacheEntry<?> entry,
                                                  BoundsAPI bounds,
                                                  PolygonTriangulator triangulator) {
        if (bounds == null || triangulator == null) {
            return EMPTY_TRIS;
        }
        List<BoundsAPI.SegmentAPI> origSegs = bounds.getOrigSegments();
        int segCount = origSegs != null ? origSegs.size() : 0;
        if (segCount < 3) {
            entry.lastBounds = bounds;
            entry.lastBoundsSegCount = segCount;
            entry.lastBoundsChecksum = 0.0;
            entry.stencilLocalTrisXy = EMPTY_TRIS;
            return EMPTY_TRIS;
        }

        double checksum = 0.0;
        for (int i = 0; i < segCount; i++) {
            Vector2f p1 = origSegs.get(i).getP1();
            checksum = checksum * 1.000003 + p1.x + p1.y * 1.37;
        }

        if (entry.lastBounds == bounds
                && entry.lastBoundsSegCount == segCount
                && Double.doubleToLongBits(entry.lastBoundsChecksum) == Double.doubleToLongBits(checksum)
                && entry.stencilLocalTrisXy != null) {
            return entry.stencilLocalTrisXy;
        }

        float[] contourXy = new float[segCount * 2];
        for (int i = 0; i < segCount; i++) {
            Vector2f p1 = origSegs.get(i).getP1();
            contourXy[i * 2] = p1.x;
            contourXy[i * 2 + 1] = p1.y;
        }
        float[] rawTris = triangulator.triangulate(contourXy, segCount);
        float[] tris = (rawTris != null && rawTris.length >= 6) ? rawTris : EMPTY_TRIS;
        entry.lastBounds = bounds;
        entry.lastBoundsSegCount = segCount;
        entry.lastBoundsChecksum = checksum;
        entry.stencilLocalTrisXy = tris;
        return tris;
    }

    @SuppressWarnings("unchecked")
    public void syncVisibleWeapons(ShipCacheEntry<T> entry, List<WeaponAPI> allWeapons) {
        int allSize = allWeapons.size();
        WeaponAPI first = allSize > 0 ? allWeapons.get(0) : null;
        WeaponAPI last = allSize > 0 ? allWeapons.get(allSize - 1) : null;
        if (entry.lastAllWeaponCount == allSize
                && entry.lastFirstWeapon == first
                && entry.lastLastWeapon == last
                && entry.weaponEntries != null) {
            return;
        }

        int visibleCount = 0;
        for (int i = 0; i < allSize; i++) {
            WeaponSlotAPI slot = allWeapons.get(i).getSlot();
            if (slot != null && !slot.isHidden()) {
                visibleCount++;
            }
        }

        IdentityHashMap<WeaponAPI, WeaponCacheEntry<T>> previous = null;
        if (entry.weaponEntries != null && entry.weaponEntries.length > 0) {
            previous = new IdentityHashMap<>(entry.weaponEntries.length * 2);
            for (WeaponCacheEntry<T> old : entry.weaponEntries) {
                previous.put(old.weapon, old);
            }
        }

        WeaponAPI[] visible = visibleCount == 0 ? EMPTY_WEAPONS : new WeaponAPI[visibleCount];
        WeaponCacheEntry<T>[] entries = (WeaponCacheEntry<T>[]) new WeaponCacheEntry<?>[visibleCount];
        int dst = 0;
        for (int i = 0; i < allSize; i++) {
            WeaponAPI weapon = allWeapons.get(i);
            WeaponSlotAPI slot = weapon.getSlot();
            if (slot == null || slot.isHidden()) {
                continue;
            }
            visible[dst] = weapon;
            WeaponCacheEntry<T> we = previous != null ? previous.get(weapon) : null;
            if (we == null) {
                we = new WeaponCacheEntry<>(weapon);
                we.isHardpoint = slot.isHardpoint();
                we.isDecoBeam = weapon.isDecorative() && weapon.isBeam();
                we.hasUnder = weapon.getUnderSpriteAPI() != null;
                we.hasBarrel = weapon.getBarrelSpriteAPI() != null;
                we.hasMain = weapon.getSprite() != null;
            }
            entries[dst] = we;
            dst++;
        }

        entry.lastAllWeaponCount = allSize;
        entry.lastFirstWeapon = first;
        entry.lastLastWeapon = last;
        entry.visibleWeapons = visible;
        entry.weaponEntries = entries;
    }
}
