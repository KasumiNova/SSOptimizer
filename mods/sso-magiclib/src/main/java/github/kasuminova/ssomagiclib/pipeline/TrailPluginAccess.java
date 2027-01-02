package github.kasuminova.ssomagiclib.pipeline;

import com.fs.starfarer.api.combat.CombatEngineLayers;

public interface TrailPluginAccess {

    boolean ssoHasLayerEntries(CombatEngineLayers layer);

    void ssoCollectLayer(CombatEngineLayers layer,
                         TrailFrameData data,
                         float llx,
                         float lly,
                         float vpMaxX,
                         float vpMaxY,
                         boolean everythingNear);

}
