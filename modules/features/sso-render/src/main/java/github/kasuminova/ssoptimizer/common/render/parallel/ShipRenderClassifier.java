package github.kasuminova.ssoptimizer.common.render.parallel;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.BeamWeapon;
import com.fs.starfarer.combat.entities.ship.FighterBay;
import com.fs.starfarer.combat.entities.ship.FighterLaunchBay;
import com.fs.starfarer.combat.entities.ship.MissileWeapon;
import com.fs.starfarer.combat.entities.ship.PlasmaWeapon;
import com.fs.starfarer.combat.entities.ship.ShipSlotEntity;
import com.fs.starfarer.combat.systems.ShipSystemBase;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipAccessor;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

/**
 * 判定战斗图层与单个渲染实体是否满足无跨船写竞争、无外部自定义渲染钩子的跨层并行录制准入条件。
 */
public final class ShipRenderClassifier {
    /** 按舰船平均绘制耗时从重到轻排列（LPT），使主力舰在并行批次起始即被各核心领走。 */
    public static final CombatEngineLayers[] LPT_PARALLEL_LAYERS = {
            CombatEngineLayers.CAPITAL_SHIPS_LAYER,
            CombatEngineLayers.CRUISERS_LAYER,
            CombatEngineLayers.UNDER_SHIPS_LAYER,
            CombatEngineLayers.DESTROYERS_LAYER,
            CombatEngineLayers.PHASED_SHIPS_LAYER,
            CombatEngineLayers.FRIGATES_LAYER,
            CombatEngineLayers.FIGHTERS_LAYER
    };

    private static final int[] LAYER_ORDINAL_TO_PLAN_SLOT = buildLayerPlanSlotTable();

    private static final ClassValue<Boolean> SAFE_SLOT_ENTITY = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return type == BeamWeapon.class
                    || type == MissileWeapon.class
                    || type == PlasmaWeapon.class
                    || type == FighterBay.class
                    || type == FighterLaunchBay.class;
        }
    };

    private ShipRenderClassifier() {
    }

    private static int[] buildLayerPlanSlotTable() {
        final CombatEngineLayers[] all = CombatEngineLayers.values();
        final int[] table = new int[all.length];
        Arrays.fill(table, -1);
        for (int slot = 0; slot < LPT_PARALLEL_LAYERS.length; slot++) {
            table[LPT_PARALLEL_LAYERS[slot].ordinal()] = slot;
        }
        return table;
    }

    public static int planSlotOf(final CombatEngineLayers layer) {
        if (layer == null) {
            return -1;
        }
        final int ord = layer.ordinal();
        return (ord >= 0 && ord < LAYER_ORDINAL_TO_PLAN_SLOT.length) ? LAYER_ORDINAL_TO_PLAN_SLOT[ord] : -1;
    }

    public static boolean isParallelEligibleLayer(final CombatEngineLayers layer) {
        return planSlotOf(layer) >= 0;
    }

    public static boolean isParallelEligibleItem(final Object item, final CombatEngineLayers layer) {
        if (item == null || item.getClass() != Ship.class) {
            return false;
        }
        final Ship ship = (Ship) item;
        // 仅在起飞前 4 秒或降落动画期间 renderShadow 会调用 launchingShip.clipToShip，其余飞行期可安全并行。
        if (ship.getLaunchingShip() != null
                && (ship.isLanding()
                || (ship.isAnimatedLaunch()
                && ((ShipAccessor) (Object) ship).ssoptimizer$getSinceLaunch() < 4.0f))) {
            return false;
        }
        if (ParallelShipSliceCoordinator.hasShipRenderListener(ship)) {
            return false;
        }
        if (isSystemActiveOnLayer(ship.getSystem(), layer)
                || isSystemActiveOnLayer(ship.getPhaseCloak(), layer)
                || isSystemActiveOnLayer(ship.getTravelDrive(), layer)) {
            return false;
        }
        final List<ShipSlotEntity> modules = ship.getModules();
        if (modules != null) {
            for (int i = 0, size = modules.size(); i < size; i++) {
                final ShipSlotEntity module = modules.get(i);
                if (module != null && !SAFE_SLOT_ENTITY.get(module.getClass())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isSystemActiveOnLayer(final ShipSystemBase system, final CombatEngineLayers layer) {
        if (system == null) {
            return false;
        }
        final EnumSet<CombatEngineLayers> activeLayers = system.getActiveLayers();
        return activeLayers != null && activeLayers.contains(layer);
    }
}
