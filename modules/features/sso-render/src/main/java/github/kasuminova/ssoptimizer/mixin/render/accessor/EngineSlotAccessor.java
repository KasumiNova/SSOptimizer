package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.starfarer.combat.entities.Engine.EngineGlowType;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.awt.Color;

@Mixin(targets = GameClassNames.ENGINE_SLOT_DOTTED)
public interface EngineSlotAccessor {

    @Invoker(value = "isOmegaMode", remap = false)
    boolean ssoptimizer$isOmegaMode();

    @Invoker(value = "isWithSpread", remap = false)
    boolean ssoptimizer$isWithSpread();

    @Invoker(value = "isSystemActivated", remap = false)
    boolean ssoptimizer$isSystemActivated();

    @Invoker(value = "computeMidArcAngle", remap = false)
    float ssoptimizer$computeMidArcAngle(float facing);

    @Invoker(value = "computePosition", remap = false)
    Vector2f ssoptimizer$computePosition(Vector2f destination, float facing);

    @Invoker(value = "getMaxSpread", remap = false)
    float ssoptimizer$getMaxSpread();

    @Invoker(value = "getColor", remap = false)
    Color ssoptimizer$getColor();

    @Invoker(value = "getLength", remap = false)
    float ssoptimizer$getLength();

    @Invoker(value = "getWidth", remap = false)
    float ssoptimizer$getWidth();

    @Invoker(value = "getGlowType", remap = false)
    EngineGlowType ssoptimizer$getGlowType();

    @Invoker(value = "getGlowAlternateColor", remap = false)
    Color ssoptimizer$getGlowAlternateColor();

    @Invoker(value = "getGlowSizeMult", remap = false)
    float ssoptimizer$getGlowSizeMult();

}
