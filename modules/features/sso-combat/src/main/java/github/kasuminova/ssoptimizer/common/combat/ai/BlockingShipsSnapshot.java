package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.Ship;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 主线程在并行 AI 启动前一次性构建的不可变阻塞舰船快照，同时预热舰船与残骸的 {@link Bounds} 坐标缓存，
 * 避免多个工作线程在 {@code AIUtils.areHulksInTheWay} 中重复遍历对象库或并发改写 {@code Bounds}。
 *
 * <p>快照数组按主线程顺序复用（仅在 {@code prepareForParallelAi} 写入、{@code clear()} 后下帧重写），
 * 在 {@code ParallelAiDispatcher.awaitAll()} 同步屏障期间由 workers 只读，因此无需每帧新建数组。
 * 读者必须通过 {@link #currentLength()} 获取有效元素个数：底层数组可能长于当前帧的有效长度，
 * 且缩短时已将尾部置 {@code null} 防止旧 Ship 滞留。</p>
 */
public final class BlockingShipsSnapshot {

    /**
     * 仅主线程读写的容量保留数组；{@link #snapshot} 在同步窗口外为 null，避免窗口外被读者当作有效快照。
     */
    private static volatile @Nullable Ship @Nullable [] retainedBuffer;
    private static volatile @Nullable Ship @Nullable [] snapshot;

    private static volatile int snapshotLength;

    private BlockingShipsSnapshot() {
    }

    @SuppressWarnings("unchecked")
    public static void prepareForParallelAi(final @Nullable CombatEngine engine) {
        if (engine == null) {
            clear();
            return;
        }
        // 先撤销旧快照发布，防止未经过 clear() 连续重建时读者看到正在覆写的数组。
        final int prevLength = snapshotLength;
        snapshot = null;
        snapshotLength = 0;
        final List<Ship> allShips = engine.getObjects().getList(Ship.class);
        final int n = allShips.size();
        @Nullable Ship[] buffer = retainedBuffer;
        if (buffer == null) {
            buffer = new @Nullable Ship[Math.max(64, n)];
        } else if (buffer.length < n) {
            buffer = new @Nullable Ship[Math.max(n, buffer.length << 1)];
        }
        int count = 0;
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
                    buffer[count++] = ship;
                }
            }
        }
        // 仅需清掉上一帧写入的有效尾部；clear() 已将更早尾部置 null，避免每帧线性扫长数组。
        for (int i = count, len = Math.min(prevLength, buffer.length); i < len; i++) {
            buffer[i] = null;
        }
        retainedBuffer = buffer;
        // 先写有效长度，再通过 volatile snapshot 发布（与读者先读 currentBuffer 再读 currentLength 配对）。
        snapshotLength = count;
        snapshot = buffer;
    }

    public static void clear() {
        final @Nullable Ship[] buffer = snapshot;
        final int len = snapshotLength;
        snapshot = null;
        snapshotLength = 0;
        if (buffer != null) {
            for (int i = 0; i < len && i < buffer.length; i++) {
                buffer[i] = null;
            }
        }
    }

    /**
     * 返回当前帧快照的有效元素个数；读者应先读取非空 {@link #currentBuffer()} 再读取本方法，
     * 形成 release-acquire 顺序，且不得将底层数组长度当作有效长度。
     */
    public static int currentLength() {
        return snapshotLength;
    }

    /**
     * 返回当前帧复用的快照底层数组；仅在并行同步窗口内只读，有效长度为 {@link #currentLength()}。
     * 无快照时返回 {@code null}。
     */
    public static @Nullable Ship @Nullable [] currentBuffer() {
        return snapshot;
    }

}
