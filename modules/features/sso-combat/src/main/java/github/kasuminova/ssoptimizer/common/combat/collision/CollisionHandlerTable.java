package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.api.combat.CollisionClass;
import com.fs.starfarer.combat.CollisionHandler;
import com.fs.starfarer.combat.CollisionType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class CollisionHandlerTable {

    private static final CollisionHandler[] EMPTY_HANDLERS = new CollisionHandler[0];

    private final int classCount;

    private final CollisionHandler[] flatTable;
    private CollisionHandler[]       uniqueHandlers = EMPTY_HANDLERS;

    private int syncedMapSize;

    public CollisionHandlerTable() {
        this(CollisionClass.values().length);
    }

    CollisionHandlerTable(final int classCount) {
        this.classCount = classCount;
        this.flatTable = new CollisionHandler[classCount * classCount * 2];
    }

    public int classCount() {
        return classCount;
    }

    public int slotCount() {
        return flatTable.length;
    }

    public void register(final CollisionHandler handler, final CollisionType type) {
        if (type != null && type.one != null && type.two != null && type.relation != null) {
            final int o1 = type.one.ordinal();
            final int o2 = type.two.ordinal();
            if (o1 < classCount && o2 < classCount) {
                final int idx12 = (o1 * classCount + o2) << 1;
                final int idx21 = (o2 * classCount + o1) << 1;
                if (type.relation == CollisionType.CollisionRelation.FRIENDLY
                        || type.relation == CollisionType.CollisionRelation.ANY) {
                    flatTable[idx12] = handler;
                    flatTable[idx21] = handler;
                }
                if (type.relation == CollisionType.CollisionRelation.ENEMY
                        || type.relation == CollisionType.CollisionRelation.ANY) {
                    flatTable[idx12 | 1] = handler;
                    flatTable[idx21 | 1] = handler;
                }
            }
        }
        addUniqueHandler(handler);
        syncedMapSize++;
    }

    public CollisionHandler lookup(final int ordA, final int ordB, final boolean friendly) {
        return flatTable[((ordA * classCount + ordB) << 1) | (friendly ? 0 : 1)];
    }

    public CollisionHandler[] uniqueHandlers() {
        return uniqueHandlers;
    }

    /**
     * 若外部代码绕过 {@code registerHandler} 直接改动了底层映射，则重建扁平表与去重列表保持一致。
     */
    public void syncIfNeeded(final Map<CollisionType, CollisionHandler> map) {
        if (map.size() == syncedMapSize) {
            return;
        }
        Arrays.fill(flatTable, null);
        final List<CollisionHandler> unique = new ArrayList<>();
        for (final Map.Entry<CollisionType, CollisionHandler> entry : map.entrySet()) {
            final CollisionType type = entry.getKey();
            final CollisionHandler handler = entry.getValue();
            if (type != null && type.one != null && type.two != null && type.relation != null) {
                final int o1 = type.one.ordinal();
                final int o2 = type.two.ordinal();
                if (o1 < classCount && o2 < classCount) {
                    final int idx12 = (o1 * classCount + o2) << 1;
                    final int idx21 = (o2 * classCount + o1) << 1;
                    if (type.relation == CollisionType.CollisionRelation.FRIENDLY
                            || type.relation == CollisionType.CollisionRelation.ANY) {
                        flatTable[idx12] = handler;
                        flatTable[idx21] = handler;
                    }
                    if (type.relation == CollisionType.CollisionRelation.ENEMY
                            || type.relation == CollisionType.CollisionRelation.ANY) {
                        flatTable[idx12 | 1] = handler;
                        flatTable[idx21 | 1] = handler;
                    }
                }
            }
            if (!unique.contains(handler)) {
                unique.add(handler);
            }
        }
        this.uniqueHandlers = unique.toArray(EMPTY_HANDLERS);
        this.syncedMapSize = map.size();
    }

    private void addUniqueHandler(final CollisionHandler handler) {
        for (int i = 0; i < uniqueHandlers.length; i++) {
            final CollisionHandler existing = uniqueHandlers[i];
            if (existing == handler || (existing != null && existing.equals(handler))) {
                return;
            }
        }
        final CollisionHandler[] next = Arrays.copyOf(uniqueHandlers, uniqueHandlers.length + 1);
        next[uniqueHandlers.length] = handler;
        uniqueHandlers = next;
    }

}
