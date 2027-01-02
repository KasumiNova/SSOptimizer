package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.Ship;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 主线程在并行 AI 启动前一次性构建的不可变阻塞舰船快照，同时预热舰船与残骸的 {@link Bounds} 坐标缓存，
 * 避免多个工作线程在 {@code AIUtils.areHulksInTheWay} 中重复遍历对象库或并发改写 {@code Bounds}。
 */
public final class BlockingShipsSnapshot {

    private static final Ship[]          EMPTY   = new Ship[0];
    private static final ArrayList<Ship> SCRATCH = new ArrayList<>(64);

    private static volatile Ship @Nullable [] currentSnapshot;

    private BlockingShipsSnapshot() {
    }

    @SuppressWarnings("unchecked")
    public static void prepareForParallelAi(final @Nullable CombatEngine engine) {
        if (engine == null) {
            currentSnapshot = null;
            return;
        }
        final List<Ship> allShips = engine.getObjects().getList(Ship.class);
        final int n = allShips.size();
        SCRATCH.clear();
        for (int i = 0; i < n; i++) {
            final Ship ship = allShips.get(i);
            if (ship == null) {
                continue;
            }
            // 对所有非战机舰船与残骸预先刷新一次精确边界，配合 Bounds 缓存避免工作线程并发改写。
            if (!ship.isFighter()) {
                final Bounds exactBounds = ship.getExactBounds();
                if (exactBounds != null) {
                    exactBounds.rotateAndTranslate(ship.getFacing(), ship.getLocation());
                }
                if ((ship.isHulk() && ship.getStationSlot() == null) || !ship.isTargetable()) {
                    SCRATCH.add(ship);
                }
            }
        }
        currentSnapshot = SCRATCH.isEmpty() ? EMPTY : SCRATCH.toArray(new Ship[0]);
        SCRATCH.clear();
    }

    public static void clear() {
        currentSnapshot = null;
    }

    public static Ship @Nullable [] currentOrNull() {
        return currentSnapshot;
    }

}
