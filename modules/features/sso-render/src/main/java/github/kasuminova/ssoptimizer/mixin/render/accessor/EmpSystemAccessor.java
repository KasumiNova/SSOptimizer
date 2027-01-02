package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.graphics.Sprite;
import com.fs.starfarer.combat.systems.EmpSystem;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.renderers.damage.Flicker;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(targets = GameClassNames.EMP_SYSTEM_DOTTED, remap = false)
public interface EmpSystemAccessor {

    @Accessor("glowSprite")
    Sprite ssoptimizer$getGlowSprite();

    @Accessor("flicker")
    Flicker ssoptimizer$getFlicker();

    @Accessor("systemSlots")
    List<WeaponSlot> ssoptimizer$getSystemSlots();

    @Accessor("graphic")
    EmpSystem.EmpArcGraphic ssoptimizer$getGraphic();

    @Accessor("target")
    EmpSystem.EmpArcTarget ssoptimizer$getTarget();

}
