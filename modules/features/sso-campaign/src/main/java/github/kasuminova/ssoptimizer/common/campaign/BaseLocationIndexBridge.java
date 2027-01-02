package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import org.jspecify.annotations.Nullable;

import java.util.Collection;

public interface BaseLocationIndexBridge {

    void ssoptimizer$onEntityRenamed(@Nullable SectorEntityToken entity, @Nullable String oldId, @Nullable String newId);

    boolean ssoptimizer$containsEntityForEngine(SectorEntityToken entity, Object engine);

    void ssoptimizer$onEntityTagAdded(@Nullable SectorEntityToken entity, @Nullable String tag);

    void ssoptimizer$onEntityTagRemoved(@Nullable SectorEntityToken entity, @Nullable String tag);

    void ssoptimizer$onEntityTagsCleared(@Nullable SectorEntityToken entity, @Nullable Collection<String> previousTags);

}
