package github.kasuminova.ssoglib.pipeline;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.WeaponAPI.WeaponType;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.List;

public final class EmptySlotCache {

    private static final float           DEG_TO_RAD   = (float) (Math.PI / 180.0);
    private static final WeaponSlotAPI[] EMPTY_SLOTS  = new WeaponSlotAPI[0];
    private static final float[]         EMPTY_FLOATS = new float[0];
    private static final int[]           EMPTY_INTS   = new int[0];
    public static final CoverSlots       EMPTY        = new CoverSlots(EMPTY_SLOTS, EMPTY_FLOATS, EMPTY_FLOATS, EMPTY_FLOATS, EMPTY_INTS);

    public static final class CoverSlots {

        public final WeaponSlotAPI[] slots;

        public final float[] localX;
        public final float[] localY;
        public final float[] slotAngle;
        public final int[]   coverSlotIndex;

        public final int count;

        CoverSlots(WeaponSlotAPI[] slots, float[] localX, float[] localY,
                   float[] slotAngle, int[] coverSlotIndex) {
            this.slots = slots;
            this.localX = localX;
            this.localY = localY;
            this.slotAngle = slotAngle;
            this.coverSlotIndex = coverSlotIndex;
            this.count = slots.length;
        }

    }

    private final ArrayList<WeaponSlotAPI> scratchSlots  = new ArrayList<>(32);
    private final ArrayList<WeaponSlotAPI> scratchResult = new ArrayList<>(16);

    public void clear() {
        scratchSlots.clear();
        scratchResult.clear();
    }

    public CoverSlots computeEmptyCoverSlots(ShipAPI ship, List<WeaponAPI> weapons,
                                             float shipX, float shipY, float shipFacingDeg) {
        int weaponCount = weapons.size();
        scratchSlots.clear();
        scratchSlots.addAll(ship.getHullSpec().getAllWeaponSlotsCopy());
        float shipCos = 0.0f;
        float shipSin = 0.0f;
        boolean trigReady = false;

        for (int i = 0; i < weaponCount; i++) {
            WeaponAPI weapon = weapons.get(i);
            if (!scratchSlots.remove(weapon.getSlot())) {
                if (!trigReady) {
                    float rad = shipFacingDeg * DEG_TO_RAD;
                    shipCos = (float) Math.cos(rad);
                    shipSin = (float) Math.sin(rad);
                    trigReady = true;
                }
                Vector2f wLoc = weapon.getLocation();
                float wx = wLoc.x;
                float wy = wLoc.y;
                for (int j = scratchSlots.size() - 1; j >= 0; j--) {
                    WeaponSlotAPI slot = scratchSlots.get(j);
                    Vector2f sLocal = slot.getLocation();
                    float sx = shipX + sLocal.x * shipCos - sLocal.y * shipSin;
                    float sy = shipY + sLocal.x * shipSin + sLocal.y * shipCos;
                    float dx = sx - wx;
                    float dy = sy - wy;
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

        int resultCount = scratchResult.size();
        if (resultCount == 0) {
            return EMPTY;
        }
        WeaponSlotAPI[] slots = new WeaponSlotAPI[resultCount];
        float[] localX = new float[resultCount];
        float[] localY = new float[resultCount];
        float[] slotAngle = new float[resultCount];
        int[] coverSlotIndex = new int[resultCount];
        for (int i = 0; i < resultCount; i++) {
            WeaponSlotAPI slot = scratchResult.get(i);
            slots[i] = slot;
            Vector2f sLocal = slot.getLocation();
            localX[i] = sLocal.x;
            localY[i] = sLocal.y;
            slotAngle[i] = slot.getAngle();
            coverSlotIndex[i] = resolveCoverSlotIndex(slot);
        }
        return new CoverSlots(slots, localX, localY, slotAngle, coverSlotIndex);
    }

    public static int resolveCoverSlotIndex(WeaponSlotAPI slot) {
        int base = slot.isHardpoint() ? 0 : 3;
        return switch (slot.getSlotSize()) {
            case SMALL -> base;
            case MEDIUM -> base + 1;
            default -> base + 2;
        };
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
