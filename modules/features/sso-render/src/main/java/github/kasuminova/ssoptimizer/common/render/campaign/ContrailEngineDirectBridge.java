package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.loading.specs.EngineSlot;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;

public interface ContrailEngineDirectBridge {

    int ssoptimizer$getRemovalGeneration();

    ContrailEngineV2.Contrail ssoptimizer$initContrailDirect(
                                                             Object source,
                                                             Color color,
                                                             float width,
                                                             float duration,
                                                             float minSegLength,
                                                             float maxSegLength,
                                                             float widthMultiplier,
                                                             ContrailEngine.ContrailWidthMode mode,
                                                             EngineSlot.BlendMode blendMode,
                                                             boolean autoCleanup);

    void ssoptimizer$addPointDirect(ContrailEngineV2.Contrail contrail,
                                    Vector2f point,
                                    Vector2f vel,
                                    float brightness);

}
