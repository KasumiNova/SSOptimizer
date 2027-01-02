package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.terrain.Asteroid;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernParallelEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = GameClassNames.ASTEROID_DOTTED, remap = false)
public abstract class AsteroidModernMixin implements ModernParallelEntity {

    @Shadow
    private Sprite sprite;

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        return ((Object) this).getClass() == Asteroid.class && this.sprite != null;
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        final Asteroid self = (Asteroid) (Object) this;
        return viewport.isNearViewport(self.getLocation(), self.getCollisionRadius() + 50.0f);
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        final Sprite sp = this.sprite;
        if (sp == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Asteroid self = (Asteroid) (Object) this;
        final Vector2f loc = self.getLocation();
        final SpriteUvAccessor acc = (SpriteUvAccessor) sp;
        final int abgr = ModernSpriteGeometry.packColor(acc.ssoptimizer$getColor(), acc.ssoptimizer$getAlphaMult());
        return ModernSpriteGeometry.emitSpriteAtCenter(
                encoder,
                Standard2DPipelines.texturedWorldTriangles(),
                sp,
                readyTexGen,
                loc.x,
                loc.y,
                -1.0f,
                -1.0f,
                Float.NEGATIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                self.getFacing(),
                abgr,
                null
        );
    }

}
