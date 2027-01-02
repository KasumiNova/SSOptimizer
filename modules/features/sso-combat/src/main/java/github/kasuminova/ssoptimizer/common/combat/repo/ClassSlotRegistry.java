package github.kasuminova.ssoptimizer.common.combat.repo;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

public final class ClassSlotRegistry {

    public static final int OBJECT_SLOT = 0;

    private static final AtomicInteger NEXT_SLOT = new AtomicInteger(1);

    private static final ClassSlotInfo OBJECT_INFO = new ClassSlotInfo(
            OBJECT_SLOT,
            new Class<?>[] {Object.class},
            new int[] {OBJECT_SLOT}
    );

    private static final ClassValue<ClassSlotInfo> REGISTRY = new ClassValue<>() {

        @Override
        protected ClassSlotInfo computeValue(final Class<?> type) {
            if (type == Object.class) {
                return OBJECT_INFO;
            }
            return buildSlotInfo(type);
        }

    };

    private ClassSlotRegistry() {
    }

    public static int slotOf(final Class<?> type) {
        if (type == Object.class) {
            return OBJECT_SLOT;
        }
        Objects.requireNonNull(type, "type");
        return REGISTRY.get(type).slotId;
    }

    public static ClassSlotInfo infoOf(final Class<?> type) {
        if (type == Object.class) {
            return OBJECT_INFO;
        }
        Objects.requireNonNull(type, "type");
        return REGISTRY.get(type);
    }

    private static ClassSlotInfo buildSlotInfo(final Class<?> type) {
        final LinkedHashSet<Class<?>> collected = new LinkedHashSet<>();
        Class<?> current = type;
        while (current != null) {
            collected.add(current);
            collectInterfaces(current, collected);
            current = current.getSuperclass();
        }

        final int selfSlot = NEXT_SLOT.getAndIncrement();
        final int count = collected.size();
        final Class<?>[] classes = new Class<?>[count];
        final int[] slots = new int[count];
        int index = 0;
        for (final Class<?> member : collected) {
            classes[index] = member;
            slots[index] = member == type ? selfSlot : slotOf(member);
            index++;
        }

        sortBySlotAscending(classes, slots);
        return new ClassSlotInfo(selfSlot, classes, slots);
    }

    private static void collectInterfaces(final Class<?> type, final Set<Class<?>> target) {
        final Class<?>[] interfaces = type.getInterfaces();
        for (final Class<?> iface : interfaces) {
            if (target.add(iface)) {
                collectInterfaces(iface, target);
            }
        }
    }

    // 继承链长度通常在 2~20 之间，插入排序可在零额外分配下同步排列两个平行数组。
    private static void sortBySlotAscending(final Class<?>[] classes, final int[] slots) {
        for (int i = 1; i < slots.length; i++) {
            final int slotKey = slots[i];
            final Class<?> classKey = classes[i];
            int j = i - 1;
            while (j >= 0 && slots[j] > slotKey) {
                slots[j + 1] = slots[j];
                classes[j + 1] = classes[j];
                j--;
            }
            slots[j + 1] = slotKey;
            classes[j + 1] = classKey;
        }
    }

    public static final class ClassSlotInfo {

        private final int        slotId;
        private final Class<?>[] hierarchy;
        private final int[]      hierarchySlots;

        ClassSlotInfo(final int slotId, final Class<?>[] hierarchy, final int[] hierarchySlots) {
            this.slotId = slotId;
            this.hierarchy = hierarchy;
            this.hierarchySlots = hierarchySlots;
        }

        public int slotId() {
            return slotId;
        }

        /**
         * 返回只读内部数组，调用方不得修改内容；元素与 {@link #hierarchySlots()} 按下标一一对应。
         */
        public Class<?>[] hierarchy() {
            return hierarchy;
        }

        /**
         * 返回只读内部数组，调用方不得修改内容；槽位按升序排列。
         */
        public int[] hierarchySlots() {
            return hierarchySlots;
        }

        @Override
        public String toString() {
            return "ClassSlotInfo{slotId=" + slotId + ", hierarchySlots=" + Arrays.toString(hierarchySlots) + '}';
        }

    }

}
