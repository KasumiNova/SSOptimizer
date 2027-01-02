package github.kasuminova.ssoptimizer.common.combat;

import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import org.apache.log4j.Logger;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 无盾或相位舰船跳过盾开启调用，并按 hullId 全局去重告警。
 */
public final class ShieldAlwaysOnGuard {

    private static final Logger LOGGER = Logger.getLogger(ShieldAlwaysOnGuard.class);

    private static final Set<String>   REPORTED_HULLS   = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean REPORTED_UNKNOWN = new AtomicBoolean();

    private ShieldAlwaysOnGuard() {
    }

    public static boolean isShieldOnOrAbsent(final ShieldAPI shield, final ShipAPI ship) {
        if (shield != null) {
            return shield.isOn();
        }
        reportNullShieldOnce(ship);
        return true;
    }

    static boolean reportNullShieldOnce(final ShipAPI ship) {
        if (ship == null) {
            if (!REPORTED_UNKNOWN.compareAndSet(false, true)) {
                return false;
            }
            LOGGER.warn("[SSOptimizer] ShieldAlwaysOn hullmod 作用于无盾舰船（身份不可用），"
                    + "已按「盾常开」处理；请检查模组船体配置（盾类型为 NONE/PHASE 时不应挂此 hullmod）");
            return true;
        }
        final String rawHullId = ship.getHullSpec() == null ? null : ship.getHullSpec().getHullId();
        final String hullId = (rawHullId == null || rawHullId.isEmpty()) ? "?" : rawHullId;
        if (!REPORTED_HULLS.add(hullId)) {
            return false;
        }
        LOGGER.warn(String.format(
                "[SSOptimizer] ShieldAlwaysOn hullmod 作用于无盾舰船（hull=%s），已按「盾常开」处理；"
                        + "请检查模组船体配置（盾类型为 NONE/PHASE 时不应挂此 hullmod）",
                hullId));
        return true;
    }

    public static void resetForTesting() {
        REPORTED_HULLS.clear();
        REPORTED_UNKNOWN.set(false);
    }

}
