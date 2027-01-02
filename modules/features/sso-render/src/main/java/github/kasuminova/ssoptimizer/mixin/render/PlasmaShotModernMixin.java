package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.PlasmaShot;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernParallelEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.common.render.entity.PlasmaShotModernState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.PlasmaParticleAccessor;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.awt.Color;
import java.util.List;

@Mixin(targets = GameClassNames.PLASMA_SHOT_DOTTED, remap = false)
public abstract class PlasmaShotModernMixin implements ModernParallelEntity, PlasmaShotModernState {

    @Shadow
    private float health;

    @Shadow
    private float maxHealth;

    @Shadow
    private float actualSize;

    @Shadow
    private float brightness;

    @Shadow
    private Sprite sprite;

    @Shadow
    private List<?> rays;

    @Shadow
    private Color coreColor;

    @Shadow
    private Color fringeColor;

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        return ((Object) this).getClass() == PlasmaShot.class && this.sprite != null && this.rays != null;
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        final PlasmaShot self = (PlasmaShot) (Object) this;
        return viewport.isNearViewport(self.getLocation(), self.getCollisionRadius() + 50.0f);
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        final PlasmaShot self = (PlasmaShot) (Object) this;
        final Vector2f loc = self.getLocation();
        return ssoptimizer$encodeAt(loc.x, loc.y, 1.0f, readyTexGen, encoder);
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeAt(final float worldX,
                                                    final float worldY,
                                                    final float alphaMult,
                                                    final long readyTexGen,
                                                    final CommandEncoder encoder) {
        final Sprite sp = this.sprite;
        final List<?> rayList = this.rays;
        if (sp == null || rayList == null || rayList.isEmpty() || this.maxHealth <= 0.0f || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final int baseAlpha = (int) (255.0f * this.health / this.maxHealth * this.brightness);
        final int alpha = (int) (baseAlpha * alphaMult);
        final int coreAbgr = ModernSpriteGeometry.packColorWithAlpha(this.coreColor, alpha);
        final int fringeAbgr = ModernSpriteGeometry.packColorWithAlpha(this.fringeColor, alpha);
        final float brightnessScale = Math.min(this.brightness * 5.0f, 1.0f);
        final float sizeBase = this.actualSize * brightnessScale;

        boolean encodedAny = false;
        for (int i = 0, n = rayList.size(); i < n; i++) {
            final PlasmaParticleAccessor ray = (PlasmaParticleAccessor) rayList.get(i);
            final float h = sizeBase * ray.ssoptimizer$getSize();
            final float w = h * 0.25f;
            final float cx = h * 0.125f;
            final float cy = h * 0.2f;
            final ModernRenderOutcome out = ModernSpriteGeometry.emitSpriteCornerColorsAtCenter(
                    encoder, sp, readyTexGen, worldX, worldY,
                    w, h, cx, cy, ray.ssoptimizer$getAngle(),
                    coreAbgr, fringeAbgr, fringeAbgr, coreAbgr);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (out == ModernRenderOutcome.ENCODED) {
                encodedAny = true;
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

}
