package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureManager;
import com.fs.graphics.TextureObject;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.entities.ship.WeaponSpriteRenderer;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.MissileSpec;
import com.fs.starfarer.loading.specs.ShipSpriteSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantWeaponRenderBridge;
import github.kasuminova.ssoptimizer.common.campaign.ResolvedCampaignWeaponSlot;
import org.lwjgl.util.vector.Vector2f;

public final class CampaignWeaponRenderHelper {
    private static final ThreadLocal<Sprite> SCRATCH_SPRITE = ThreadLocal.withInitial(Sprite::new);

    private CampaignWeaponRenderHelper() {
    }

    public static boolean tryRenderWeaponsCached(final FleetMember member,
                                                 final float x,
                                                 final float y,
                                                 final float facing,
                                                 final float scaleMult,
                                                 final float alphaMult,
                                                 final boolean renderAll) {
        if (member == null) {
            return false;
        }
        final HullVariantSpec variant = member.getVariant();
        if (!(variant instanceof HullVariantWeaponRenderBridge bridge)) {
            return false;
        }

        final ResolvedCampaignWeaponSlot[] slots =
                bridge.ssoptimizer$getResolvedCampaignWeaponSlots(renderAll, member.getHullId());
        if (slots.length == 0) {
            return true;
        }

        final Sprite sprite = SCRATCH_SPRITE.get();
        for (int i = 0; i < slots.length; i++) {
            final ResolvedCampaignWeaponSlot resolved = slots[i];
            if (resolved.additive) {
                sprite.setAdditiveBlend();
            } else {
                sprite.setNormalBlend();
            }
            sprite.setAlphaMult(alphaMult);

            final WeaponSlot slot = resolved.slot;
            final Vector2f relPos = slot.computeRelativePosition(facing);
            relPos.scale(scaleMult);
            final float wx = x + relPos.x;
            final float wy = y + relPos.y;
            final float slotAngle = facing + slot.getAngle();

            if (!resolved.hidden && resolved.baseSpriteName != null) {
                final TextureObject baseTexture = TextureManager.getTexture(resolved.baseSpriteName);
                if (baseTexture != null) {
                    sprite.setTexture(baseTexture);
                    sprite.setSize(sprite.getWidth() * scaleMult, sprite.getHeight() * scaleMult);
                    WeaponSpriteRenderer.setSpriteCenter(sprite, slot);
                    sprite.setAngle(slotAngle - 90.0F);
                    sprite.renderAtCenter(wx, wy);
                }
            }

            if (!resolved.hidden && resolved.gunSpriteName != null) {
                final TextureObject gunTexture = TextureManager.getTexture(resolved.gunSpriteName);
                if (gunTexture != null) {
                    sprite.setTexture(gunTexture);
                    sprite.setSize(sprite.getWidth() * scaleMult, sprite.getHeight() * scaleMult);
                    WeaponSpriteRenderer.setSpriteCenter(sprite, slot);
                    sprite.setAngle(slotAngle - 90.0F);
                    sprite.renderAtCenter(wx, wy);
                }
            }

            if (resolved.renderLoadedMissiles && resolved.missileSpec != null) {
                final MissileSpec missileSpec = resolved.missileSpec;
                final ShipSpriteSpec missileSpriteSpec = missileSpec.getHullSpec().getSpriteSpec();
                final String missileSpriteName = missileSpec.getHullSpec().getSpriteName();
                final TextureObject missileTexture = missileSpriteName == null || missileSpriteName.isEmpty()
                        ? null
                        : TextureManager.getTexture(missileSpriteName);
                if (missileTexture != null) {
                    final int fireOffsetCount = WeaponSpriteRenderer.getFireOffsetCount(slot, resolved.spec);
                    for (int j = 0; j < fireOffsetCount; j++) {
                        sprite.setTexture(missileTexture);
                        sprite.setSize(sprite.getWidth() * scaleMult, sprite.getHeight() * scaleMult);
                        sprite.setCenter(
                                missileSpriteSpec.getCenterX() * scaleMult,
                                missileSpriteSpec.getCenterY() * scaleMult);
                        final float missileAngle = slotAngle
                                + WeaponSpriteRenderer.getAngleOffset(slot, resolved.spec, j);
                        final Vector2f fireOffset = WeaponSpriteRenderer.getFireOffset(slot, resolved.spec, j);
                        final double rad = Math.toRadians(missileAngle);
                        final float cos = (float) Math.cos(rad);
                        final float sin = (float) Math.sin(rad);
                        final float ox = (fireOffset.x * cos - fireOffset.y * sin) * scaleMult;
                        final float oy = (fireOffset.x * sin + fireOffset.y * cos) * scaleMult;
                        sprite.setAngle(missileAngle - 90.0F);
                        sprite.renderAtCenter(wx + ox, wy + oy);
                    }
                }
            }
        }
        return true;
    }
}
