package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.FrameBufferObject;
import com.fs.graphics.Sprite;
import com.fs.graphics.SpriteBatch;
import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.renderers.ShapeRenderer;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.decal.DecalRendererState;
import github.kasuminova.ssoptimizer.common.render.decal.DirectDecalBatch;
import github.kasuminova.ssoptimizer.common.render.decal.ShipDamageDecalState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.BatchQuadAccessor;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.awt.Color;
import java.util.List;

/** 渲染线程分离关闭时的 DecalRenderer 渲染变体，经共享动态批缓冲单次提交。 */
@Mixin(targets = GameClassNames.DECAL_RENDERER_DOTTED)
public abstract class DecalRendererDirectMixin {
    @Shadow(remap = false)
    private Ship ship;

    @Overwrite(remap = false)
    public void render(final Sprite hullSprite, final float alphaMult) {
        final DecalRendererState state = (DecalRendererState) this;
        final List<ShipDamageDecal> decals = state.ssoptimizer$getDecals();
        final int count = decals.size();
        if (count == 0 || alphaMult <= 0.0f) {
            return;
        }
        state.ssoptimizer$prepareForRender();

        final TextureObject baseTexture = state.ssoptimizer$getBaseTexture();
        final int baseBlendSrc = state.ssoptimizer$getBaseBlendSrc();
        final int baseBlendDst = state.ssoptimizer$getBaseBlendDst();
        final DirectDecalBatch batch = DirectDecalBatch.shared();

        if (FrameBufferObject.renderingToFbo) {
            GL11.glPushMatrix();
            GL11.glRotatef(hullSprite.getAngle(), 0.0f, 0.0f, 1.0f);
            GL11.glColorMask(true, true, true, false);
            ssoptimizer$drawBasePass(batch, decals, count, alphaMult, baseTexture, baseBlendSrc, baseBlendDst, false);
            GL11.glColorMask(true, true, true, true);
            GL11.glPopMatrix();
            return;
        }

        final boolean useBoundsClip = this.ship.getVisualBounds() != null && this.ship.getDecalBounds() != null;
        if (useBoundsClip) {
            this.ship.clipToBounds(0.0f, 0.0f, true);
            GL11.glPushMatrix();
            GL11.glRotatef(this.ship.getFacing() - 90.0f, 0.0f, 0.0f, 1.0f);
        } else {
            GL11.glEnable(GL11.GL_STENCIL_TEST);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glStencilFunc(GL11.GL_NEVER, 0, 1);
            GL11.glStencilOp(GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);

            final float r = this.ship.getCollisionRadius() + 25.0f;
            ShapeRenderer.drawRectStandard(-r, -r, r * 2.0f, r * 2.0f, Color.white, 1.0f);

            GL11.glAlphaFunc(GL11.GL_NOTEQUAL, 0.0f);
            GL11.glStencilFunc(GL11.GL_NEVER, 1, 1);
            final float w = hullSprite.getWidth();
            final float h = hullSprite.getHeight();
            hullSprite.setSize(w - 2.0f, h - 2.0f);
            hullSprite.renderAtCenter(0.0f, 0.0f);
            hullSprite.setSize(w, h);
            this.ship.renderSlotCovers(null, false, 1.0f);

            GL11.glPushMatrix();
            GL11.glRotatef(this.ship.getFacing() - 90.0f, 0.0f, 0.0f, 1.0f);
            GL11.glStencilFunc(GL11.GL_EQUAL, 1, 1);
            GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
        }

        final boolean renderGlow = !this.ship.isFighter() || this.ship.isHulk();
        final boolean hasActiveGlow = ssoptimizer$drawBasePass(
                batch, decals, count, alphaMult, baseTexture, baseBlendSrc, baseBlendDst, renderGlow);

        if (renderGlow && hasActiveGlow) {
            final TextureObject glowTexture = state.ssoptimizer$getGlowTexture();
            ssoptimizer$drawGlowPass(batch, decals, count, alphaMult, glowTexture);
        }

        GL11.glPopMatrix();
        GL11.glDisable(GL11.GL_STENCIL_TEST);
    }

    @Unique
    private static boolean ssoptimizer$drawBasePass(
            final DirectDecalBatch batch, final List<ShipDamageDecal> decals, final int count,
            final float alphaMult, final TextureObject baseTexture,
            final int blendSrc, final int blendDst, final boolean checkGlow) {
        batch.begin();
        boolean hasActiveGlow = false;
        for (int i = 0; i < count; i++) {
            final ShipDamageDecal decal = decals.get(i);
            final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
            final float flicker = 0.9f + 0.1f * ds.ssoptimizer$getFlickerValue();
            if (flicker < 0.0f) {
                continue;
            }
            final SpriteBatch.BatchQuad q1 = decal.getQuad1();
            final float baseAlpha = ds.ssoptimizer$getAlpha() * DecalMath.INV_255 * alphaMult;
            if (q1.getAlpha() != baseAlpha) {
                q1.setAlpha(baseAlpha);
            }
            final BatchQuadAccessor qa = (BatchQuadAccessor) q1;
            final int rgba = DecalMath.packPremultRgba(qa.ssoptimizer$getColor(), baseAlpha);
            batch.addQuad(
                    qa.ssoptimizer$getCenterX(), qa.ssoptimizer$getCenterY(),
                    qa.ssoptimizer$getWidth(), qa.ssoptimizer$getHeight(),
                    qa.ssoptimizer$getRotation(),
                    qa.ssoptimizer$getU(), qa.ssoptimizer$getV(),
                    qa.ssoptimizer$getUWidth(), qa.ssoptimizer$getVHeight(),
                    rgba);

            if (checkGlow) {
                final int glowLevel = ds.ssoptimizer$computeGlowLevel(alphaMult, flicker);
                ds.ssoptimizer$syncQuad2Glow(glowLevel);
                if (glowLevel > 0) {
                    hasActiveGlow = true;
                }
            }
        }
        batch.flush(baseTexture, blendSrc, blendDst);
        return hasActiveGlow;
    }

    @Unique
    private static void ssoptimizer$drawGlowPass(
            final DirectDecalBatch batch, final List<ShipDamageDecal> decals, final int count,
            final float alphaMult, final TextureObject glowTexture) {
        batch.begin();
        for (int i = 0; i < count; i++) {
            final ShipDamageDecal decal = decals.get(i);
            final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
            final float flicker = 0.9f + 0.1f * ds.ssoptimizer$getFlickerValue();
            if (flicker < 0.0f) {
                continue;
            }
            final int glowLevel = ds.ssoptimizer$computeGlowLevel(alphaMult, flicker);
            if (glowLevel <= 0) {
                continue;
            }
            final BatchQuadAccessor qa = (BatchQuadAccessor) decal.getQuad2();
            final int rgba = DecalMath.packGlowRgba(glowLevel, qa.ssoptimizer$getAlpha());
            batch.addQuad(
                    qa.ssoptimizer$getCenterX(), qa.ssoptimizer$getCenterY(),
                    qa.ssoptimizer$getWidth(), qa.ssoptimizer$getHeight(),
                    qa.ssoptimizer$getRotation(),
                    qa.ssoptimizer$getU(), qa.ssoptimizer$getV(),
                    qa.ssoptimizer$getUWidth(), qa.ssoptimizer$getVHeight(),
                    rgba);
        }
        batch.flush(glowTexture, GL11.GL_SRC_ALPHA, GL11.GL_ONE);
    }
}
