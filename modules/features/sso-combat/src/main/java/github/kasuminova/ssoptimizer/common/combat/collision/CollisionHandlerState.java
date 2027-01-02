package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.combat.CollisionEntity;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

public final class CollisionHandlerState {

    public final Reference2IntOpenHashMap<CollisionEntity> activeCounts = new Reference2IntOpenHashMap<>();

    public @Nullable CollisionPairAccess probePair;

    public void decrementActiveCount(final @Nullable CollisionEntity entity) {
        if (entity == null) {
            return;
        }
        final int prev = this.activeCounts.getInt(entity);
        if (prev <= 1) {
            this.activeCounts.removeInt(entity);
        } else {
            this.activeCounts.put(entity, prev - 1);
        }
    }

}
