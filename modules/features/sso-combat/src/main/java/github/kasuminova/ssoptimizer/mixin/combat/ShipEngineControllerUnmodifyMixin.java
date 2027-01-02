package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.SoundManager;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.Ship.ShipCommandItem;
import com.fs.starfarer.combat.entities.ship.MovementStatsProvider;
import com.fs.starfarer.combat.entities.ship.ShipEngineController.EngineControllerState;
import com.fs.starfarer.combat.entities.ship.ShipEngineController.EngineOwner;
import com.fs.starfarer.combat.entities.ship.ShipEngineController.ShipEngine;
import com.fs.starfarer.combat.entities.ship.ShipStats;
import com.fs.starfarer.loading.specs.EngineSlot;
import com.fs.starfarer.loading.specs.HullStyle;
import com.fs.starfarer.loading.specs.SoundSet;
import com.fs.starfarer.loading.specs.SoundSpec;
import com.fs.starfarer.prototype.Utils;
import github.kasuminova.ssoptimizer.common.combat.StatMutationBridge;
import github.kasuminova.ssoptimizer.common.combat.engine.ShipEngineControllerState;
import github.kasuminova.ssoptimizer.common.combat.engine.ShipEngineFastBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.RandomAccess;

/**
 * 优化 {@code ShipEngineController} 的每帧推进、命令处理、受损比例计算与有效属性重算热路径。
 * 发生状态切换或强制熄火时直接交由原版流程处理，以保留浮字文本与外部回调语义。
 */
@Mixin(targets = GameClassNames.SHIP_ENGINE_CONTROLLER_DOTTED, remap = false)
public abstract class ShipEngineControllerUnmodifyMixin {

    @Unique
    private static final String SSOPTIMIZER$ZERO_FLUX_BOOST_KEY = "zero_flux_boost";

    @Unique
    private static final String SSOPTIMIZER$ENGINE_DAMAGE_KEY = "engine_damage_penalty";

    @Unique
    private static final String SSOPTIMIZER$ZERO_FLUX_TURN_MULT_KEY = "zero_flux_boost_turn_rate_bonus_mult";

    @Shadow
    private float acceleration;

    @Shadow
    private float deceleration;

    @Shadow
    private float maxSpeed;

    @Shadow
    private float maxTurnRate;

    @Shadow
    private float turnAcceleration;

    @Shadow
    private float turnDeceleration;

    @Shadow
    private EngineOwner engineOwner;

    @Shadow
    private MovementStatsProvider stats;

    @Shadow
    private Engine engineGlow;

    @Shadow
    private float zeroFluxEngineBoost;

    @Shadow
    private float strafeAccelMult;

    @Shadow
    private SoundSpec engineDamageSoundSpec;

    @Shadow
    private SoundSet engineDamageSoundSet;

    @Shadow
    private float engineSoundVolume;

    @Shadow
    private List<ShipEngine> engines;

    @Shadow
    private EngineControllerState state;

    @Shadow
    private float engineDamageSoundTimer;

    @Shadow
    private boolean wasAccelerating;

    @Shadow
    private int framesSinceAcceleration;

    @Shadow
    private boolean engineMalfunction;

    @Shadow
    private boolean forceDisabledThisFrame;

    @Shadow
    private boolean zeroFluxBoostApplied;

    @Shadow
    private float lastDisabledFraction;

    @Shadow
    private float driftDueToEngineDamage;

    @Shadow
    private float flameoutTimer;

    @Shadow
    private boolean wasEngineUsedLastFrame;

    @Shadow
    private boolean accelerating;

    @Shadow
    private boolean acceleratingBackwards;

    @Shadow
    private boolean decelerating;

    @Shadow
    private boolean turningLeft;

    @Shadow
    private boolean turningRight;

    @Shadow
    private boolean strafingLeft;

    @Shadow
    private boolean strafingRight;

    @Shadow
    private boolean unusedBoolean;

    @Shadow
    public abstract void computeEffectiveStats();

    @Shadow
    public abstract boolean isDisabled();

    @Shadow
    public abstract boolean isFlamingOut();

    @Shadow
    public abstract boolean isAccelerating();

    @Shadow
    public abstract void interruptContrail();

    @Unique
    private transient @Nullable ShipEngineControllerState ssoptimizer$engineStatsState;

    @Unique
    private ShipEngineControllerState ssoptimizer$ensureEngineStatsState() {
        ShipEngineControllerState state = this.ssoptimizer$engineStatsState;
        if (state == null) {
            state = new ShipEngineControllerState();
            this.ssoptimizer$engineStatsState = state;
        }
        return state;
    }

    @Unique
    private void ssoptimizer$ensureMovementStats(final ShipEngineControllerState cache) {
        final MovementStatsProvider provider = this.stats;
        if (cache.cachedStatsProvider == provider && cache.cachedMaxSpeedStat != null) {
            return;
        }
        cache.cachedStatsProvider = provider;
        cache.cachedMaxSpeedStat = provider.getMaxSpeed();
        cache.cachedAccelStat = provider.getAcceleration();
        cache.cachedDecelStat = provider.getDeceleration();
        cache.cachedMaxTurnRateStat = provider.getMaxTurnRate();
        cache.cachedTurnAccelStat = provider.getTurnAcceleration();
        cache.zeroFluxCacheValid = false;
    }

    @Inject(method = "advance(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastAdvance(final float amount, final CallbackInfo ci) {
        final List<ShipEngine> engineList = this.engines;
        if (!(engineList instanceof RandomAccess)) {
            return;
        }

        if (this.flameoutTimer != 0.0f) {
            this.flameoutTimer -= amount;
            if (this.flameoutTimer <= 0.0f) {
                this.flameoutTimer = 0.0f;
            }
        }

        final int engineCount = engineList.size();
        for (int i = 0; i < engineCount; i++) {
            engineList.get(i).advance(amount);
        }

        this.computeEffectiveStats();
        this.engineGlow.advance(amount);
        this.engineDamageSoundTimer -= amount;

        final EngineOwner owner = this.engineOwner;
        if (!owner.isMissile() && !owner.isDrone() && (!owner.isFighter() || owner.isWingLeader())) {
            float level = this.engineGlow.getEngineLevel();
            final float pitch = this.engineGlow.isEngineLevelFromGlow() ? 1.0f : 0.5f;
            level *= this.engineSoundVolume;
            if (level > 0.0f && !this.isDisabled() && this.engineDamageSoundTimer <= 0.0f) {
                final Vector2f loc = owner.getLocation();
                final Vector2f vel = owner.getVelocity();
                SoundManager.playSoundLoop(
                        this.engineDamageSoundSpec,
                        this,
                        pitch,
                        level,
                        loc.x,
                        loc.y,
                        vel.x,
                        vel.y
                );
            }
        }

        if (owner instanceof Ship) {
            final List<EngineSlot> locs = owner.getEngineLocations();
            if (!locs.isEmpty() && locs.get(0).isOmegaMode()) {
                final boolean accel = this.isAccelerating();
                if (!accel) {
                    if (this.wasAccelerating) {
                        this.framesSinceAcceleration++;
                    }
                    if (this.framesSinceAcceleration > 5) {
                        this.interruptContrail();
                        this.framesSinceAcceleration = 0;
                    }
                } else {
                    this.wasAccelerating = true;
                    this.framesSinceAcceleration = 0;
                }
            }
        }

        ci.cancel();
    }

    @Inject(method = "computeDisabledFraction(Z)F", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastComputeDisabledFraction(final boolean ignorePermanentAdjustment, final CallbackInfoReturnable<Float> cir) {
        final List<ShipEngine> engineList = this.engines;
        if (!(engineList instanceof RandomAccess)) {
            return;
        }
        if (this.forceDisabledThisFrame) {
            this.forceDisabledThisFrame = false;
            cir.setReturnValue(1.0f);
            return;
        }

        float disabledFraction = 0.0f;
        float malfunctionFraction = 0.0f;
        final int count = engineList.size();
        for (int i = 0; i < count; i++) {
            final ShipEngine engine = engineList.get(i);
            final ShipEngineFastBridge fastEngine = (ShipEngineFastBridge) (Object) engine;
            if (fastEngine.ssoptimizer$isDisabledFast() && !engine.getEngineSlot().isSystemActivated()) {
                final float contrib = engine.getContribution();
                disabledFraction += contrib;
                if (fastEngine.ssoptimizer$isMalfunctionedFast()
                        && !fastEngine.ssoptimizer$isPermanentlyDisabledFast()) {
                    malfunctionFraction += contrib;
                }
            }
        }

        if (this.engineOwner instanceof Ship ship && !ignorePermanentAdjustment && disabledFraction < 1.0f) {
            final float denom = ship.getEngineFractionPermanentlyDisabled() + malfunctionFraction;
            if (denom > 0.0f && denom < 1.0f) {
                disabledFraction = (disabledFraction - denom) / (1.0f - denom);
            }
        }

        this.engineMalfunction = (malfunctionFraction > disabledFraction * 0.5f);
        cir.setReturnValue(disabledFraction);
    }

    @Inject(method = "computeEffectiveStats(Z)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$beginComputeEffectiveStats(final boolean showFloaty, final CallbackInfo ci) {
        final ShipEngineControllerState cache = this.ssoptimizer$ensureEngineStatsState();
        cache.clearedZeroFluxThisCall = false;
        cache.clearedEngineDamageThisCall = false;

        final EngineControllerState currentState = this.state;
        if (currentState == EngineControllerState.FLAMING_OUT || this.forceDisabledThisFrame) {
            return;
        }

        final List<ShipEngine> engineList = this.engines;
        if (!(engineList instanceof RandomAccess)) {
            return;
        }

        final int engineCount = engineList.size();
        final EngineOwner owner = this.engineOwner;
        boolean anyDisabled = false;
        float rawDriftNonSys = 0.0f;
        float rawDriftSys = 0.0f;

        if (engineCount > 0) {
            float rawDisabledFraction = 0.0f;
            float malfunctionFraction = 0.0f;

            for (int i = 0; i < engineCount; i++) {
                final ShipEngine engine = engineList.get(i);
                final ShipEngineFastBridge fastEngine = (ShipEngineFastBridge) (Object) engine;
                if (fastEngine.ssoptimizer$isDisabledFast()) {
                    anyDisabled = true;
                    final float contrib = engine.getContribution();
                    final float driftTerm = contrib * engine.getDriftContribution() * 2.0f;
                    if (engine.getEngineSlot().isSystemActivated()) {
                        rawDriftSys += driftTerm;
                    } else {
                        rawDriftNonSys += driftTerm;
                        rawDisabledFraction += contrib;
                        if (fastEngine.ssoptimizer$isMalfunctionedFast()
                                && !fastEngine.ssoptimizer$isPermanentlyDisabledFast()) {
                            malfunctionFraction += contrib;
                        }
                    }
                }
            }

            float effectiveDisabledFraction = rawDisabledFraction;
            if (owner instanceof Ship ship && effectiveDisabledFraction < 1.0f) {
                final float denom = ship.getEngineFractionPermanentlyDisabled() + malfunctionFraction;
                if (denom > 0.0f && denom < 1.0f) {
                    effectiveDisabledFraction = (effectiveDisabledFraction - denom) / (1.0f - denom);
                }
            }

            final float threshold = this.engineGlow.isSystemActivationActive() ? 0.99f : 0.5f;
            if (currentState == EngineControllerState.ACTIVE
                    && ((this.flameoutTimer <= 0.0f && effectiveDisabledFraction > threshold)
                            || effectiveDisabledFraction >= 1.0f)) {
                return;
            }
            if (currentState == EngineControllerState.REPAIRING && effectiveDisabledFraction <= threshold) {
                return;
            }

            this.engineMalfunction = (malfunctionFraction > rawDisabledFraction * 0.5f);

            if (rawDisabledFraction != this.lastDisabledFraction) {
                this.ssoptimizer$ensureMovementStats(cache);
                final MutableStat maxSpdStat = cache.cachedMaxSpeedStat;
                final MutableStat maxTurnStat = cache.cachedMaxTurnRateStat;
                final MutableStat accStat = cache.cachedAccelStat;
                final MutableStat decStat = cache.cachedDecelStat;
                final MutableStat turnAccStat = cache.cachedTurnAccelStat;
                if (maxSpdStat == null || maxTurnStat == null || accStat == null
                        || decStat == null || turnAccStat == null) {
                    return;
                }
                if (rawDisabledFraction > 0.0f) {
                    float mult = 1.0f - rawDisabledFraction;
                    if (mult < 0.0f) {
                        mult = 0.0f;
                    } else if (mult > 1.0f) {
                        mult = 1.0f;
                    }
                    cache.engineDamageClean = false;
                    maxSpdStat.modifyMult(SSOPTIMIZER$ENGINE_DAMAGE_KEY, mult);
                    maxTurnStat.modifyMult(SSOPTIMIZER$ENGINE_DAMAGE_KEY, mult);
                    accStat.modifyMult(SSOPTIMIZER$ENGINE_DAMAGE_KEY, mult);
                    decStat.modifyMult(SSOPTIMIZER$ENGINE_DAMAGE_KEY, mult);
                    turnAccStat.modifyMult(SSOPTIMIZER$ENGINE_DAMAGE_KEY, mult);
                } else if (!cache.engineDamageClean) {
                    maxSpdStat.unmodify(SSOPTIMIZER$ENGINE_DAMAGE_KEY);
                    maxTurnStat.unmodify(SSOPTIMIZER$ENGINE_DAMAGE_KEY);
                    accStat.unmodify(SSOPTIMIZER$ENGINE_DAMAGE_KEY);
                    decStat.unmodify(SSOPTIMIZER$ENGINE_DAMAGE_KEY);
                    turnAccStat.unmodify(SSOPTIMIZER$ENGINE_DAMAGE_KEY);
                    cache.engineDamageClean = true;
                }
                this.lastDisabledFraction = rawDisabledFraction;
            }
        }

        this.ssoptimizer$ensureMovementStats(cache);

        final ShipStats ownerStats = owner.getStats();
        if (ownerStats != null) {
            this.zeroFluxEngineBoost = ownerStats.getZeroFluxSpeedBoost().getModifiedValue();
        }

        final MutableStat maxSpeedStat = cache.cachedMaxSpeedStat;
        final MutableStat maxTurnRateStat = cache.cachedMaxTurnRateStat;
        final MutableStat accelStat = cache.cachedAccelStat;
        final MutableStat decelStat = cache.cachedDecelStat;
        final MutableStat turnAccelStat = cache.cachedTurnAccelStat;
        if (maxSpeedStat == null || maxTurnRateStat == null || accelStat == null
                || decelStat == null || turnAccelStat == null) {
            return;
        }

        if (owner.isEngineBoostActive()) {
            boolean needApply;
            if (!this.zeroFluxBoostApplied) {
                needApply = true;
            } else {
                final int maxSpeedGen = (maxSpeedStat instanceof StatMutationBridge bridge)
                        ? bridge.ssoptimizer$getMutationGeneration()
                        : -1;
                if (cache.zeroFluxCacheValid
                        && maxSpeedGen != -1
                        && maxSpeedGen == cache.lastZeroFluxMaxSpeedGen
                        && Float.floatToRawIntBits(this.zeroFluxEngineBoost) == Float.floatToRawIntBits(cache.lastAppliedZeroFluxBoost)) {
                    needApply = false;
                } else {
                    final MutableStat.StatMod existingMod = maxSpeedStat.getFlatStatMod(SSOPTIMIZER$ZERO_FLUX_BOOST_KEY);
                    needApply = existingMod != null && existingMod.getValue() != this.zeroFluxEngineBoost;
                    if (!needApply && maxSpeedGen != -1) {
                        cache.lastZeroFluxMaxSpeedGen = maxSpeedGen;
                        cache.lastAppliedZeroFluxBoost = this.zeroFluxEngineBoost;
                        cache.zeroFluxCacheValid = true;
                    }
                }
            }

            if (needApply) {
                if (!owner.isMissile() && !this.zeroFluxBoostApplied) {
                    final HullStyle hullStyle = owner.getHullStyle();
                    final Vector2f loc = owner.getLocation();
                    final Vector2f vel = owner.getVelocity();
                    SoundManager.playSoundAtLocation(
                            this.engineDamageSoundSet.getSoundSpec(hullStyle, owner.getHullSize()),
                            1.0f,
                            this.engineSoundVolume,
                            loc.x,
                            loc.y,
                            vel.x,
                            vel.y
                    );
                }

                float turnRateMult = 1.0f;
                if (ownerStats != null && owner instanceof Ship) {
                    turnRateMult = ownerStats.getDynamic().getValue(SSOPTIMIZER$ZERO_FLUX_TURN_MULT_KEY);
                }
                cache.zeroFluxBoostClean = false;
                maxSpeedStat.modifyFlat(SSOPTIMIZER$ZERO_FLUX_BOOST_KEY, this.zeroFluxEngineBoost);
                maxTurnRateStat.modifyFlat(SSOPTIMIZER$ZERO_FLUX_BOOST_KEY, 10.0f * turnRateMult);

                if (maxSpeedStat instanceof StatMutationBridge bridge) {
                    cache.lastZeroFluxMaxSpeedGen = bridge.ssoptimizer$getMutationGeneration();
                    cache.lastAppliedZeroFluxBoost = this.zeroFluxEngineBoost;
                    cache.zeroFluxCacheValid = true;
                } else {
                    cache.zeroFluxCacheValid = false;
                }

                if (!this.zeroFluxBoostApplied) {
                    this.engineGlow.fadeIn();
                }
                this.zeroFluxBoostApplied = true;
            }
        } else {
            if (!cache.zeroFluxBoostClean || this.zeroFluxBoostApplied) {
                maxSpeedStat.unmodify(SSOPTIMIZER$ZERO_FLUX_BOOST_KEY);
                maxTurnRateStat.unmodify(SSOPTIMIZER$ZERO_FLUX_BOOST_KEY);
                cache.zeroFluxBoostClean = true;
            }
            if (this.zeroFluxBoostApplied) {
                this.engineGlow.fadeOut();
                this.zeroFluxBoostApplied = false;
            }
            cache.zeroFluxCacheValid = false;
        }

        if (currentState == EngineControllerState.REPAIRING) {
            this.acceleration = 1.0f;
            this.deceleration = 1.0f;
            this.maxSpeed = 1.0f;
            this.maxTurnRate = 1.0f;
            this.turnAcceleration = 1.0f;
            this.turnDeceleration = 1.0f;
            this.driftDueToEngineDamage = 0.0f;
            ci.cancel();
            return;
        }

        float accel = accelStat.getModifiedValue();
        float decel = decelStat.getModifiedValue();
        float maxSpd = maxSpeedStat.getModifiedValue();

        if (owner instanceof Ship ship && ship.isFighter()
                && ship.getWing() != null && ship.getWing().getSourceShip() != null) {
            final Ship sourceShip = ship.getWing().getSourceShip();
            if (sourceShip.isPullBackFighters() || ship.getWing().isReturning(ship)) {
                maxSpd = Math.max(maxSpd, sourceShip.getMaxSpeed() + 20.0f);
            }
        }

        float maxTurn = maxTurnRateStat.getModifiedValue();
        float turnAccel = turnAccelStat.getModifiedValue();
        float turnDecel = turnAccel * 0.5f;

        if (accel < 1.0f) {
            accel = 1.0f;
        }
        if (decel < 1.0f) {
            decel = 1.0f;
        }
        if (maxSpd < 1.0f) {
            maxSpd = 1.0f;
        }
        if (maxTurn < 1.0f) {
            maxTurn = 1.0f;
        }
        if (turnAccel < 1.0f) {
            turnAccel = 1.0f;
        }
        if (turnDecel < 1.0f) {
            turnDecel = 1.0f;
        }

        this.acceleration = accel;
        this.deceleration = decel;
        this.maxSpeed = maxSpd;
        this.maxTurnRate = maxTurn;
        this.turnAcceleration = turnAccel;
        this.turnDeceleration = turnDecel;

        if (!anyDisabled) {
            this.driftDueToEngineDamage = 0.0f;
        } else {
            float drift = rawDriftNonSys;
            if (rawDriftSys != 0.0f && this.engineGlow.isSystemActivationActive()) {
                drift += rawDriftSys;
            }
            this.driftDueToEngineDamage = drift * turnAccel;
        }

        ci.cancel();
    }

    @Inject(method = "processCommands(Ljava/util/List;F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastProcessCommands(final List<ShipCommandItem> commands, final float amount, final CallbackInfo ci) {
        if (!(commands instanceof RandomAccess)) {
            return;
        }

        this.wasEngineUsedLastFrame = false;
        this.accelerating = false;
        this.acceleratingBackwards = false;
        this.decelerating = false;
        this.turningLeft = false;
        this.turningRight = false;
        this.strafingLeft = false;
        this.strafingRight = false;

        final int size = commands.size();
        if (this.isDisabled() || this.isFlamingOut()) {
            if (size > 0) {
                int writeIdx = 0;
                for (int i = 0; i < size; i++) {
                    final ShipCommandItem item = commands.get(i);
                    switch (item.command) {
                        case TURN_LEFT :
                        case TURN_RIGHT :
                        case STRAFE_LEFT :
                        case STRAFE_RIGHT :
                        case ACCELERATE :
                        case ACCELERATE_BACKWARDS :
                        case DECELERATE :
                        case TRIGGER_AUTO_SLOWDOWN :
                            break;
                        default :
                            if (writeIdx != i) {
                                commands.set(writeIdx, item);
                            }
                            writeIdx++;
                            break;
                    }
                }
                ssoptimizer$trimTail(commands, size, writeIdx);
            }
            ci.cancel();
            return;
        }

        if (amount <= 0.0f) {
            ci.cancel();
            return;
        }

        this.unusedBoolean = false;
        boolean turned = false;

        if (size > 0) {
            int writeIdx = 0;
            for (int i = 0; i < size; i++) {
                final ShipCommandItem item = commands.get(i);
                switch (item.command) {
                    case TURN_LEFT :
                        this.turningLeft = true;
                        this.ssoptimizer$turnScalar(amount, false);
                        turned = true;
                        break;
                    case TURN_RIGHT :
                        this.turningRight = true;
                        this.ssoptimizer$turnScalar(amount, true);
                        turned = true;
                        break;
                    case STRAFE_LEFT :
                        this.strafingLeft = true;
                        this.ssoptimizer$strafeScalar(amount, 1.0f);
                        this.wasEngineUsedLastFrame = true;
                        break;
                    case STRAFE_RIGHT :
                        this.strafingRight = true;
                        this.ssoptimizer$strafeScalar(amount, -1.0f);
                        this.wasEngineUsedLastFrame = true;
                        break;
                    case ACCELERATE :
                        this.accelerating = true;
                        this.ssoptimizer$accelerateScalar(amount, false);
                        this.wasEngineUsedLastFrame = true;
                        break;
                    case DECELERATE :
                        this.decelerating = true;
                        this.ssoptimizer$decelerateScalar(amount);
                        this.wasEngineUsedLastFrame = true;
                        break;
                    case ACCELERATE_BACKWARDS :
                        this.acceleratingBackwards = true;
                        this.ssoptimizer$accelerateScalar(amount, true);
                        this.wasEngineUsedLastFrame = true;
                        break;
                    case TRIGGER_AUTO_SLOWDOWN :
                        this.ssoptimizer$clampSpeedScalar(amount);
                        this.wasEngineUsedLastFrame = true;
                        break;
                    default :
                        if (writeIdx != i) {
                            commands.set(writeIdx, item);
                        }
                        writeIdx++;
                        break;
                }
            }
            ssoptimizer$trimTail(commands, size, writeIdx);
        }

        if ((!turned || this.driftDueToEngineDamage != 0.0f) && !this.engineOwner.isHulk()) {
            float angVel = this.engineOwner.getAngularVelocity();
            if (this.driftDueToEngineDamage != 0.0f) {
                angVel += this.driftDueToEngineDamage * amount;
                this.engineOwner.setAngularVelocity(angVel);
            }
            if (!turned) {
                angVel = this.engineOwner.getAngularVelocity();
                float decel = amount * this.turnDeceleration;
                final float sign = Math.signum(angVel);
                if (decel > Math.abs(angVel)) {
                    decel = angVel * sign;
                }
                this.engineOwner.setAngularVelocity(angVel - decel * sign);
            }
        }

        ci.cancel();
    }

    @Unique
    private static void ssoptimizer$trimTail(final List<ShipCommandItem> commands, final int size, final int writeIdx) {
        if (writeIdx == 0) {
            commands.clear();
        } else if (writeIdx < size) {
            for (int k = size - 1; k >= writeIdx; k--) {
                commands.remove(k);
            }
        }
    }

    @Unique
    private void ssoptimizer$turnScalar(final float amount, final boolean right) {
        final float sign = right ? -1.0f : 1.0f;
        float angVel = this.engineOwner.getAngularVelocity();
        final float delta = sign * amount * this.turnAcceleration;
        if (Math.abs(angVel) > this.maxTurnRate) {
            float decel = Math.signum(angVel) * amount * this.turnAcceleration * 2.0f;
            if (Math.abs(angVel) < Math.abs(decel)) {
                decel = angVel;
            }
            angVel -= decel;
        } else if (Math.abs(angVel + delta) > this.maxTurnRate) {
            angVel = this.maxTurnRate * sign;
        } else if (Math.abs(angVel + delta) <= this.maxTurnRate) {
            angVel += delta;
        }
        this.engineOwner.setAngularVelocity(angVel);
    }

    @Unique
    private void ssoptimizer$strafeScalar(final float amount, final float dir) {
        final float angleRad = (this.engineOwner.getFacing() + 90.0f * dir) * Utils.degreesToRadians;
        final float scale = amount * this.acceleration * this.strafeAccelMult;
        final Vector2f vel = this.engineOwner.getVelocity();
        vel.x += (float) Math.cos(angleRad) * scale;
        vel.y += (float) Math.sin(angleRad) * scale;
        final float speed = (float) Math.sqrt(vel.x * vel.x + vel.y * vel.y);
        if (speed >= this.maxSpeed) {
            float decel = this.acceleration * 2.0f * amount;
            if (speed - decel < this.maxSpeed) {
                decel = speed - this.maxSpeed;
            }
            final float factor = (speed - decel) / speed;
            vel.x *= factor;
            vel.y *= factor;
        }
        this.engineGlow.showDecelerating(amount);
    }

    @Unique
    private void ssoptimizer$accelerateScalar(final float amount, final boolean backwards) {
        float facing = this.engineOwner.getFacing();
        if (backwards) {
            facing += 180.0f;
        }
        final float angleRad = facing * Utils.degreesToRadians;
        final float scale = amount * (backwards ? this.deceleration : this.acceleration);
        final Vector2f vel = this.engineOwner.getVelocity();
        vel.x += (float) Math.cos(angleRad) * scale;
        vel.y += (float) Math.sin(angleRad) * scale;
        final float speed = (float) Math.sqrt(vel.x * vel.x + vel.y * vel.y);
        if (speed >= this.maxSpeed) {
            float decel = Math.max(this.acceleration, this.deceleration) * 2.0f * amount;
            if (speed - decel < this.maxSpeed) {
                decel = speed - this.maxSpeed;
            }
            final float factor = (speed - decel) / speed;
            vel.x *= factor;
            vel.y *= factor;
        }
        if (backwards) {
            this.engineGlow.showDecelerating(amount);
        } else {
            this.engineGlow.showAccelerating(amount);
        }
    }

    @Unique
    private void ssoptimizer$decelerateScalar(final float amount) {
        final Vector2f vel = this.engineOwner.getVelocity();
        final float origSpeed = (float) Math.sqrt(vel.x * vel.x + vel.y * vel.y);
        if (origSpeed != 0.0f) {
            final float decelMag = amount * this.deceleration;
            final float invLen = -decelMag / origSpeed;
            final float dx = vel.x * invLen;
            final float dy = vel.y * invLen;
            vel.x += dx;
            vel.y += dy;
            final float speed = (float) Math.sqrt(vel.x * vel.x + vel.y * vel.y);
            if (speed >= this.maxSpeed) {
                float decel = this.acceleration * 2.0f * amount;
                if (speed - decel < this.maxSpeed) {
                    decel = speed - this.maxSpeed;
                }
                final float factor = (speed - decel) / speed;
                vel.x *= factor;
                vel.y *= factor;
            }
            final float dLen = Math.abs(decelMag);
            if (speed <= 1.0f || speed < dLen) {
                vel.set(0.0f, 0.0f);
            }
        }
        this.engineGlow.showDecelerating(amount);
    }

    @Unique
    private void ssoptimizer$clampSpeedScalar(final float amount) {
        final Vector2f vel = this.engineOwner.getVelocity();
        final float speed = (float) Math.sqrt(vel.x * vel.x + vel.y * vel.y);
        if (speed > this.maxSpeed) {
            float decel = this.acceleration * 2.0f * amount;
            if (speed - decel < this.maxSpeed) {
                decel = speed - this.maxSpeed;
            }
            final float factor = (speed - decel) / speed;
            vel.x *= factor;
            vel.y *= factor;
            if (speed <= 1.0f) {
                vel.set(0.0f, 0.0f);
            }
        }
        this.engineGlow.showDecelerating(amount);
    }

    @Redirect(
            method = "computeEffectiveStats(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/MutableStat;modifyFlat(Ljava/lang/String;F)V"
            )
    )
    private void ssoptimizer$trackModifyFlat(final MutableStat stat, final String source, final float value) {
        if (SSOPTIMIZER$ZERO_FLUX_BOOST_KEY.equals(source)) {
            final ShipEngineControllerState cache = this.ssoptimizer$ensureEngineStatsState();
            cache.zeroFluxBoostClean = false;
            cache.zeroFluxCacheValid = false;
        }
        stat.modifyFlat(source, value);
    }

    @Redirect(
            method = "computeEffectiveStats(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/MutableStat;modifyMult(Ljava/lang/String;F)V"
            )
    )
    private void ssoptimizer$trackModifyMult(final MutableStat stat, final String source, final float value) {
        if (SSOPTIMIZER$ENGINE_DAMAGE_KEY.equals(source)) {
            this.ssoptimizer$ensureEngineStatsState().engineDamageClean = false;
        }
        stat.modifyMult(source, value);
    }

    @Redirect(
            method = "computeEffectiveStats(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/MutableStat;unmodify(Ljava/lang/String;)V"
            )
    )
    private void ssoptimizer$skipRedundantUnmodify(final MutableStat stat, final String source) {
        if (SSOPTIMIZER$ZERO_FLUX_BOOST_KEY.equals(source)) {
            final ShipEngineControllerState cache = this.ssoptimizer$ensureEngineStatsState();
            if (cache.zeroFluxBoostClean && !this.zeroFluxBoostApplied) {
                return;
            }
            stat.unmodify(source);
            cache.clearedZeroFluxThisCall = true;
            cache.zeroFluxCacheValid = false;
            return;
        }
        if (SSOPTIMIZER$ENGINE_DAMAGE_KEY.equals(source)) {
            final ShipEngineControllerState cache = this.ssoptimizer$ensureEngineStatsState();
            if (cache.engineDamageClean) {
                return;
            }
            stat.unmodify(source);
            cache.clearedEngineDamageThisCall = true;
            return;
        }
        stat.unmodify(source);
    }

    @Inject(method = "computeEffectiveStats(Z)V", at = @At("RETURN"))
    private void ssoptimizer$finishComputeEffectiveStats(final boolean showFloaty, final CallbackInfo ci) {
        final ShipEngineControllerState cache = this.ssoptimizer$engineStatsState;
        if (cache == null) {
            return;
        }
        if (cache.clearedZeroFluxThisCall) {
            cache.zeroFluxBoostClean = true;
            cache.clearedZeroFluxThisCall = false;
        }
        if (cache.clearedEngineDamageThisCall) {
            cache.engineDamageClean = true;
            cache.clearedEngineDamageThisCall = false;
        }
    }

}
