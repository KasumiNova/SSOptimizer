package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.EmpArcEntityAPI;
import com.fs.starfarer.renderers.BeamRenderer;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.awt.Color;
import java.util.List;

@Mixin(targets = GameClassNames.EMP_ARC_GRAPHIC_DOTTED, remap = false)
public interface EmpArcGraphicAccessor {

    @Accessor("beamVisual")
    BeamRenderer.BeamVisual ssoptimizer$getBeamVisual();

    @Accessor("points")
    List<Vector2f> ssoptimizer$getPoints();

    @Accessor("interpolatedPoints")
    List<Vector2f> ssoptimizer$getInterpolatedPoints();

    @Accessor("fader")
    Fader ssoptimizer$getInterpolateFader();

    @Accessor("sprite")
    Sprite ssoptimizer$getSprite();

    @Accessor("length")
    float ssoptimizer$getLength();

    @Accessor("coreColor")
    Color ssoptimizer$getCoreColor();

    @Accessor("fringeColor")
    Color ssoptimizer$getFringeColor();

    @Accessor("width")
    float ssoptimizer$getWidth();

    @Accessor("renderGlowAtStart")
    boolean ssoptimizer$isRenderGlowAtStart();

    @Accessor("renderGlowAtEnd")
    boolean ssoptimizer$isRenderGlowAtEnd();

    @Accessor("fadedOutAtStart")
    boolean ssoptimizer$isFadedOutAtStart();

    @Accessor("coreWidthOverride")
    float ssoptimizer$getCoreWidthOverride();

    @Accessor("params")
    EmpArcEntityAPI.EmpArcParams ssoptimizer$getParams();

}
