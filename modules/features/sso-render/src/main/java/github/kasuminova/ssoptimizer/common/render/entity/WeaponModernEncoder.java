package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.combat.entities.PlasmaShot;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.BeamWeapon;
import com.fs.starfarer.combat.entities.ship.ComponentHealthTracker;
import com.fs.starfarer.combat.entities.ship.FighterBay;
import com.fs.starfarer.combat.entities.ship.FighterLaunchBay;
import com.fs.starfarer.combat.entities.ship.MissileWeapon;
import com.fs.starfarer.combat.entities.ship.PlasmaWeapon;
import com.fs.starfarer.combat.entities.ship.ShipSlotEntity;
import com.fs.starfarer.combat.entities.ship.WeaponDamageEffect;
import com.fs.starfarer.combat.entities.ship.WeaponSpriteRenderer;
import com.fs.starfarer.combat.entities.ship.trackers.AimTracker;
import com.fs.starfarer.combat.entities.ship.trackers.Animation;
import com.fs.starfarer.combat.entities.ship.trackers.BurstFireTracker;
import com.fs.starfarer.combat.entities.ship.trackers.ChargeState;
import com.fs.starfarer.combat.entities.ship.trackers.MultiBarrelRecoilTracker;
import com.fs.starfarer.combat.entities.ship.trackers.WeaponChargeTracker;
import com.fs.starfarer.combat.systems.Weapon;
import com.fs.starfarer.loading.specs.BaseWeaponSpec;
import com.fs.starfarer.loading.specs.BeamWeaponSpec;
import com.fs.starfarer.loading.specs.ProjectileWeaponSpec;
import com.fs.starfarer.loading.specs.PulseWeaponSpec;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.renderers.damage.DamageDecal;
import com.fs.starfarer.renderers.fx.HitGlowEmitter;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.decal.DamageDecalState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.runtime.WeaponDamageEffectGlowState;
import github.kasuminova.ssoptimizer.mixin.render.accessor.BeamWeaponAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.BurstFireTrackerAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.FighterBayAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.FighterLaunchBayAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.HitGlowEmitterAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.MissileRenderSpriteAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.MissileWeaponAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.MultiBarrelRecoilTrackerAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.PlasmaWeaponAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.WeaponDamageEffectAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.List;

/**
 * 原版五类 {@link ShipSlotEntity}（{@link BeamWeapon}、{@link MissileWeapon}、{@link PlasmaWeapon}、
 * {@link FighterBay}、{@link FighterLaunchBay}）的无副作用世界空间 Flare2D 编码器。
 */
public final class WeaponModernEncoder {

    private WeaponModernEncoder() {
    }

    /**
     * 判定单个槽位实体是否可安全进入现代并行编码，绝不掩盖未支持的自定义子类或电弧受损阶段。
     */
    public static boolean canEncodeParallel(final ShipSlotEntity entity) {
        if (entity == null) {
            return true;
        }
        final Class<?> cls = entity.getClass();
        if (cls == BeamWeapon.class) {
            final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
            return acc.ssoptimizer$isHidden() || !hasActiveDamageGlowStage(acc.ssoptimizer$getWeaponDamageEffect());
        }
        if (cls == MissileWeapon.class) {
            final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
            return acc.ssoptimizer$isHidden() || !hasActiveDamageGlowStage(acc.ssoptimizer$getWeaponDamageEffect());
        }
        if (cls == PlasmaWeapon.class) {
            final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden() && hasActiveDamageGlowStage(acc.ssoptimizer$getDamageEffect())) {
                return false;
            }
            if (acc.ssoptimizer$isPlasma()) {
                final PlasmaShot[] shots = acc.ssoptimizer$getPlasmaShots();
                final int count = acc.ssoptimizer$getPlasmaShotCount();
                if (shots != null) {
                    for (int i = 0, n = Math.min(count, shots.length); i < n; i++) {
                        final PlasmaShot shot = shots[i];
                        if (shot != null && shot.getClass() != PlasmaShot.class) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }
        return cls == FighterBay.class || cls == FighterLaunchBay.class;
    }

    /**
     * 仅在诊断开启且 {@link #canEncodeParallel(ShipSlotEntity)} 返回 {@code false} 时调用，返回具体回退原因。
     */
    public static String parallelFallbackReason(final ShipSlotEntity entity) {
        if (entity == null) {
            return "weapon:null";
        }
        final Class<?> cls = entity.getClass();
        if (cls == BeamWeapon.class) {
            final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden() && hasActiveDamageGlowStage(acc.ssoptimizer$getWeaponDamageEffect())) {
                return "weapon:beamDamageGlow";
            }
            return "weapon:beamOther";
        }
        if (cls == MissileWeapon.class) {
            final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden() && hasActiveDamageGlowStage(acc.ssoptimizer$getWeaponDamageEffect())) {
                return "weapon:missileDamageGlow";
            }
            return "weapon:missileOther";
        }
        if (cls == PlasmaWeapon.class) {
            final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden() && hasActiveDamageGlowStage(acc.ssoptimizer$getDamageEffect())) {
                return "weapon:plasmaDamageGlow";
            }
            if (acc.ssoptimizer$isPlasma()) {
                return "weapon:plasmaCustomShot";
            }
            return "weapon:plasmaOther";
        }
        return "weapon:customSlot:" + cls.getSimpleName();
    }

    /**
     * 在主线程执行武器渲染期的状态同步：
     * 1. 设置 {@code WeaponDamageEffect.forceShowDamage = true}；
     * 2. 推进外露导弹挂架（{@code perBarrelFlash}）的 {@code brightness}；
     * 3. 同步原版渲染每帧写回各类武器 {@link Sprite} 的角度、透明度、混合模式与后坐力中心偏移，
     * 供复用 {@code WeaponAPI.getSprite()} 等接口的外部渲染器读取一致状态。
     */
    public static void prepareMainThread(final ShipSlotEntity entity) {
        prepareMainThread(entity, 1.0f);
    }

    public static void prepareMainThread(final ShipSlotEntity entity, final float alphaMult) {
        if (entity == null) {
            return;
        }
        final Class<?> cls = entity.getClass();
        WeaponDamageEffect wde = null;
        if (cls == BeamWeapon.class) {
            final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden()) {
                wde = acc.ssoptimizer$getWeaponDamageEffect();
                syncBeamWeaponSprites(acc, alphaMult);
            }
        } else if (cls == MissileWeapon.class) {
            final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden()) {
                wde = acc.ssoptimizer$getWeaponDamageEffect();
            }
            prepareMissileBarrelBrightness(acc);
            syncMissileWeaponSprites(acc, alphaMult);
        } else if (cls == PlasmaWeapon.class) {
            final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
            if (!acc.ssoptimizer$isHidden()) {
                wde = acc.ssoptimizer$getDamageEffect();
                syncPlasmaWeaponSprites(acc, alphaMult);
            }
        }
        if (wde != null) {
            ((WeaponDamageEffectAccessor) wde).ssoptimizer$setForceShowDamage(true);
        }
    }

    private static void syncUnderSprite(final Sprite underSprite,
                                        final WeaponSlot slot,
                                        final Ship ship,
                                        final float alphaMult,
                                        final boolean additive) {
        if (underSprite == null || slot == null || ship == null) {
            return;
        }
        if (additive) {
            underSprite.setAdditiveBlend();
        }
        underSprite.setAlphaMult(alphaMult);
        underSprite.setAngle(slot.computeMidArcAngle(ship) - 90.0f);
    }

    private static void syncBeamWeaponSprites(final BeamWeaponAccessor acc, final float alphaMult) {
        final boolean additive = acc.ssoptimizer$isAdditiveBlend();
        syncUnderSprite(acc.ssoptimizer$getUnderSprite(), acc.ssoptimizer$getSlot(), acc.ssoptimizer$getShip(),
                alphaMult, additive);
        final AimTracker aim = acc.ssoptimizer$getAimTracker();
        if (aim == null) {
            return;
        }
        final float angle = aim.getFacing() - 90.0f;
        float weaponAlpha = alphaMult;
        final Sprite mainSprite;
        if (acc.ssoptimizer$isAnimated()) {
            final Animation anim = acc.ssoptimizer$getAnimation();
            weaponAlpha *= anim.getAlphaMult();
            mainSprite = acc.ssoptimizer$getAnimationFrames()[anim.getCurrFrame()];
        } else {
            mainSprite = acc.ssoptimizer$getBarrelSprite();
        }
        if (mainSprite != null) {
            mainSprite.setAlphaMult(weaponAlpha);
            mainSprite.setAngle(angle);
            if (additive) {
                mainSprite.setAdditiveBlend();
            }
        }
        final Sprite glowSprite = acc.ssoptimizer$getGlowSprite();
        if (glowSprite != null) {
            final float beamGlow = acc.ssoptimizer$getRecoilAnimator().getRecoil()
                    * acc.ssoptimizer$getBeamFireTracker().getFireTimeElapsed();
            glowSprite.setAngle(angle);
            glowSprite.setAlphaMult(beamGlow * weaponAlpha);
        }
    }

    private static void syncMissileWeaponSprites(final MissileWeaponAccessor acc, final float alphaMult) {
        final boolean additive = acc.ssoptimizer$isAdditiveBlend();
        final Ship ship = acc.ssoptimizer$getShip();
        final WeaponSlot slot = acc.ssoptimizer$getSlot();
        final AimTracker aim = acc.ssoptimizer$getAimTracker();
        float weaponAlpha = alphaMult;
        if (!acc.ssoptimizer$isHidden()) {
            syncUnderSprite(acc.ssoptimizer$getUnderSprite(), slot, ship, alphaMult, additive);
            if (aim != null) {
                final float angle = aim.getFacing() - 90.0f;
                final Sprite mainSprite;
                if (acc.ssoptimizer$isAnimated()) {
                    final Animation anim = acc.ssoptimizer$getAnimation();
                    weaponAlpha *= anim.getAlphaMult();
                    mainSprite = acc.ssoptimizer$getAnimationFrames()[anim.getCurrFrame()];
                } else {
                    mainSprite = acc.ssoptimizer$getBarrelSprite();
                }
                if (acc.ssoptimizer$hasRecoilAnimation()) {
                    final MultiBarrelRecoilTracker tracker = acc.ssoptimizer$getMultiBarrelRecoilTracker();
                    if (tracker != null) {
                        final MultiBarrelRecoilTrackerAccessor rAcc = (MultiBarrelRecoilTrackerAccessor) tracker;
                        final Sprite recoilSprite = rAcc.ssoptimizer$getRecoilSprite();
                        final int barrelCount = rAcc.ssoptimizer$getBarrelCount();
                        if (recoilSprite != null) {
                            recoilSprite.setAngle(angle);
                            if (barrelCount > 0) {
                                recoilSprite.setAlphaMult(weaponAlpha);
                                final ProjectileWeaponSpec spec = rAcc.ssoptimizer$getWeaponSpec();
                                if (spec == null || !spec.hasHint(BaseWeaponSpec.WeaponRenderHint.SUSPEND_RECOIL)) {
                                    recoilSprite.setCenterY(
                                            rAcc.ssoptimizer$getBaseCenterY() + rAcc.ssoptimizer$getBarrelRecoil(barrelCount - 1));
                                }
                            }
                        }
                    }
                }
                if (mainSprite != null) {
                    mainSprite.setAlphaMult(weaponAlpha);
                    mainSprite.setAngle(angle);
                    if (additive) {
                        mainSprite.setAdditiveBlend();
                    }
                }
                if (acc.ssoptimizer$isLoopAnimation()) {
                    final BurstFireTracker burst = acc.ssoptimizer$getBurstFireTracker();
                    final float charge = burst != null ? burst.getChargeProgress() : 0.0f;
                    final Sprite glowApi = acc.ssoptimizer$getGlowSpriteAPI();
                    final var recoil = acc.ssoptimizer$getRecoilAnimator();
                    if (charge != 0.0f && glowApi != null && recoil != null) {
                        final float gAlpha = recoil.getRecoil() * charge;
                        glowApi.setAngle(angle);
                        glowApi.setAlphaMult(gAlpha * weaponAlpha);
                    }
                }
            }
        }
        if (aim != null && slot != null && ship != null && acc.ssoptimizer$isPerBarrelFlash()) {
            final int ammo = acc.ssoptimizer$getAmmoTracker().getAmmo();
            final ComponentHealthTracker health = acc.ssoptimizer$getComponentHealthTracker();
            if (ammo > 0 && !ship.isHulk() && health != null && !health.isPermanentlyDisabled()) {
                final ProjectileWeaponSpec spec = acc.ssoptimizer$getSpec();
                final List<?> renderSprites = acc.ssoptimizer$getMissileRenderSprites();
                if (renderSprites != null && !renderSprites.isEmpty()) {
                    final float facing = aim.getFacing();
                    final int fireCount = WeaponSpriteRenderer.getFireOffsetCount(slot, spec);
                    final int count = Math.min(fireCount, renderSprites.size());
                    for (int i = 0; i < count; i++) {
                        final MissileRenderSpriteAccessor mrs = (MissileRenderSpriteAccessor) renderSprites.get(i);
                        final Sprite mSprite = mrs.ssoptimizer$getSprite();
                        if (mSprite == null) {
                            continue;
                        }
                        mSprite.setAlphaMult(mrs.ssoptimizer$getBrightness() * weaponAlpha);
                        mSprite.setAngle(facing + WeaponSpriteRenderer.getAngleOffset(slot, spec, i) - 90.0f);
                        if (additive) {
                            mSprite.setAdditiveBlend();
                        }
                    }
                }
            }
        }
    }

    private static void syncPlasmaWeaponSprites(final PlasmaWeaponAccessor acc, final float alphaMult) {
        syncUnderSprite(acc.ssoptimizer$getUnderSprite(), acc.ssoptimizer$getSlot(), acc.ssoptimizer$getShip(),
                alphaMult, false);
        final AimTracker aim = acc.ssoptimizer$getAimTracker();
        if (aim == null) {
            return;
        }
        final float angle = aim.getFacing() - 90.0f;
        final Sprite barrelSprite = acc.ssoptimizer$getBarrelSprite();
        if (barrelSprite != null) {
            barrelSprite.setAlphaMult(alphaMult);
            barrelSprite.setAngle(angle);
        }
        final Sprite chargeSprite = acc.ssoptimizer$getChargeSprite();
        if (chargeSprite != null) {
            final var recoil = acc.ssoptimizer$getRecoilAnimator();
            final var chargeTracker = acc.ssoptimizer$getChargeFireTracker();
            if (recoil != null && chargeTracker != null) {
                final float gAlpha = recoil.getRecoil() * chargeTracker.getChargeProgress();
                chargeSprite.setAngle(angle);
                chargeSprite.setAlphaMult(gAlpha * alphaMult);
            }
        }
    }

    private static void prepareMissileBarrelBrightness(final MissileWeaponAccessor acc) {
        if (!acc.ssoptimizer$isPerBarrelFlash()) {
            return;
        }
        final int ammo = acc.ssoptimizer$getAmmoTracker().getAmmo();
        if (ammo <= 0) {
            return;
        }
        final Ship ship = acc.ssoptimizer$getShip();
        final ComponentHealthTracker health = acc.ssoptimizer$getComponentHealthTracker();
        if (ship == null || ship.isHulk() || health == null || health.isPermanentlyDisabled()) {
            return;
        }
        final BurstFireTracker burst = acc.ssoptimizer$getBurstFireTracker();
        if (burst == null || burst.isBursting()) {
            return;
        }
        final ChargeState state = burst.getChargeState();
        if (state != ChargeState.IDLE && state != ChargeState.CHARGING_UP && state != ChargeState.CHARGING_DOWN) {
            return;
        }
        final List<?> sprites = acc.ssoptimizer$getMissileRenderSprites();
        if (sprites == null || sprites.isEmpty()) {
            return;
        }
        final WeaponSlot slot = acc.ssoptimizer$getSlot();
        final ProjectileWeaponSpec spec = acc.ssoptimizer$getSpec();
        final int fireCount = WeaponSpriteRenderer.getFireOffsetCount(slot, spec);
        final int limit = Math.min(ammo, fireCount);
        final float refireDelay = spec.getRefireDelay();
        final float flashDuration = Math.min(refireDelay, 0.5f);
        final WeaponChargeTracker chargeTracker = state == ChargeState.CHARGING_DOWN
                ? ((BurstFireTrackerAccessor) burst).ssoptimizer$getChargeTracker()
                : null;
        final float elapsed = chargeTracker != null ? chargeTracker.getDischargeProgress() * refireDelay : 0.0f;

        int barrelIdx = acc.ssoptimizer$getCurrBarrelIndex();
        for (int i = 0; i < limit; i++) {
            if (barrelIdx >= 0 && barrelIdx < sprites.size()) {
                final MissileRenderSpriteAccessor mrs = (MissileRenderSpriteAccessor) sprites.get(barrelIdx);
                if (state == ChargeState.IDLE || state == ChargeState.CHARGING_UP) {
                    mrs.ssoptimizer$setBrightness(1.0f);
                } else if (mrs.ssoptimizer$getBrightness() < 1.0f
                        && flashDuration > 0.0f
                        && elapsed >= refireDelay - flashDuration) {
                    mrs.ssoptimizer$setBrightness(1.0f - (refireDelay - elapsed) / flashDuration);
                }
            }
            barrelIdx = WeaponSpriteRenderer.getFireOffsetIndex(slot, spec, barrelIdx);
        }
    }

    /**
     * 编码武器底座精灵（对应 {@link ShipSlotEntity#renderUnder(float)}）。
     */
    public static ModernRenderOutcome encodeUnder(final CommandEncoder encoder,
                                                  final ShipSlotEntity entity,
                                                  final float originX,
                                                  final float originY,
                                                  final float alphaMult,
                                                  final long readyTexGen) {
        if (entity == null || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Class<?> cls = entity.getClass();
        final Sprite underSprite;
        final WeaponSlot slot;
        final Ship ship;
        final boolean additive;
        if (cls == BeamWeapon.class) {
            final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
            if (acc.ssoptimizer$isHidden()) {
                return ModernRenderOutcome.SKIPPED;
            }
            underSprite = acc.ssoptimizer$getUnderSprite();
            slot = acc.ssoptimizer$getSlot();
            ship = acc.ssoptimizer$getShip();
            additive = acc.ssoptimizer$isAdditiveBlend();
        } else if (cls == MissileWeapon.class) {
            final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
            if (acc.ssoptimizer$isHidden()) {
                return ModernRenderOutcome.SKIPPED;
            }
            underSprite = acc.ssoptimizer$getUnderSprite();
            slot = acc.ssoptimizer$getSlot();
            ship = acc.ssoptimizer$getShip();
            additive = acc.ssoptimizer$isAdditiveBlend();
        } else if (cls == PlasmaWeapon.class) {
            final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
            if (acc.ssoptimizer$isHidden()) {
                return ModernRenderOutcome.SKIPPED;
            }
            underSprite = acc.ssoptimizer$getUnderSprite();
            slot = acc.ssoptimizer$getSlot();
            ship = acc.ssoptimizer$getShip();
            additive = false;
        } else {
            return ModernRenderOutcome.SKIPPED;
        }
        if (underSprite == null || slot == null || ship == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Vector2f rel = slot.computeRelativePosition(ship);
        final float angle = slot.computeMidArcAngle(ship) - 90.0f;
        final SpriteUvAccessor spAcc = (SpriteUvAccessor) underSprite;
        return ModernSpriteGeometry.emitSpriteAtCenter(
                encoder, Standard2DPipelines.texturedWorldTriangles(), underSprite, readyTexGen,
                originX + rel.x, originY + rel.y,
                -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                angle, ModernSpriteGeometry.packColor(spAcc.ssoptimizer$getColor(), alphaMult),
                additive ? BlendMode.ADDITIVE : null);
    }

    private static final int GL_SRC_ALPHA_FACTOR = BlendFactor.SRC_ALPHA.glFactor();
    private static final int GL_ONE_FACTOR       = BlendFactor.ONE.glFactor();

    private enum WeaponPass {
        ALL,
        BODY_ONLY,
        GLOW_ONLY
    }

    /**
     * 对单艘舰船的全部武器与机库按「主体与贴花 -> 全部加法发光与辉光」分两轮编码，
     * 将单船内逐把武器引发的 {@code ALPHA <-> ADDITIVE} 乒乓切换压减为单次切换。
     * 若舰船包含外露导弹挂架、活跃炮口蓄能弹体或非加法混合发光贴图，则保持逐把原顺序编码以保证遮挡与混合一致。
     */
    public static ModernRenderOutcome encodeShipModulesBatched(final CommandEncoder encoder,
                                                               final @Nullable List<ShipSlotEntity> modules,
                                                               final float originX,
                                                               final float originY,
                                                               final float alphaMult,
                                                               final long readyTexGen) {
        if (modules == null || modules.isEmpty() || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final int n = modules.size();
        if (n == 1 || !canBatchShipModules(modules)) {
            boolean encodedAny = false;
            for (int i = 0; i < n; i++) {
                final ModernRenderOutcome out = encodeMain(
                        encoder, modules.get(i), originX, originY, alphaMult, null, false, readyTexGen);
                if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= out == ModernRenderOutcome.ENCODED;
            }
            return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
        }
        final ModernRenderOutcome bodyOut = encodeShipBodiesBatched(
                encoder, modules, originX, originY, alphaMult, readyTexGen);
        if (bodyOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        boolean encodedAny = bodyOut == ModernRenderOutcome.ENCODED;
        for (int i = 0; i < n; i++) {
            final ModernRenderOutcome out = encodeMainInternal(
                    encoder, modules.get(i), originX, originY, alphaMult, null, false, readyTexGen, WeaponPass.GLOW_ONLY);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out == ModernRenderOutcome.ENCODED;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeShipBodiesBatched(final CommandEncoder encoder,
                                                               final List<ShipSlotEntity> modules,
                                                               final float originX,
                                                               final float originY,
                                                               final float alphaMult,
                                                               final long readyTexGen) {
        final int n = modules.size();
        boolean hasAnyDamagedBody = false;
        for (int i = 0; i < n; i++) {
            if (hasVisibleDamagedWeaponBody(modules.get(i))) {
                hasAnyDamagedBody = true;
                break;
            }
        }
        if (!hasAnyDamagedBody) {
            boolean encodedAny = false;
            for (int i = 0; i < n; i++) {
                final ModernRenderOutcome out = encodeMainInternal(
                        encoder, modules.get(i), originX, originY, alphaMult, null, false, readyTexGen, WeaponPass.BODY_ONLY);
                if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= out == ModernRenderOutcome.ENCODED;
            }
            return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
        }

        final ShipSlotEntity[] entries = new ShipSlotEntity[n];
        final float[] wx = new float[n];
        final float[] wy = new float[n];
        final float[] facing = new float[n];
        final float[] weaponAlphas = new float[n];
        final float[] bodyR = new float[n];
        final float[] effectR = new float[n];
        final boolean[] damaged = new boolean[n];
        final WeaponDamageEffect[] wdes = new WeaponDamageEffect[n];
        int count = 0;
        final float[] rotScratch = new float[2];

        for (int i = 0; i < n; i++) {
            final ShipSlotEntity entity = modules.get(i);
            if (entity == null) {
                continue;
            }
            final Class<?> cls = entity.getClass();
            if (cls == BeamWeapon.class) {
                final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
                if (acc.ssoptimizer$isHidden()) {
                    continue;
                }
                final Ship ship = acc.ssoptimizer$getShip();
                final Vector2f rel = acc.ssoptimizer$getSlot().computeRelativePosition(ship);
                float x = originX + rel.x;
                float y = originY + rel.y;
                final Vector2f decoOff = acc.ssoptimizer$getRenderOffsetForDecorativeBeamWeaponsOnly();
                if (decoOff != null) {
                    ModernSpriteGeometry.rotateVec(decoOff, ship.getFacing(), rotScratch);
                    x += rotScratch[0];
                    y += rotScratch[1];
                }
                float alpha = alphaMult;
                final Sprite mainSprite;
                if (acc.ssoptimizer$isAnimated()) {
                    final Animation anim = acc.ssoptimizer$getAnimation();
                    alpha *= anim.getAlphaMult();
                    mainSprite = acc.ssoptimizer$getAnimationFrames()[anim.getCurrFrame()];
                } else {
                    mainSprite = acc.ssoptimizer$getBarrelSprite();
                }
                final WeaponDamageEffect wde = acc.ssoptimizer$getWeaponDamageEffect();
                final boolean isDamaged = needsDamageDecalRender(wde);
                final float bR = computeSpriteBoundRadius(mainSprite);
                entries[count] = entity;
                wx[count] = x;
                wy[count] = y;
                facing[count] = acc.ssoptimizer$getAimTracker().getFacing();
                weaponAlphas[count] = alpha;
                bodyR[count] = bR;
                effectR[count] = isDamaged ? Math.max(bR, computeDamageDecalBoundRadius(wde)) : bR;
                damaged[count] = isDamaged;
                wdes[count] = wde;
                count++;
            } else if (cls == MissileWeapon.class) {
                final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
                if (acc.ssoptimizer$isHidden()) {
                    continue;
                }
                final Ship ship = acc.ssoptimizer$getShip();
                final Vector2f rel = acc.ssoptimizer$getSlot().computeRelativePosition(ship);
                float alpha = alphaMult;
                final Sprite mainSprite;
                if (acc.ssoptimizer$isAnimated()) {
                    final Animation anim = acc.ssoptimizer$getAnimation();
                    alpha *= anim.getAlphaMult();
                    mainSprite = acc.ssoptimizer$getAnimationFrames()[anim.getCurrFrame()];
                } else {
                    mainSprite = acc.ssoptimizer$getBarrelSprite();
                }
                final WeaponDamageEffect wde = acc.ssoptimizer$getWeaponDamageEffect();
                final boolean isDamaged = needsDamageDecalRender(wde);
                float bR = computeSpriteBoundRadius(mainSprite);
                if (acc.ssoptimizer$hasRecoilAnimation()) {
                    bR = Math.max(bR, computeRecoilBoundRadius(acc.ssoptimizer$getMultiBarrelRecoilTracker()));
                }
                entries[count] = entity;
                wx[count] = originX + rel.x;
                wy[count] = originY + rel.y;
                facing[count] = acc.ssoptimizer$getAimTracker().getFacing();
                weaponAlphas[count] = alpha;
                bodyR[count] = bR;
                effectR[count] = isDamaged ? Math.max(bR, computeDamageDecalBoundRadius(wde)) : bR;
                damaged[count] = isDamaged;
                wdes[count] = wde;
                count++;
            } else if (cls == PlasmaWeapon.class) {
                final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
                if (acc.ssoptimizer$isHidden()) {
                    continue;
                }
                final Ship ship = acc.ssoptimizer$getShip();
                final Vector2f rel = acc.ssoptimizer$getSlot().computeRelativePosition(ship);
                final WeaponDamageEffect wde = acc.ssoptimizer$getDamageEffect();
                final boolean isDamaged = needsDamageDecalRender(wde);
                final float bR = computeSpriteBoundRadius(acc.ssoptimizer$getBarrelSprite());
                entries[count] = entity;
                wx[count] = originX + rel.x;
                wy[count] = originY + rel.y;
                facing[count] = acc.ssoptimizer$getAimTracker().getFacing();
                weaponAlphas[count] = alphaMult;
                bodyR[count] = bR;
                effectR[count] = isDamaged ? Math.max(bR, computeDamageDecalBoundRadius(wde)) : bR;
                damaged[count] = isDamaged;
                wdes[count] = wde;
                count++;
            }
        }
        if (count == 0) {
            return ModernRenderOutcome.SKIPPED;
        }

        final int[] waveBounds = WeaponStencilWavePlanner.planWaves(count, wx, wy, bodyR, effectR, damaged);
        final RenderPipeline normalPipeline = Standard2DPipelines.texturedWorldTriangles();
        final RenderPipeline stencilWritePipeline = Standard2DPipelines.texturedWorldStencilAlwaysWriteRefAlphaDiscard();
        boolean encodedAny = false;

        for (int w = 0; w < waveBounds.length - 1; w++) {
            final int start = waveBounds[w];
            final int end = waveBounds[w + 1];
            boolean waveHasDamaged = false;

            for (int k = start; k < end; k++) {
                if (damaged[k]) {
                    waveHasDamaged = true;
                    continue;
                }
                final ModernRenderOutcome out = encodeWeaponBodySpriteOnly(
                        encoder, entries[k], normalPipeline, wx[k], wy[k], facing[k], weaponAlphas[k], readyTexGen);
                if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= out == ModernRenderOutcome.ENCODED;
            }

            if (!waveHasDamaged) {
                continue;
            }
            encoder.nextStencilRef();
            for (int k = start; k < end; k++) {
                if (!damaged[k]) {
                    continue;
                }
                final ModernRenderOutcome out = encodeWeaponBodySpriteOnly(
                        encoder, entries[k], stencilWritePipeline, wx[k], wy[k], facing[k], weaponAlphas[k], readyTexGen);
                if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= out == ModernRenderOutcome.ENCODED;
            }
            for (int k = start; k < end; k++) {
                if (!damaged[k]) {
                    continue;
                }
                if (encodeWeaponDamageDarkening(encoder, wdes[k], wx[k], wy[k], weaponAlphas[k])) {
                    encodedAny = true;
                }
            }
            for (int k = start; k < end; k++) {
                if (!damaged[k]) {
                    continue;
                }
                final ModernRenderOutcome out = encodeWeaponDamageDecalQuads(
                        encoder, wdes[k], facing[k], wx[k], wy[k], weaponAlphas[k], readyTexGen);
                if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= out == ModernRenderOutcome.ENCODED;
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static boolean hasVisibleDamagedWeaponBody(final ShipSlotEntity entity) {
        if (entity == null) {
            return false;
        }
        final Class<?> cls = entity.getClass();
        if (cls == BeamWeapon.class) {
            final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
            return !acc.ssoptimizer$isHidden() && needsDamageDecalRender(acc.ssoptimizer$getWeaponDamageEffect());
        }
        if (cls == MissileWeapon.class) {
            final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
            return !acc.ssoptimizer$isHidden() && needsDamageDecalRender(acc.ssoptimizer$getWeaponDamageEffect());
        }
        if (cls == PlasmaWeapon.class) {
            final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
            return !acc.ssoptimizer$isHidden() && needsDamageDecalRender(acc.ssoptimizer$getDamageEffect());
        }
        return false;
    }

    private static ModernRenderOutcome encodeWeaponBodySpriteOnly(final CommandEncoder encoder,
                                                                  final ShipSlotEntity entity,
                                                                  final RenderPipeline bodyPipeline,
                                                                  final float wx,
                                                                  final float wy,
                                                                  final float facing,
                                                                  final float alpha,
                                                                  final long readyTexGen) {
        final Class<?> cls = entity.getClass();
        if (cls == BeamWeapon.class) {
            final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
            final Sprite mainSprite = acc.ssoptimizer$isAnimated()
                    ? acc.ssoptimizer$getAnimationFrames()[acc.ssoptimizer$getAnimation().getCurrFrame()]
                    : acc.ssoptimizer$getBarrelSprite();
            return emitWeaponSprite(encoder, bodyPipeline, mainSprite, wx, wy,
                    facing - 90.0f, alpha, null, acc.ssoptimizer$isAdditiveBlend(), readyTexGen);
        }
        if (cls == MissileWeapon.class) {
            final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
            final Sprite mainSprite = acc.ssoptimizer$isAnimated()
                    ? acc.ssoptimizer$getAnimationFrames()[acc.ssoptimizer$getAnimation().getCurrFrame()]
                    : acc.ssoptimizer$getBarrelSprite();
            final boolean additive = acc.ssoptimizer$isAdditiveBlend();
            final boolean hasRecoil = acc.ssoptimizer$hasRecoilAnimation();
            final boolean barrelBelow = acc.ssoptimizer$isRenderBarrelBelow();
            boolean encodedAny = false;
            if (hasRecoil && barrelBelow) {
                final ModernRenderOutcome rOut = emitMultiBarrelRecoil(encoder, bodyPipeline,
                        acc.ssoptimizer$getMultiBarrelRecoilTracker(), facing, wx, wy,
                        alpha, null, false, readyTexGen);
                if (rOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= rOut == ModernRenderOutcome.ENCODED;
            }
            final ModernRenderOutcome mainOut = emitWeaponSprite(encoder, bodyPipeline, mainSprite, wx, wy,
                    facing - 90.0f, alpha, null, additive, readyTexGen);
            if (mainOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= mainOut == ModernRenderOutcome.ENCODED;
            if (hasRecoil && !barrelBelow) {
                final ModernRenderOutcome rOut = emitMultiBarrelRecoil(encoder, bodyPipeline,
                        acc.ssoptimizer$getMultiBarrelRecoilTracker(), facing, wx, wy,
                        alpha, null, false, readyTexGen);
                if (rOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= rOut == ModernRenderOutcome.ENCODED;
            }
            return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
        }
        if (cls == PlasmaWeapon.class) {
            final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
            return emitWeaponSprite(encoder, bodyPipeline, acc.ssoptimizer$getBarrelSprite(), wx, wy,
                    facing - 90.0f, alpha, null, false, readyTexGen);
        }
        return ModernRenderOutcome.SKIPPED;
    }

    private static float computeSpriteBoundRadius(final Sprite sprite) {
        if (sprite == null) {
            return 0.0f;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        final float w = Math.max(0.0f, acc.ssoptimizer$getWidth());
        final float h = Math.max(0.0f, acc.ssoptimizer$getHeight());
        final float rawCx = acc.ssoptimizer$getCenterX();
        final float rawCy = acc.ssoptimizer$getCenterY();
        final float cx = rawCx != -1.0f ? rawCx : w * 0.5f;
        final float cy = rawCy != -1.0f ? rawCy : h * 0.5f;
        final float maxDx = Math.max(Math.abs(cx), Math.abs(w - cx));
        final float maxDy = Math.max(Math.abs(cy), Math.abs(h - cy));
        return maxDx + maxDy + 2.0f;
    }

    private static float computeRecoilBoundRadius(final MultiBarrelRecoilTracker tracker) {
        if (tracker == null) {
            return 0.0f;
        }
        final MultiBarrelRecoilTrackerAccessor acc = (MultiBarrelRecoilTrackerAccessor) tracker;
        final Sprite sprite = acc.ssoptimizer$getRecoilSprite();
        final int barrelCount = acc.ssoptimizer$getBarrelCount();
        if (sprite == null || barrelCount <= 0) {
            return 0.0f;
        }
        final SpriteUvAccessor spAcc = (SpriteUvAccessor) sprite;
        final float w = Math.max(0.0f, spAcc.ssoptimizer$getWidth());
        final float h = Math.max(0.0f, spAcc.ssoptimizer$getHeight());
        final float rawCx = spAcc.ssoptimizer$getCenterX();
        final float cx = rawCx != -1.0f ? rawCx : w * 0.5f;
        final float maxDx = Math.max(Math.abs(cx), Math.abs(w - cx));
        final ProjectileWeaponSpec spec = acc.ssoptimizer$getWeaponSpec();
        final boolean suspendRecoil = spec != null && spec.hasHint(BaseWeaponSpec.WeaponRenderHint.SUSPEND_RECOIL);
        if (suspendRecoil) {
            final float rawCy = spAcc.ssoptimizer$getCenterY();
            final float cy = rawCy != -1.0f ? rawCy : h * 0.5f;
            return maxDx + Math.max(Math.abs(cy), Math.abs(h - cy)) + 2.0f;
        }
        final float baseCenterY = acc.ssoptimizer$getBaseCenterY();
        float maxDy = 0.0f;
        for (int i = 0; i < barrelCount; i++) {
            final float cy = baseCenterY + acc.ssoptimizer$getBarrelRecoil(i);
            final float dy = Math.max(Math.abs(cy), Math.abs(h - cy));
            if (dy > maxDy) {
                maxDy = dy;
            }
        }
        return maxDx + maxDy + 2.0f;
    }

    private static float computeDamageDecalBoundRadius(final WeaponDamageEffect wde) {
        if (wde == null) {
            return 0.0f;
        }
        final WeaponDamageEffectAccessor acc = (WeaponDamageEffectAccessor) wde;
        final float decalSize = acc.ssoptimizer$getDecalSize();
        float maxRadius = decalSize * 7.1f + 2.0f;
        final DamageDecal[] decals = acc.ssoptimizer$getDecals();
        if (decals == null || decals.length == 0) {
            return maxRadius;
        }
        final float stepX = decalSize / 3.0f;
        final float stepY = decalSize * 1.75f;
        float xOff = -stepX;
        float yOff = 0.0f;
        for (int i = 0; i < decals.length; i++) {
            final DamageDecal decal = decals[i];
            if (decal != null) {
                final DamageDecalState state = (DamageDecalState) decal;
                final float spriteR = Math.max(
                        computeSpriteBoundRadius(state.ssoptimizer$getBaseSprite()),
                        computeSpriteBoundRadius(state.ssoptimizer$getGlowSprite()));
                final float reach = Math.abs(xOff) + Math.abs(yOff) + spriteR;
                if (reach > maxRadius) {
                    maxRadius = reach;
                }
            }
            if ((i & 1) == 0) {
                xOff += stepX;
                yOff = 0.0f;
            } else {
                yOff += stepY;
            }
        }
        return maxRadius;
    }

    private static boolean canBatchShipModules(final List<ShipSlotEntity> modules) {
        for (int i = 0, n = modules.size(); i < n; i++) {
            final ShipSlotEntity entity = modules.get(i);
            if (entity == null) {
                continue;
            }
            final Class<?> cls = entity.getClass();
            if (cls == BeamWeapon.class) {
                final BeamWeaponAccessor acc = (BeamWeaponAccessor) entity;
                if (!isNullOrAdditiveSprite(acc.ssoptimizer$getGlowSprite())
                        || !isNullOrAdditiveSprite(acc.ssoptimizer$getGlowSpriteCopy())
                        || !isNullOrAdditiveHitGlow(acc.ssoptimizer$getWeaponDamageEffect())) {
                    return false;
                }
            } else if (cls == MissileWeapon.class) {
                final MissileWeaponAccessor acc = (MissileWeaponAccessor) entity;
                if (acc.ssoptimizer$isPerBarrelFlash()
                        && acc.ssoptimizer$getAmmoTracker().getAmmo() > 0
                        && !acc.ssoptimizer$getShip().isHulk()
                        && !acc.ssoptimizer$getComponentHealthTracker().isPermanentlyDisabled()) {
                    return false;
                }
                if (!isNullOrAdditiveSprite(acc.ssoptimizer$getGlowSprite())
                        || !isNullOrAdditiveSprite(acc.ssoptimizer$getGlowSpriteAPI())
                        || !isNullOrAdditiveHitGlow(acc.ssoptimizer$getWeaponDamageEffect())) {
                    return false;
                }
            } else if (cls == PlasmaWeapon.class) {
                final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) entity;
                if (acc.ssoptimizer$isPlasma() && acc.ssoptimizer$getPlasmaShotCount() > 0) {
                    return false;
                }
                if (!isNullOrAdditiveSprite(acc.ssoptimizer$getGlowSprite())
                        || !isNullOrAdditiveSprite(acc.ssoptimizer$getChargeSprite())
                        || !isNullOrAdditiveHitGlow(acc.ssoptimizer$getDamageEffect())) {
                    return false;
                }
            } else if (cls == FighterBay.class) {
                final FighterBayAccessor acc = (FighterBayAccessor) entity;
                if (!isNullOrAdditiveEmitter(acc.ssoptimizer$getHitGlowEmitter())) {
                    return false;
                }
            } else if (cls == FighterLaunchBay.class) {
                final FighterLaunchBayAccessor acc = (FighterLaunchBayAccessor) entity;
                if (!isNullOrAdditiveEmitter(acc.ssoptimizer$getLaunchGlowEmitter())) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static boolean isNullOrAdditiveSprite(final Sprite sprite) {
        if (sprite == null) {
            return true;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        return acc.ssoptimizer$getBlendSrc() == GL_SRC_ALPHA_FACTOR
                && acc.ssoptimizer$getBlendDest() == GL_ONE_FACTOR;
    }

    private static boolean isNullOrAdditiveHitGlow(final WeaponDamageEffect wde) {
        if (wde == null) {
            return true;
        }
        return isNullOrAdditiveEmitter(((WeaponDamageEffectAccessor) wde).ssoptimizer$getHitGlowEmitter());
    }

    private static boolean isNullOrAdditiveEmitter(final HitGlowEmitter emitter) {
        if (emitter == null) {
            return true;
        }
        final HitGlowEmitterAccessor acc = (HitGlowEmitterAccessor) emitter;
        return isNullOrAdditiveSprite(acc.ssoptimizer$getGlowSprite())
                && isNullOrAdditiveSprite(acc.ssoptimizer$getSmallGlowSprite());
    }

    /**
     * 编码武器主体、炮管后坐力、特光与受击辉光（对应 {@code ShipSlotEntity.render}）。
     */
    public static ModernRenderOutcome encodeMain(final CommandEncoder encoder,
                                                 final ShipSlotEntity entity,
                                                 final float originX,
                                                 final float originY,
                                                 final float alphaMult,
                                                 final @Nullable Color colorOverride,
                                                 final boolean forceAdditive,
                                                 final long readyTexGen) {
        return encodeMainInternal(encoder, entity, originX, originY, alphaMult,
                colorOverride, forceAdditive, readyTexGen, WeaponPass.ALL);
    }

    private static ModernRenderOutcome encodeMainInternal(final CommandEncoder encoder,
                                                          final ShipSlotEntity entity,
                                                          final float originX,
                                                          final float originY,
                                                          final float alphaMult,
                                                          final @Nullable Color colorOverride,
                                                          final boolean forceAdditive,
                                                          final long readyTexGen,
                                                          final WeaponPass pass) {
        if (entity == null || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Class<?> cls = entity.getClass();
        if (cls == BeamWeapon.class) {
            return encodeBeamWeapon(encoder, (BeamWeapon) entity, originX, originY,
                    alphaMult, colorOverride, forceAdditive, readyTexGen, pass);
        }
        if (cls == MissileWeapon.class) {
            return encodeMissileWeapon(encoder, (MissileWeapon) entity, originX, originY,
                    alphaMult, colorOverride, forceAdditive, readyTexGen, pass);
        }
        if (cls == PlasmaWeapon.class) {
            return encodePlasmaWeapon(encoder, (PlasmaWeapon) entity, originX, originY,
                    alphaMult, colorOverride, forceAdditive, readyTexGen, pass);
        }
        if (cls == FighterBay.class) {
            if (pass == WeaponPass.BODY_ONLY) {
                return ModernRenderOutcome.SKIPPED;
            }
            return encodeFighterBay(encoder, (FighterBayAccessor) entity, originX, originY, alphaMult, readyTexGen);
        }
        if (cls == FighterLaunchBay.class) {
            if (pass == WeaponPass.BODY_ONLY) {
                return ModernRenderOutcome.SKIPPED;
            }
            return encodeFighterLaunchBay(encoder, (FighterLaunchBayAccessor) entity, originX, originY, alphaMult, readyTexGen);
        }
        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
    }

    private static ModernRenderOutcome encodeBeamWeapon(final CommandEncoder encoder,
                                                        final BeamWeapon weapon,
                                                        final float originX,
                                                        final float originY,
                                                        final float alphaArg,
                                                        final @Nullable Color colorOverride,
                                                        final boolean forceAdditive,
                                                        final long readyTexGen,
                                                        final WeaponPass pass) {
        final BeamWeaponAccessor acc = (BeamWeaponAccessor) weapon;
        final Ship ship = acc.ssoptimizer$getShip();
        final WeaponSlot slot = acc.ssoptimizer$getSlot();
        final BeamWeaponSpec spec = acc.ssoptimizer$getSpec();
        final AimTracker aim = acc.ssoptimizer$getAimTracker();
        final Sprite glowSprite = acc.ssoptimizer$getGlowSprite();
        final float glowAmount = acc.ssoptimizer$getGlowAmount();
        final boolean hasSpecialGlow = glowAmount > 0.0f || weapon.getType() == WeaponAPI.WeaponType.ENERGY;

        if (acc.ssoptimizer$isHidden()) {
            if (pass != WeaponPass.BODY_ONLY && ship.isFighter() && hasSpecialGlow) {
                final float fluxBonus = WeaponSpriteRenderer.computeFluxBonusDamageMult(ship);
                final float refH = glowSprite != null
                        ? ((SpriteUvAccessor) glowSprite).ssoptimizer$getHeight()
                                * (acc.ssoptimizer$isConvergeOnPoint() ? 0.5f : 1.0f)
                        : 0.0f;
                return emitSpecialGlow(encoder, acc.ssoptimizer$getNumBarrels(), aim, slot, spec,
                        acc.ssoptimizer$getGlowSpriteCopy(), acc.ssoptimizer$getGlowColor(), glowAmount,
                        refH,
                        spec.getSpecialWeaponGlowWidth() * acc.ssoptimizer$getWeaponGlowWidthMult(),
                        spec.getSpecialWeaponGlowHeight() * acc.ssoptimizer$getWeaponGlowHeightMult(),
                        fluxBonus, alphaArg, originX, originY, readyTexGen);
            }
            return ModernRenderOutcome.SKIPPED;
        }

        final Vector2f rel = slot.computeRelativePosition(ship);
        float wx = originX + rel.x;
        float wy = originY + rel.y;
        final Vector2f decoOff = acc.ssoptimizer$getRenderOffsetForDecorativeBeamWeaponsOnly();
        if (decoOff != null) {
            final float[] rot = new float[2];
            ModernSpriteGeometry.rotateVec(decoOff, ship.getFacing(), rot);
            wx += rot[0];
            wy += rot[1];
        }
        final float facing = aim.getFacing();
        float alpha = alphaArg;
        final Sprite mainSprite;
        if (acc.ssoptimizer$isAnimated()) {
            final Animation anim = acc.ssoptimizer$getAnimation();
            alpha *= anim.getAlphaMult();
            mainSprite = acc.ssoptimizer$getAnimationFrames()[anim.getCurrFrame()];
        } else {
            mainSprite = acc.ssoptimizer$getBarrelSprite();
        }
        final boolean additive = forceAdditive || acc.ssoptimizer$isAdditiveBlend();
        boolean encodedAny = false;

        if (pass != WeaponPass.GLOW_ONLY) {
            final WeaponDamageEffect wde = acc.ssoptimizer$getWeaponDamageEffect();
            final boolean hasDamageDecals = needsDamageDecalRender(wde);
            final RenderPipeline bodyPipeline = hasDamageDecals
                    ? Standard2DPipelines.texturedWorldStencilAlwaysWriteRefAlphaDiscard()
                    : Standard2DPipelines.texturedWorldTriangles();

            if (hasDamageDecals) {
                encoder.nextStencilRef();
            }

            final ModernRenderOutcome mainOut = emitWeaponSprite(encoder, bodyPipeline, mainSprite, wx, wy,
                    facing - 90.0f, alpha, colorOverride, additive, readyTexGen);
            if (mainOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= mainOut == ModernRenderOutcome.ENCODED;

            if (hasDamageDecals) {
                final ModernRenderOutcome dmgOut = encodeWeaponDamageDecals(encoder, wde, facing, wx, wy, alpha, readyTexGen);
                if (dmgOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= dmgOut == ModernRenderOutcome.ENCODED;
            }
        }

        if (pass != WeaponPass.BODY_ONLY) {
            final ModernRenderOutcome faderOut = emitWithFader(encoder, mainSprite, wx, wy,
                    facing - 90.0f, alpha, colorOverride, acc.ssoptimizer$getGlowFader(), readyTexGen);
            if (faderOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= faderOut == ModernRenderOutcome.ENCODED;

            if (hasSpecialGlow) {
                final float fluxBonus = WeaponSpriteRenderer.computeFluxBonusDamageMult(ship);
                final float refH = glowSprite != null
                        ? ((SpriteUvAccessor) glowSprite).ssoptimizer$getHeight()
                                * (acc.ssoptimizer$isConvergeOnPoint() ? 0.5f : 1.0f)
                        : 0.0f;
                final ModernRenderOutcome spOut = emitSpecialGlow(encoder, acc.ssoptimizer$getNumBarrels(), aim, slot, spec,
                        acc.ssoptimizer$getGlowSpriteCopy(), acc.ssoptimizer$getGlowColor(), glowAmount,
                        refH,
                        spec.getSpecialWeaponGlowWidth() * acc.ssoptimizer$getWeaponGlowWidthMult(),
                        spec.getSpecialWeaponGlowHeight() * acc.ssoptimizer$getWeaponGlowHeightMult(),
                        fluxBonus, alpha, originX, originY, readyTexGen);
                if (spOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= spOut == ModernRenderOutcome.ENCODED;
            }

            final float beamGlow = acc.ssoptimizer$getRecoilAnimator().getRecoil()
                    * acc.ssoptimizer$getBeamFireTracker().getFireTimeElapsed();
            if (beamGlow > 0.0f && glowSprite != null) {
                final Color glowTint = colorOverride != null
                        ? colorOverride
                        : ((SpriteUvAccessor) glowSprite).ssoptimizer$getColor();
                final ModernRenderOutcome gOut = ModernSpriteGeometry.emitJitteredSpriteStateless(
                        encoder, glowSprite, readyTexGen, wx, wy, -1.0f, -1.0f,
                        facing - 90.0f, ModernSpriteGeometry.packColor(glowTint, beamGlow * alpha),
                        forceAdditive ? BlendMode.ADDITIVE : null, 2.0f, 2);
                if (gOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= gOut == ModernRenderOutcome.ENCODED;
            }

            final ModernRenderOutcome hitOut = emitWeaponHitGlow(encoder, acc.ssoptimizer$getWeaponDamageEffect(),
                    wx, wy, facing, alpha, readyTexGen);
            if (hitOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= hitOut == ModernRenderOutcome.ENCODED;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeMissileWeapon(final CommandEncoder encoder,
                                                           final MissileWeapon weapon,
                                                           final float originX,
                                                           final float originY,
                                                           final float alphaArg,
                                                           final @Nullable Color colorOverride,
                                                           final boolean forceAdditive,
                                                           final long readyTexGen,
                                                           final WeaponPass pass) {
        final MissileWeaponAccessor acc = (MissileWeaponAccessor) weapon;
        final Ship ship = acc.ssoptimizer$getShip();
        final WeaponSlot slot = acc.ssoptimizer$getSlot();
        final ProjectileWeaponSpec spec = acc.ssoptimizer$getSpec();
        final AimTracker aim = acc.ssoptimizer$getAimTracker();
        final Vector2f rel = slot.computeRelativePosition(ship);
        final float wx = originX + rel.x;
        final float wy = originY + rel.y;
        final float facing = aim.getFacing();
        float alpha = alphaArg;
        final boolean additive = forceAdditive || acc.ssoptimizer$isAdditiveBlend();
        boolean encodedAny = false;

        final boolean hidden = acc.ssoptimizer$isHidden();
        Sprite mainSprite = null;
        if (!hidden) {
            if (acc.ssoptimizer$isAnimated()) {
                final Animation anim = acc.ssoptimizer$getAnimation();
                alpha *= anim.getAlphaMult();
                mainSprite = acc.ssoptimizer$getAnimationFrames()[anim.getCurrFrame()];
            } else {
                mainSprite = acc.ssoptimizer$getBarrelSprite();
            }

            if (pass != WeaponPass.GLOW_ONLY) {
                final boolean hasRecoil = acc.ssoptimizer$hasRecoilAnimation();
                final boolean barrelBelow = acc.ssoptimizer$isRenderBarrelBelow();
                final WeaponDamageEffect wde = acc.ssoptimizer$getWeaponDamageEffect();
                final boolean hasDamageDecals = needsDamageDecalRender(wde);
                final RenderPipeline bodyPipeline = hasDamageDecals
                        ? Standard2DPipelines.texturedWorldStencilAlwaysWriteRefAlphaDiscard()
                        : Standard2DPipelines.texturedWorldTriangles();
                if (hasDamageDecals) {
                    encoder.nextStencilRef();
                }
                if (hasRecoil && barrelBelow) {
                    final ModernRenderOutcome rOut = emitMultiBarrelRecoil(encoder, bodyPipeline,
                            acc.ssoptimizer$getMultiBarrelRecoilTracker(), facing, wx, wy,
                            alpha, colorOverride, forceAdditive, readyTexGen);
                    if (rOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= rOut == ModernRenderOutcome.ENCODED;
                }

                final ModernRenderOutcome mainOut = emitWeaponSprite(encoder, bodyPipeline, mainSprite, wx, wy,
                        facing - 90.0f, alpha, colorOverride, additive, readyTexGen);
                if (mainOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= mainOut == ModernRenderOutcome.ENCODED;

                if (hasRecoil && !barrelBelow) {
                    final ModernRenderOutcome rOut = emitMultiBarrelRecoil(encoder, bodyPipeline,
                            acc.ssoptimizer$getMultiBarrelRecoilTracker(), facing, wx, wy,
                            alpha, colorOverride, forceAdditive, readyTexGen);
                    if (rOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= rOut == ModernRenderOutcome.ENCODED;
                }

                if (hasDamageDecals) {
                    final ModernRenderOutcome dmgOut = encodeWeaponDamageDecals(encoder, wde, facing, wx, wy, alpha, readyTexGen);
                    if (dmgOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= dmgOut == ModernRenderOutcome.ENCODED;
                }
            }

            if (pass != WeaponPass.BODY_ONLY) {
                final ModernRenderOutcome faderOut = emitWithFader(encoder, mainSprite, wx, wy,
                        facing - 90.0f, alpha, colorOverride, acc.ssoptimizer$getSelectionFlashFader(), readyTexGen);
                if (faderOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= faderOut == ModernRenderOutcome.ENCODED;

                final float glowAmount = acc.ssoptimizer$getGlowAmount();
                if (glowAmount > 0.0f || weapon.getType() == WeaponAPI.WeaponType.ENERGY) {
                    final float fluxBonus = WeaponSpriteRenderer.computeFluxBonusDamageMult(ship);
                    final int fireCount = WeaponSpriteRenderer.getFireOffsetCount(slot, spec);
                    final Sprite refSprite = acc.ssoptimizer$getGlowSpriteAPI() != null
                            ? acc.ssoptimizer$getGlowSpriteAPI()
                            : acc.ssoptimizer$getBarrelSprite();
                    final float refH = refSprite != null ? ((SpriteUvAccessor) refSprite).ssoptimizer$getHeight() : 0.0f;
                    final ModernRenderOutcome spOut = emitSpecialGlow(encoder, fireCount, aim, slot, spec,
                            acc.ssoptimizer$getGlowSprite(), acc.ssoptimizer$getGlowColor(), glowAmount,
                            refH,
                            spec.getSpecialWeaponGlowWidth() * acc.ssoptimizer$getWeaponGlowWidthMult(),
                            spec.getSpecialWeaponGlowHeight() * acc.ssoptimizer$getOutOfAmmoDelay(),
                            fluxBonus, alpha, originX, originY, readyTexGen);
                    if (spOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= spOut == ModernRenderOutcome.ENCODED;
                }

                if (acc.ssoptimizer$isLoopAnimation()) {
                    final float charge = acc.ssoptimizer$getBurstFireTracker().getChargeProgress();
                    final Sprite glowApi = acc.ssoptimizer$getGlowSpriteAPI();
                    if (charge != 0.0f && glowApi != null) {
                        final float gAlpha = acc.ssoptimizer$getRecoilAnimator().getRecoil() * charge;
                        if (gAlpha > 0.0f) {
                            final Color glowTint = colorOverride != null
                                    ? colorOverride
                                    : ((SpriteUvAccessor) glowApi).ssoptimizer$getColor();
                            final float jitterRange = charge >= 0.7f ? 2.0f : 0.0f;
                            final ModernRenderOutcome gOut = ModernSpriteGeometry.emitJitteredSpriteStateless(
                                    encoder, glowApi, readyTexGen, wx, wy, -1.0f, -1.0f,
                                    facing - 90.0f, ModernSpriteGeometry.packColor(glowTint, gAlpha * alpha),
                                    forceAdditive ? BlendMode.ADDITIVE : null, jitterRange, 2);
                            if (gOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                            }
                            encodedAny |= gOut == ModernRenderOutcome.ENCODED;
                        }
                    }
                }
            }
        }

        if (pass != WeaponPass.GLOW_ONLY) {
            final int ammo = acc.ssoptimizer$getAmmoTracker().getAmmo();
            if (acc.ssoptimizer$isPerBarrelFlash() && ammo > 0 && !ship.isHulk()
                    && !acc.ssoptimizer$getComponentHealthTracker().isPermanentlyDisabled()) {
                final int fireCount = WeaponSpriteRenderer.getFireOffsetCount(slot, spec);
                final List<?> renderSprites = acc.ssoptimizer$getMissileRenderSprites();
                final Vector2f shipLoc = ship.getLocation();
                if (renderSprites != null) {
                    final int count = Math.min(fireCount, renderSprites.size());
                    for (int i = 0; i < count; i++) {
                        final MissileRenderSpriteAccessor mrs = (MissileRenderSpriteAccessor) renderSprites.get(i);
                        final float mAlpha = mrs.ssoptimizer$getBrightness() * alpha;
                        if (mAlpha <= 0.0f) {
                            continue;
                        }
                        final Vector2f absLoc = aim.getAbsoluteLocation(WeaponSpriteRenderer.getFireOffset(slot, spec, i));
                        final float mx = originX + (absLoc.x - shipLoc.x);
                        final float my = originY + (absLoc.y - shipLoc.y);
                        final float mAngle = facing + WeaponSpriteRenderer.getAngleOffset(slot, spec, i) - 90.0f;
                        final ModernRenderOutcome mOut = emitWeaponSprite(encoder, mrs.ssoptimizer$getSprite(),
                                mx, my, mAngle, mAlpha, colorOverride, additive, readyTexGen);
                        if (mOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                        }
                        encodedAny |= mOut == ModernRenderOutcome.ENCODED;
                    }
                }
            }
        }

        if (pass != WeaponPass.BODY_ONLY) {
            if (!hidden) {
                final ModernRenderOutcome hitOut = emitWeaponHitGlow(encoder, acc.ssoptimizer$getWeaponDamageEffect(),
                        wx, wy, facing, alpha, readyTexGen);
                if (hitOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= hitOut == ModernRenderOutcome.ENCODED;
            } else if (ship.isFighter()) {
                final float glowAmount = acc.ssoptimizer$getGlowAmount();
                if (glowAmount > 0.0f || weapon.getType() == WeaponAPI.WeaponType.ENERGY) {
                    final float fluxBonus = WeaponSpriteRenderer.computeFluxBonusDamageMult(ship);
                    final int fireCount = WeaponSpriteRenderer.getFireOffsetCount(slot, spec);
                    final Sprite refSprite = acc.ssoptimizer$getGlowSpriteAPI() != null
                            ? acc.ssoptimizer$getGlowSpriteAPI()
                            : acc.ssoptimizer$getBarrelSprite();
                    final float refH = refSprite != null ? ((SpriteUvAccessor) refSprite).ssoptimizer$getHeight() : 0.0f;
                    final ModernRenderOutcome spOut = emitSpecialGlow(encoder, fireCount, aim, slot, spec,
                            acc.ssoptimizer$getGlowSprite(), acc.ssoptimizer$getGlowColor(), glowAmount,
                            refH,
                            spec.getSpecialWeaponGlowWidth() * acc.ssoptimizer$getWeaponGlowWidthMult(),
                            spec.getSpecialWeaponGlowHeight() * acc.ssoptimizer$getOutOfAmmoDelay(),
                            fluxBonus, alpha, originX, originY, readyTexGen);
                    if (spOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= spOut == ModernRenderOutcome.ENCODED;
                }
            }
        }

        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodePlasmaWeapon(final CommandEncoder encoder,
                                                          final PlasmaWeapon weapon,
                                                          final float originX,
                                                          final float originY,
                                                          final float alpha,
                                                          final @Nullable Color colorOverride,
                                                          final boolean forceAdditive,
                                                          final long readyTexGen,
                                                          final WeaponPass pass) {
        final PlasmaWeaponAccessor acc = (PlasmaWeaponAccessor) weapon;
        final Ship ship = acc.ssoptimizer$getShip();
        final WeaponSlot slot = acc.ssoptimizer$getSlot();
        final PulseWeaponSpec spec = acc.ssoptimizer$getSpec();
        final AimTracker aim = acc.ssoptimizer$getAimTracker();
        boolean encodedAny = false;

        if (!acc.ssoptimizer$isHidden()) {
            final Vector2f rel = slot.computeRelativePosition(ship);
            final float wx = originX + rel.x;
            final float wy = originY + rel.y;
            final float facing = aim.getFacing();
            final Sprite barrel = acc.ssoptimizer$getBarrelSprite();

            if (pass != WeaponPass.GLOW_ONLY) {
                final WeaponDamageEffect wde = acc.ssoptimizer$getDamageEffect();
                final boolean hasDamageDecals = needsDamageDecalRender(wde);
                final RenderPipeline bodyPipeline = hasDamageDecals
                        ? Standard2DPipelines.texturedWorldStencilAlwaysWriteRefAlphaDiscard()
                        : Standard2DPipelines.texturedWorldTriangles();

                if (hasDamageDecals) {
                    encoder.nextStencilRef();
                }

                final ModernRenderOutcome mainOut = emitWeaponSprite(encoder, bodyPipeline, barrel, wx, wy,
                        facing - 90.0f, alpha, colorOverride, forceAdditive, readyTexGen);
                if (mainOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= mainOut == ModernRenderOutcome.ENCODED;

                if (hasDamageDecals) {
                    final ModernRenderOutcome dmgOut = encodeWeaponDamageDecals(encoder, wde, facing, wx, wy, alpha, readyTexGen);
                    if (dmgOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= dmgOut == ModernRenderOutcome.ENCODED;
                }
            }

            if (pass != WeaponPass.BODY_ONLY) {
                final ModernRenderOutcome faderOut = emitWithFader(encoder, barrel, wx, wy,
                        facing - 90.0f, alpha, colorOverride, acc.ssoptimizer$getSelectionFlashFader(), readyTexGen);
                if (faderOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= faderOut == ModernRenderOutcome.ENCODED;

                final Sprite chargeSprite = acc.ssoptimizer$getChargeSprite();
                final float glowAmount = acc.ssoptimizer$getGlowAmount();
                if (glowAmount > 0.0f || weapon.getType() == WeaponAPI.WeaponType.ENERGY) {
                    final float fluxBonus = WeaponSpriteRenderer.computeFluxBonusDamageMult(ship);
                    final float refH = chargeSprite != null
                            ? ((SpriteUvAccessor) chargeSprite).ssoptimizer$getHeight()
                            : 0.0f;
                    final ModernRenderOutcome spOut = emitSpecialGlow(encoder, acc.ssoptimizer$getPlasmaShotCount(),
                            aim, slot, spec,
                            acc.ssoptimizer$getGlowSprite(), acc.ssoptimizer$getGlowColor(), glowAmount,
                            refH,
                            spec.getSpecialWeaponGlowWidth(),
                            spec.getSpecialWeaponGlowHeight(),
                            fluxBonus, alpha, originX, originY, readyTexGen);
                    if (spOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= spOut == ModernRenderOutcome.ENCODED;
                }

                final float charge = acc.ssoptimizer$getChargeFireTracker().getChargeProgress();
                final float gAlpha = acc.ssoptimizer$getRecoilAnimator().getRecoil() * charge;
                if (chargeSprite != null && gAlpha > 0.0f) {
                    final Color glowTint = colorOverride != null
                            ? colorOverride
                            : ((SpriteUvAccessor) chargeSprite).ssoptimizer$getColor();
                    final float jitterRange = charge == 1.0f ? 2.0f : 0.0f;
                    final ModernRenderOutcome gOut = ModernSpriteGeometry.emitJitteredSpriteStateless(
                            encoder, chargeSprite, readyTexGen, wx, wy, -1.0f, -1.0f,
                            facing - 90.0f, ModernSpriteGeometry.packColor(glowTint, gAlpha * alpha),
                            forceAdditive ? BlendMode.ADDITIVE : null, jitterRange, 2);
                    if (gOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= gOut == ModernRenderOutcome.ENCODED;
                }

                final ModernRenderOutcome hitOut = emitWeaponHitGlow(encoder, acc.ssoptimizer$getDamageEffect(),
                        wx, wy, facing, alpha, readyTexGen);
                if (hitOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= hitOut == ModernRenderOutcome.ENCODED;
            }
        }

        if (pass != WeaponPass.BODY_ONLY && acc.ssoptimizer$isPlasma()) {
            final PlasmaShot[] shots = acc.ssoptimizer$getPlasmaShots();
            final int count = acc.ssoptimizer$getPlasmaShotCount();
            final Vector2f shipLoc = ship.getLocation();
            if (shots != null) {
                for (int i = 0, n = Math.min(count, shots.length); i < n; i++) {
                    final PlasmaShot shot = shots[i];
                    if (shot == null) {
                        continue;
                    }
                    final Vector2f absLoc = aim.getAbsoluteLocation(WeaponSpriteRenderer.getFireOffset(slot, spec, i));
                    final float px = originX + (absLoc.x - shipLoc.x);
                    final float py = originY + (absLoc.y - shipLoc.y);
                    final ModernRenderOutcome pOut = ((PlasmaShotModernState) shot)
                            .ssoptimizer$encodeAt(px, py, alpha, readyTexGen, encoder);
                    if (pOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    encodedAny |= pOut == ModernRenderOutcome.ENCODED;
                }
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome encodeFighterBay(final CommandEncoder encoder,
                                                        final FighterBayAccessor acc,
                                                        final float originX,
                                                        final float originY,
                                                        final float alpha,
                                                        final long readyTexGen) {
        final Ship ship = acc.ssoptimizer$getShip();
        final HitGlowEmitter emitter = acc.ssoptimizer$getHitGlowEmitter();
        if (ship == null || ship.isHulk() || emitter == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Vector2f rel = acc.ssoptimizer$getSlot().computeRelativeLaunchPosition(acc.ssoptimizer$getLaunchPointIndex(), ship);
        return ModernSpriteGeometry.emitHitGlowEmitter(encoder, emitter, readyTexGen,
                originX + rel.x, originY + rel.y, alpha);
    }

    private static ModernRenderOutcome encodeFighterLaunchBay(final CommandEncoder encoder,
                                                              final FighterLaunchBayAccessor acc,
                                                              final float originX,
                                                              final float originY,
                                                              final float alpha,
                                                              final long readyTexGen) {
        final Ship ship = acc.ssoptimizer$getShip();
        final HitGlowEmitter emitter = acc.ssoptimizer$getLaunchGlowEmitter();
        if (ship == null || ship.isHulk() || acc.ssoptimizer$isFakeSlot() || emitter == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Vector2f rel = acc.ssoptimizer$getWeaponSlot().computeRelativeLaunchPosition(acc.ssoptimizer$getCurrLaunchPointIndex(), ship);
        return ModernSpriteGeometry.emitHitGlowEmitter(encoder, emitter, readyTexGen,
                originX + rel.x, originY + rel.y, alpha);
    }

    private static ModernRenderOutcome emitMultiBarrelRecoil(final CommandEncoder encoder,
                                                             final RenderPipeline pipeline,
                                                             final MultiBarrelRecoilTracker tracker,
                                                             final float facing,
                                                             final float worldX,
                                                             final float worldY,
                                                             final float alpha,
                                                             final @Nullable Color colorOverride,
                                                             final boolean forceAdditive,
                                                             final long readyTexGen) {
        if (tracker == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final MultiBarrelRecoilTrackerAccessor acc = (MultiBarrelRecoilTrackerAccessor) tracker;
        final Sprite sprite = acc.ssoptimizer$getRecoilSprite();
        final float[] positions = acc.ssoptimizer$getBarrelPositions();
        final int barrelCount = acc.ssoptimizer$getBarrelCount();
        if (sprite == null || positions == null || barrelCount <= 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor spAcc = (SpriteUvAccessor) sprite;
        final Color tint = colorOverride != null ? colorOverride : spAcc.ssoptimizer$getColor();
        final int abgr = ModernSpriteGeometry.packColor(tint, alpha);
        final BlendMode blend = forceAdditive ? BlendMode.ADDITIVE : null;
        final ProjectileWeaponSpec spec = acc.ssoptimizer$getWeaponSpec();
        final boolean suspendRecoil = spec != null && spec.hasHint(BaseWeaponSpec.WeaponRenderHint.SUSPEND_RECOIL);
        final float baseCenterY = acc.ssoptimizer$getBaseCenterY();
        final float angleDeg = facing - 90.0f;

        float startX = 0.0f;
        boolean encodedAny = false;
        for (int i = 0; i < barrelCount; i++) {
            final float endX = positions[i];
            final float centerY = suspendRecoil
                    ? Float.NEGATIVE_INFINITY
                    : baseCenterY + acc.ssoptimizer$getBarrelRecoil(i);
            final ModernRenderOutcome out = ModernSpriteGeometry.emitSpriteRegionAtCenter(
                    encoder, pipeline, sprite, readyTexGen, worldX, worldY,
                    Float.NEGATIVE_INFINITY, centerY, angleDeg,
                    startX, 0.0f, endX - startX, 1.0f, abgr, blend);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out == ModernRenderOutcome.ENCODED;
            startX = endX;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome emitWeaponSprite(final CommandEncoder encoder,
                                                        final Sprite sprite,
                                                        final float worldX,
                                                        final float worldY,
                                                        final float angleDeg,
                                                        final float alpha,
                                                        final @Nullable Color colorOverride,
                                                        final boolean additive,
                                                        final long readyTexGen) {
        return emitWeaponSprite(encoder, Standard2DPipelines.texturedWorldTriangles(), sprite,
                worldX, worldY, angleDeg, alpha, colorOverride, additive, readyTexGen);
    }

    private static ModernRenderOutcome emitWeaponSprite(final CommandEncoder encoder,
                                                        final RenderPipeline pipeline,
                                                        final Sprite sprite,
                                                        final float worldX,
                                                        final float worldY,
                                                        final float angleDeg,
                                                        final float alpha,
                                                        final @Nullable Color colorOverride,
                                                        final boolean additive,
                                                        final long readyTexGen) {
        if (sprite == null || alpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        final Color tint = colorOverride != null ? colorOverride : acc.ssoptimizer$getColor();
        return ModernSpriteGeometry.emitSpriteAtCenter(
                encoder, pipeline, sprite, readyTexGen,
                worldX, worldY, -1.0f, -1.0f,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                angleDeg, ModernSpriteGeometry.packColor(tint, alpha),
                additive ? BlendMode.ADDITIVE : null);
    }

    private static ModernRenderOutcome emitWithFader(final CommandEncoder encoder,
                                                     final Sprite sprite,
                                                     final float worldX,
                                                     final float worldY,
                                                     final float angleDeg,
                                                     final float alpha,
                                                     final @Nullable Color colorOverride,
                                                     final Fader fader,
                                                     final long readyTexGen) {
        if (sprite == null || fader == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float b = fader.getBrightness();
        if (b <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        final Color tint = colorOverride != null ? colorOverride : acc.ssoptimizer$getColor();
        return ModernSpriteGeometry.emitSpriteAtCenter(
                encoder, Standard2DPipelines.texturedWorldTriangles(), sprite, readyTexGen,
                worldX, worldY, -1.0f, -1.0f,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                angleDeg, ModernSpriteGeometry.packColor(tint, alpha * b * 0.5f),
                BlendMode.ADDITIVE);
    }

    /**
     * 精确复刻 {@link WeaponSpriteRenderer#renderSpecialGlow}，无任何精灵写操作。
     */
    private static ModernRenderOutcome emitSpecialGlow(final CommandEncoder encoder,
                                                       final int numBarrels,
                                                       final AimTracker aim,
                                                       final WeaponSlot slot,
                                                       final BaseWeaponSpec spec,
                                                       final Sprite glowSprite,
                                                       final Color glowColor,
                                                       final float glowAmountArg,
                                                       final float refSpriteHeight,
                                                       final float specWidth,
                                                       final float specHeight,
                                                       final float fluxBonusMult,
                                                       final float alphaMult,
                                                       final float originX,
                                                       final float originY,
                                                       final long readyTexGen) {
        if (glowSprite == null || (glowAmountArg <= 0.0f && fluxBonusMult <= 0.0f) || numBarrels <= 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) glowSprite;
        Color outerColor = acc.ssoptimizer$getColor();
        Color coreColor = Color.WHITE;
        if (glowAmountArg > 0.0f && glowColor != null) {
            outerColor = RenderStateUtils.blendColors(outerColor, glowColor, glowAmountArg * 0.8f);
            coreColor = RenderStateUtils.setAlpha(outerColor, outerColor.getAlpha());
        }
        final float amount = Math.max(glowAmountArg, fluxBonusMult);

        float width = refSpriteHeight * 0.8f * amount / numBarrels;
        if (specWidth >= 0.0f) {
            width = specWidth * amount;
        }
        float height = width * numBarrels;
        if (specHeight >= 0.0f) {
            height = specHeight * amount;
        }
        if (specWidth < 0.0f) {
            width *= -specWidth;
        }
        if (specHeight < 0.0f) {
            // 保持与原版 WeaponSpriteRenderer.renderSpecialGlow 字节码 602-607 行一致。
            width *= -specHeight;
        }

        final float effectiveAlpha = amount * alphaMult;
        final int outerAbgr = ModernSpriteGeometry.packColor(outerColor, effectiveAlpha);
        final int coreAbgr = ModernSpriteGeometry.packColor(coreColor, effectiveAlpha);
        final float outerW = width * 0.85f;
        final float outerH = height * 1.25f * 0.85f;
        final float coreW = width * 0.125f * 0.85f;
        final float coreH = height * 0.5f * 0.85f;
        final float coreJitter = amount > 0.5f ? 2.0f : 0.0f;
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        boolean encodedAny = false;

        for (int i = 0; i < numBarrels; i++) {
            final float angle = aim.getFacing() + WeaponSpriteRenderer.getAngleOffset(slot, spec, i) - 90.0f;
            final Vector2f rel = aim.getRelativeLocation(WeaponSpriteRenderer.getFireOffset(slot, spec, i));
            final float gx = originX + rel.x;
            final float gy = originY + rel.y;

            final ModernRenderOutcome o1 = ModernSpriteGeometry.emitSpriteAtCenter(
                    encoder, pipeline, glowSprite, readyTexGen, gx, gy,
                    outerW, outerH, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    angle, outerAbgr, null);
            if (o1 == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= o1 == ModernRenderOutcome.ENCODED;

            final ModernRenderOutcome o2 = ModernSpriteGeometry.emitJitteredSpriteStateless(
                    encoder, glowSprite, readyTexGen, gx, gy, coreW, coreH,
                    angle, coreAbgr, null, coreJitter, 2);
            if (o2 == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= o2 == ModernRenderOutcome.ENCODED;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome emitWeaponHitGlow(final CommandEncoder encoder,
                                                         final WeaponDamageEffect wde,
                                                         final float weaponWorldX,
                                                         final float weaponWorldY,
                                                         final float facing,
                                                         final float alpha,
                                                         final long readyTexGen) {
        if (wde == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final WeaponDamageEffectAccessor acc = (WeaponDamageEffectAccessor) wde;
        final HitGlowEmitter emitter = acc.ssoptimizer$getHitGlowEmitter();
        if (emitter == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float[] rot = new float[2];
        ModernSpriteGeometry.rotateVec(acc.ssoptimizer$getGlowOffset(), facing, rot);
        return ModernSpriteGeometry.emitHitGlowEmitter(encoder, emitter, readyTexGen,
                weaponWorldX + rot[0], weaponWorldY + rot[1], alpha);
    }

    private static boolean hasActiveDamageGlowStage(final WeaponDamageEffect wde) {
        if (wde == null) {
            return false;
        }
        final WeaponDamageEffectAccessor acc = (WeaponDamageEffectAccessor) wde;
        final Weapon weapon = acc.ssoptimizer$getWeapon();
        if (weapon != null && weapon.isDecorative() && !weapon.getSpec().isShowDamageWhenDecorative()) {
            return false;
        }
        return ((WeaponDamageEffectGlowState) wde).ssoptimizer$isGlowActive();
    }

    private static boolean needsDamageDecalRender(final WeaponDamageEffect wde) {
        if (wde == null) {
            return false;
        }
        final WeaponDamageEffectAccessor acc = (WeaponDamageEffectAccessor) wde;
        final Weapon weapon = acc.ssoptimizer$getWeapon();
        if (weapon != null && weapon.isDecorative() && !weapon.getSpec().isShowDamageWhenDecorative()) {
            return false;
        }
        final DamageDecal[] decals = acc.ssoptimizer$getDecals();
        if (decals == null || decals.length == 0 || decals[0] == null) {
            return false;
        }
        if (decals[0].getOpacity() <= 0.9f) {
            return true;
        }
        final Fader fader = acc.ssoptimizer$getFader();
        return fader != null && fader.getBrightness() > 0.0f;
    }

    /**
     * 精确复刻 {@link WeaponDamageEffect#renderDamageDecals} 的模板裁剪暗化层与 4 块受损贴花。
     */
    private static ModernRenderOutcome encodeWeaponDamageDecals(final CommandEncoder encoder,
                                                                final WeaponDamageEffect wde,
                                                                final float facing,
                                                                final float worldX,
                                                                final float worldY,
                                                                final float alphaMult,
                                                                final long readyTexGen) {
        boolean encodedAny = encodeWeaponDamageDarkening(encoder, wde, worldX, worldY, alphaMult);
        final ModernRenderOutcome decalOut = encodeWeaponDamageDecalQuads(
                encoder, wde, facing, worldX, worldY, alphaMult, readyTexGen);
        if (decalOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= decalOut == ModernRenderOutcome.ENCODED;
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static boolean encodeWeaponDamageDarkening(final CommandEncoder encoder,
                                                       final WeaponDamageEffect wde,
                                                       final float worldX,
                                                       final float worldY,
                                                       final float alphaMult) {
        final WeaponDamageEffectAccessor acc = (WeaponDamageEffectAccessor) wde;
        final DamageDecal[] decals = acc.ssoptimizer$getDecals();
        if (decals == null || decals.length == 0) {
            return false;
        }
        final ComponentHealthTracker health = acc.ssoptimizer$getHealthTracker();
        final Fader fader = acc.ssoptimizer$getFader();
        if (health == null || fader == null) {
            return false;
        }
        final float brightness = fader.getBrightness();
        if (brightness <= 0.0f) {
            return false;
        }
        final float halfSize = acc.ssoptimizer$getDecalSize() * 5.0f;
        final int darkAbgr = ModernSpriteGeometry.packColor(Color.BLACK, alphaMult * 0.5f * brightness);
        encoder.drawQuads(Standard2DPipelines.solidWorldStencilEqualRef(), BlendMode.ALPHA, 0, 1,
                (dst, off) -> ModernSpriteGeometry.writeSolidQuad(dst, off,
                        worldX - halfSize, worldY - halfSize,
                        worldX - halfSize, worldY + halfSize,
                        worldX + halfSize, worldY + halfSize,
                        worldX + halfSize, worldY - halfSize,
                        darkAbgr));
        return true;
    }

    private static ModernRenderOutcome encodeWeaponDamageDecalQuads(final CommandEncoder encoder,
                                                                    final WeaponDamageEffect wde,
                                                                    final float facing,
                                                                    final float worldX,
                                                                    final float worldY,
                                                                    final float alphaMult,
                                                                    final long readyTexGen) {
        final WeaponDamageEffectAccessor acc = (WeaponDamageEffectAccessor) wde;
        final DamageDecal[] decals = acc.ssoptimizer$getDecals();
        if (decals == null || decals.length == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float decalSize = acc.ssoptimizer$getDecalSize();
        boolean encodedAny = false;

        final float rotDeg = facing - 90.0f;
        final double rad = Math.toRadians(rotDeg);
        final float cos = (float) Math.cos(rad);
        final float sin = (float) Math.sin(rad);
        final float stepX = decalSize / 3.0f;
        final float stepY = decalSize * 1.75f;
        final RenderPipeline decalPipeline = Standard2DPipelines.texturedWorldStencilEqualRef();

        float xOff = -stepX;
        float yOff = 0.0f;
        int activeGlowMask = 0;
        boolean hasOverflowGlow = false;
        for (int i = 0; i < decals.length; i++) {
            final DamageDecal decal = decals[i];
            if (decal != null) {
                final DamageDecalState state = (DamageDecalState) decal;
                final Sprite base = state.ssoptimizer$getBaseSprite();
                if (base != null) {
                    final float baseAlpha = state.ssoptimizer$getInverseAlpha() * DecalMath.INV_255 * alphaMult * 0.75f;
                    if (baseAlpha > 0.0f) {
                        final float dx = worldX + xOff * cos - yOff * sin;
                        final float dy = worldY + xOff * sin + yOff * cos;
                        final SpriteUvAccessor baseAcc = (SpriteUvAccessor) base;
                        final int abgr = ModernSpriteGeometry.packColor(baseAcc.ssoptimizer$getColor(), baseAlpha);
                        final ModernRenderOutcome out = ModernSpriteGeometry.emitSpriteAtCenter(
                                encoder, decalPipeline, base, readyTexGen, dx, dy,
                                -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                                rotDeg + baseAcc.ssoptimizer$getAngle(), abgr, BlendMode.ALPHA);
                        if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                        }
                        encodedAny |= out == ModernRenderOutcome.ENCODED;
                    }
                }
                if (state.ssoptimizer$computeGlowLevel(alphaMult) > 0) {
                    if (i < 32) {
                        activeGlowMask |= (1 << i);
                    } else {
                        hasOverflowGlow = true;
                    }
                }
            }
            if ((i & 1) == 0) {
                xOff += stepX;
                yOff = 0.0f;
            } else {
                yOff += stepY;
            }
        }

        if (activeGlowMask != 0 || hasOverflowGlow) {
            xOff = -stepX;
            yOff = 0.0f;
            for (int i = 0; i < decals.length; i++) {
                final DamageDecal decal = decals[i];
                final boolean active = decal != null && (i < 32
                        ? (activeGlowMask & (1 << i)) != 0
                        : ((DamageDecalState) decal).ssoptimizer$computeGlowLevel(alphaMult) > 0);
                if (active) {
                    final DamageDecalState state = (DamageDecalState) decal;
                    final int glowLevel = state.ssoptimizer$computeGlowLevel(alphaMult);
                    final Sprite glow = state.ssoptimizer$getGlowSprite();
                    if (glow != null && glowLevel > 0) {
                        final float dx = worldX + xOff * cos - yOff * sin;
                        final float dy = worldY + xOff * sin + yOff * cos;
                        final SpriteUvAccessor glowAcc = (SpriteUvAccessor) glow;
                        final int abgr = ModernSpriteGeometry.packColorWithAlpha(glowAcc.ssoptimizer$getColor(), glowLevel);
                        final ModernRenderOutcome out = ModernSpriteGeometry.emitSpriteAtCenter(
                                encoder, decalPipeline, glow, readyTexGen, dx, dy,
                                -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                                rotDeg + glowAcc.ssoptimizer$getAngle(), abgr, BlendMode.ADDITIVE);
                        if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                        }
                        encodedAny |= out == ModernRenderOutcome.ENCODED;
                    }
                }
                if ((i & 1) == 0) {
                    xOff += stepX;
                    yOff = 0.0f;
                } else {
                    yOff += stepY;
                }
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

}
