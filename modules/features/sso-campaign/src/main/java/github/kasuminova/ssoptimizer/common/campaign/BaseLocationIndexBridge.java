package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.api.campaign.SectorEntityToken;

import java.util.Collection;

public interface BaseLocationIndexBridge {

    void ssoptimizer$onEntityRenamed(SectorEntityToken entity, String oldId, String newId);

    boolean ssoptimizer$containsEntityForEngine(SectorEntityToken entity, Object engine);

    void ssoptimizer$onEntityTagAdded(SectorEntityToken entity, String tag);

    void ssoptimizer$onEntityTagRemoved(SectorEntityToken entity, String tag);

    void ssoptimizer$onEntityTagsCleared(SectorEntityToken entity, Collection<String> previousTags);

}
