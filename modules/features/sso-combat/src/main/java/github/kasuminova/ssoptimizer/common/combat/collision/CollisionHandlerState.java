package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.combat.CollisionEntity;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;

public final class CollisionHandlerState {

    public final Reference2IntOpenHashMap<CollisionEntity> activeCounts = new Reference2IntOpenHashMap<>();

    public CollisionPairAccess probePair;

    public void decrementActiveCount(final CollisionEntity entity) {
        final int prev = this.activeCounts.getInt(entity);
        if (prev <= 1) {
            this.activeCounts.removeInt(entity);
        } else {
            this.activeCounts.put(entity, prev - 1);
        }
    }

}
