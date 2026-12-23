package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponType;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

public final class EmptySlotCache {
    private static final WeaponSlotAPI[] EMPTY_ARRAY = new WeaponSlotAPI[0];

    private static final class CachedSlots {
        int weaponCount;
        WeaponSlotAPI[] coverSlots;
    }

    private final IdentityHashMap<ShipAPI, CachedSlots> cache = new IdentityHashMap<>(256);
    private final ArrayList<WeaponSlotAPI> scratchSlots = new ArrayList<>(32);
    private final ArrayList<WeaponSlotAPI> scratchResult = new ArrayList<>(16);

    public void clear() {
        cache.clear();
    }

    public WeaponSlotAPI[] getEmptyCoverSlots(ShipAPI ship, List<WeaponAPI> weapons,
                                              float renderOffsetX, float renderOffsetY) {
        if (cache.size() > 2048) {
            cache.clear();
        }
        int weaponCount = weapons.size();
        CachedSlots cached = cache.get(ship);
        if (cached != null && cached.weaponCount == weaponCount) {
            return cached.coverSlots;
        }

        scratchSlots.clear();
        scratchSlots.addAll(ship.getHullSpec().getAllWeaponSlotsCopy());
        for (int i = 0; i < weaponCount; i++) {
            WeaponAPI weapon = weapons.get(i);
            if (!scratchSlots.remove(weapon.getSlot())) {
                Vector2f wLoc = weapon.getLocation();
                float wx = wLoc.x + renderOffsetX;
                float wy = wLoc.y + renderOffsetY;
                for (int j = scratchSlots.size() - 1; j >= 0; j--) {
                    WeaponSlotAPI slot = scratchSlots.get(j);
                    Vector2f sLoc = slot.computePosition(ship);
                    float dx = (sLoc.x + renderOffsetX) - wx;
                    float dy = (sLoc.y + renderOffsetY) - wy;
                    if (dx * dx + dy * dy <= 1.0f) {
                        scratchSlots.remove(j);
                        break;
                    }
                }
            }
        }

        scratchResult.clear();
        for (int i = 0, n = scratchSlots.size(); i < n; i++) {
            WeaponSlotAPI slot = scratchSlots.get(i);
            if (isCoverEligible(slot)) {
                scratchResult.add(slot);
            }
        }

        WeaponSlotAPI[] result = scratchResult.isEmpty()
                ? EMPTY_ARRAY
                : scratchResult.toArray(new WeaponSlotAPI[0]);
        if (cached == null) {
            cached = new CachedSlots();
            cache.put(ship, cached);
        }
        cached.weaponCount = weaponCount;
        cached.coverSlots = result;
        return result;
    }

    public static boolean isCoverEligible(WeaponSlotAPI slot) {
        return !slot.isDecorative()
                && !slot.isHidden()
                && !slot.isSystemSlot()
                && slot.getWeaponType() != WeaponType.LAUNCH_BAY
                && !slot.isStationModule()
                && !slot.isBuiltIn();
    }
}
