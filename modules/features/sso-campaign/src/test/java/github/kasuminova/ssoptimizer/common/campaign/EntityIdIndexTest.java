package github.kasuminova.ssoptimizer.common.campaign;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class EntityIdIndexTest {

    private static final class StubEntity {

        @Nullable
        String        id;
        final boolean managed;

        StubEntity(final @Nullable String id, final boolean managed) {
            this.id = id;
            this.managed = managed;
        }

        @Nullable
        String id() {
            return id;
        }

    }

    @Test
    void renameUpdatesExactAndCaseInsensitiveLookupsAndClearsOldKey() {
        final EntityIdIndex<StubEntity> index = new EntityIdIndex<>();
        final Map<String, StubEntity> exactMap = new HashMap<>();
        final StubEntity debris = new StubEntity("debris_auto_1", true);

        index.put(debris.id, debris, true);
        exactMap.put(debris.id, debris);

        final String oldId = debris.id;
        debris.id = "tania_Debris_True_Location";
        index.rename(debris, oldId, debris.id);
        EntityIdIndex.syncExactMapOnRename(index, exactMap, debris, oldId, debris.id);

        assertNull(index.get("debris_auto_1", StubEntity::id));
        assertNull(index.get("DEBRIS_AUTO_1", StubEntity::id));
        assertNull(exactMap.get("debris_auto_1"));

        assertSame(debris, index.get("tania_Debris_True_Location", StubEntity::id));
        assertSame(debris, index.get("tania_debris_true_location", StubEntity::id));
        assertSame(debris, index.get("TANIA_DEBRIS_TRUE_LOCATION", StubEntity::id));
        assertSame(debris, exactMap.get("tania_Debris_True_Location"));
    }

    @Test
    void renameHandlesNullInitialIdAndClearingToNull() {
        final EntityIdIndex<StubEntity> index = new EntityIdIndex<>();
        final StubEntity entity = new StubEntity(null, true);

        index.put(null, entity, true);
        assertNull(index.get("custom_id", StubEntity::id));

        entity.id = "Custom_Id";
        index.rename(entity, null, "Custom_Id");
        assertSame(entity, index.get("custom_id", StubEntity::id));

        entity.id = null;
        index.rename(entity, "Custom_Id", null);
        assertNull(index.get("Custom_Id", StubEntity::id));
        assertNull(index.get("custom_id", StubEntity::id));
    }

    @Test
    void duplicateExactIdsRestoreSurvivingEntityOnRemoveOrRename() {
        final EntityIdIndex<StubEntity> index = new EntityIdIndex<>();
        final Map<String, StubEntity> exactMap = new HashMap<>();
        final StubEntity first = new StubEntity("shared_id", true);
        final StubEntity second = new StubEntity("shared_id", true);
        final StubEntity third = new StubEntity("shared_id", true);

        index.putAll(List.of(first, second, third), e -> e.managed, StubEntity::id);
        exactMap.put("shared_id", third);

        assertSame(third, index.get("shared_id", StubEntity::id));

        index.remove("shared_id", second);
        EntityIdIndex.syncExactMapOnRemove(index, exactMap, "shared_id", second);
        assertSame(third, index.get("shared_id", StubEntity::id));
        assertSame(third, exactMap.get("shared_id"));

        third.id = "renamed_id";
        index.rename(third, "shared_id", "renamed_id");
        EntityIdIndex.syncExactMapOnRename(index, exactMap, third, "shared_id", "renamed_id");
        assertSame(first, index.get("shared_id", StubEntity::id));
        assertSame(first, index.get("SHARED_ID", StubEntity::id));
        assertSame(first, exactMap.get("shared_id"));
        assertSame(third, index.get("renamed_id", StubEntity::id));

        index.remove("shared_id", first);
        EntityIdIndex.syncExactMapOnRemove(index, exactMap, "shared_id", first);
        assertNull(index.get("shared_id", StubEntity::id));
        assertNull(exactMap.get("shared_id"));
    }

    @Test
    void caseFoldedCollisionsPreferExactMatchAndRecoverOnRemove() {
        final EntityIdIndex<StubEntity> index = new EntityIdIndex<>();
        final StubEntity lower = new StubEntity("alpha", true);
        final StubEntity upper = new StubEntity("ALPHA", true);

        index.put(lower.id, lower, true);
        index.put(upper.id, upper, true);

        assertSame(lower, index.get("alpha", StubEntity::id));
        assertSame(upper, index.get("ALPHA", StubEntity::id));
        assertSame(upper, index.get("Alpha", StubEntity::id));

        index.remove("ALPHA", upper);
        assertNull(index.getExact("ALPHA"));
        assertSame(lower, index.get("Alpha", StubEntity::id));
        assertSame(lower, index.get("ALPHA", StubEntity::id));
    }

    @Test
    void unmanagedEntityFallsBackToLiveIdScanWithoutStaleCache() {
        final EntityIdIndex<StubEntity> index = new EntityIdIndex<>();
        final StubEntity custom = new StubEntity("InitialId", false);

        index.put(custom.id, custom, false);
        assertSame(custom, index.get("initialid", StubEntity::id));

        custom.id = "MutatedWithoutHook";
        assertNull(index.get("InitialId", StubEntity::id));
        assertSame(custom, index.get("mutatedwithouthook", StubEntity::id));

        index.remove(custom.id, custom);
        assertNull(index.get("mutatedwithouthook", StubEntity::id));
    }

}
