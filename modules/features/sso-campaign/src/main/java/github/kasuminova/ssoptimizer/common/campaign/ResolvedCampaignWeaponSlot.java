package github.kasuminova.ssoptimizer.common.campaign;

import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.MissileSpec;
import com.fs.starfarer.loading.specs.ProjectileWeaponSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import org.jspecify.annotations.Nullable;

public final class ResolvedCampaignWeaponSlot {

    public static final ResolvedCampaignWeaponSlot[] EMPTY = new ResolvedCampaignWeaponSlot[0];

    public final WeaponSlot     slot;
    public final BaseWeaponSpec spec;
    public final boolean        decorative;
    public final boolean        additive;
    public final boolean        hidden;
    public final boolean        turret;
    public final boolean        hardpoint;
    public final boolean        renderLoadedMissiles;

    public final @Nullable String      baseSpriteName;
    public final @Nullable String      gunSpriteName;
    public final @Nullable MissileSpec missileSpec;

    public ResolvedCampaignWeaponSlot(final WeaponSlot slot, final BaseWeaponSpec spec) {
        this.slot = slot;
        this.spec = spec;
        this.decorative = slot.isDecorative();
        this.additive = spec.hasHint(BaseWeaponSpec.WeaponRenderHint.RENDER_ADDITIVE);
        this.hidden = slot.isHidden();
        this.turret = slot.isTurret();
        this.hardpoint = slot.isHardpoint();
        if (!this.hidden) {
            if (this.turret) {
                this.baseSpriteName = normalizeSpriteName(spec.getTurretSpriteName());
            } else if (this.hardpoint) {
                this.baseSpriteName = normalizeSpriteName(spec.getHardpointSpriteName());
            } else {
                this.baseSpriteName = null;
            }
        } else {
            this.baseSpriteName = null;
        }
        if (spec instanceof ProjectileWeaponSpec projectileSpec) {
            if (!this.hidden) {
                if (this.turret) {
                    this.gunSpriteName = normalizeSpriteName(projectileSpec.getTurretGunSpriteName());
                } else if (this.hardpoint) {
                    this.gunSpriteName = normalizeSpriteName(projectileSpec.getHardpointGunSpriteName());
                } else {
                    this.gunSpriteName = null;
                }
            } else {
                this.gunSpriteName = null;
            }
            boolean loadMissiles = spec.hasHint(BaseWeaponSpec.WeaponRenderHint.RENDER_LOADED_MISSILES);
            if (!this.hidden) {
                loadMissiles |= spec.hasHint(BaseWeaponSpec.WeaponRenderHint.RENDER_LOADED_MISSILES_UNLESS_HIDDEN);
            }
            this.renderLoadedMissiles = loadMissiles;
            this.missileSpec = loadMissiles ? (MissileSpec) projectileSpec.getProjectileSpec() : null;
        } else {
            this.gunSpriteName = null;
            this.renderLoadedMissiles = false;
            this.missileSpec = null;
        }
    }

    private static @Nullable String normalizeSpriteName(final @Nullable String spriteName) {
        return spriteName == null || spriteName.isEmpty() ? null : spriteName;
    }

}
