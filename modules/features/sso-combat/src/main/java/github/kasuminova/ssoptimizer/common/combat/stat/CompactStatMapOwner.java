package github.kasuminova.ssoptimizer.common.combat.stat;

/**
 * 供 {@link CompactStatModHashMapView} 访问 {@code MutableStat} 与 {@code StatBonus} 内部紧凑属性槽的桥接接口。
 * 由 ASM 处理器在类加载期织入目标类，避免反射与外部暴露内部存储类型。
 */
public interface CompactStatMapOwner {
    int SLOT_FLAT = 0;
    int SLOT_PERCENT = 1;
    int SLOT_MULT = 2;

    /**
     * 获取指定槽位的底层紧凑映射。
     *
     * @param slot   槽位编号（{@link #SLOT_FLAT} / {@link #SLOT_PERCENT} / {@link #SLOT_MULT}）
     * @param create 为 {@code true} 时若槽位为 {@code null} 则懒创建；为 {@code false} 时直接返回当前引用（可能为 {@code null}）
     */
    CompactStatModMap ssoptimizer$getMapSlot(int slot, boolean create);

    /**
     * 当调用方通过 {@code getFlatMods()} / {@code getFlatBonuses()} 返回的视图直接修改内容时，通知宿主标记需要重算。
     */
    void ssoptimizer$markDirtyFromMapView();
}
