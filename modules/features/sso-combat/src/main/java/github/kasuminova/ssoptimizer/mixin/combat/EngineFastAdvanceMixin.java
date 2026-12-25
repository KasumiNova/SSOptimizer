package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.util.Fader;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.ContrailEmitter;
import com.fs.starfarer.combat.entities.ContrailEngine;
import com.fs.starfarer.combat.entities.Engine;
import com.fs.starfarer.combat.entities.Engine.EngineState;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.ship.ShipEngineController;
import com.fs.starfarer.combat.entities.ship.ShipEngineController.EngineOwner;
import com.fs.starfarer.loading.specs.EngineSlot;
import com.fs.starfarer.prototype.Utils;
import com.fs.starfarer.util.ColorShifter;
import com.fs.starfarer.util.ValueShifter;
import github.kasuminova.ssoptimizer.common.combat.engine.EngineFastBridge;
import github.kasuminova.ssoptimizer.common.combat.engine.EngineVersionedMap;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.awt.Color;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;

/**
 * 为 {@code Engine} 维护与原版 {@code engineStates}、{@code contrailEmitters} 同步的平铺槽位缓存，
 * 消除每帧推进与状态查询中的 {@code HashMap.get}、{@code Iterator} 分配及未加速时的无效尾迹计算。
 */
@Mixin(targets = GameClassNames.ENGINE_DOTTED, remap = false)
public abstract class EngineFastAdvanceMixin implements EngineFastBridge {

    @Unique
    private static final int SSOPTIMIZER$LINEAR_SCAN_LIMIT = 32;

    @Shadow
    private ShipEngineController engineController;

    @Shadow
    private EngineOwner owner;

    @Shadow
    private Fader primaryFader;

    @Shadow
    private Fader secondaryFader;

    @Shadow
    private Map<EngineSlot, EngineState> engineStates;

    @Shadow
    private float engineLevel;

    @Shadow
    private boolean engineLevelFromGlow;

    @Shadow
    private float accelTimer;

    @Shadow
    private float decelTimer;

    @Shadow
    private Map<EngineSlot, ContrailEmitter> contrailEmitters;

    @Shadow
    private float pulseTimer;

    @Shadow
    private ColorShifter colorShifter;

    @Shadow
    private ColorShifter contrailColorShifter;

    @Shadow
    private ValueShifter lengthShifter;

    @Shadow
    private ValueShifter widthShifter;

    @Shadow
    private ValueShifter glowShifter;

    @Shadow
    private float colorShiftFraction;

    @Shadow
    private boolean boostedFlameMode;

    @Shadow
    private boolean spreadIncreasing;

    @Shadow
    private boolean emitContrails;

    @Shadow
    private boolean decelGlowActive;

    @Shadow
    public abstract EngineState getState(EngineSlot slot);

    @Unique
    private transient EngineSlot ssoptimizer$lastSlot;

    @Unique
    private transient EngineState ssoptimizer$lastState;

    @Unique
    private transient EngineSlot[] ssoptimizer$cachedSlots;

    @Unique
    private transient EngineState[] ssoptimizer$cachedStates;

    @Unique
    private transient ContrailEmitter[] ssoptimizer$cachedEmitters;

    @Unique
    private transient int ssoptimizer$cachedCount;

    @Unique
    private transient Map<EngineSlot, EngineState> ssoptimizer$cachedStatesMap;

    @Unique
    private transient int ssoptimizer$cachedStatesVersion = -1;

    @Unique
    private transient Map<EngineSlot, ContrailEmitter> ssoptimizer$cachedEmittersMap;

    @Unique
    private transient int ssoptimizer$cachedEmittersVersion = -1;

    // 仅供战斗主线程向 ContrailEngine.addSegment 传参使用；addSegment 内部会拷贝坐标，不保留该实例引用。
    @Unique
    private transient Vector2f ssoptimizer$scratchPos;

    @Inject(method = "<init>(Lcom/fs/starfarer/combat/entities/ship/ShipEngineController;)V", at = @At("RETURN"))
    private void ssoptimizer$wrapVersionedMaps(final ShipEngineController controller, final CallbackInfo ci) {
        if (this.engineStates != null && !(this.engineStates instanceof EngineVersionedMap<?, ?>)) {
            this.engineStates = new EngineVersionedMap<>(this.engineStates);
        }
        if (this.contrailEmitters != null && !(this.contrailEmitters instanceof EngineVersionedMap<?, ?>)) {
            this.contrailEmitters = new EngineVersionedMap<>(this.contrailEmitters);
        }
    }

    @Unique
    private int ssoptimizer$currentStatesVersion() {
        final Map<EngineSlot, EngineState> map = this.engineStates;
        if (map instanceof EngineVersionedMap<?, ?> versioned) {
            return versioned.version();
        }
        return map == null ? -1 : map.size();
    }

    @Unique
    private int ssoptimizer$currentEmittersVersion() {
        final Map<EngineSlot, ContrailEmitter> map = this.contrailEmitters;
        if (map instanceof EngineVersionedMap<?, ?> versioned) {
            return versioned.version();
        }
        return map == null ? -1 : map.size();
    }

    @Unique
    private boolean ssoptimizer$isStatesCacheValid() {
        return this.engineStates == this.ssoptimizer$cachedStatesMap
                && this.ssoptimizer$currentStatesVersion() == this.ssoptimizer$cachedStatesVersion;
    }

    @Override
    public EngineState ssoptimizer$getStateFast(final EngineSlot slot) {
        if (slot == null) {
            return this.getState(null);
        }
        if (this.ssoptimizer$isStatesCacheValid()) {
            if (slot == this.ssoptimizer$lastSlot && this.ssoptimizer$lastState != null) {
                return this.ssoptimizer$lastState;
            }
            final EngineSlot[] slots = this.ssoptimizer$cachedSlots;
            final EngineState[] states = this.ssoptimizer$cachedStates;
            final int count = this.ssoptimizer$cachedCount;
            if (slots != null && states != null && count <= SSOPTIMIZER$LINEAR_SCAN_LIMIT) {
                for (int i = 0; i < count; i++) {
                    if (slots[i] == slot) {
                        final EngineState state = states[i];
                        if (state != null) {
                            this.ssoptimizer$lastSlot = slot;
                            this.ssoptimizer$lastState = state;
                            return state;
                        }
                        break;
                    }
                }
            }
        }
        return this.getState(slot);
    }

    @Override
    public int ssoptimizer$getEngineStatesVersion() {
        final Map<EngineSlot, EngineState> map = this.engineStates;
        if (map instanceof EngineVersionedMap<?, ?> versioned) {
            return (System.identityHashCode(map) << 16) ^ versioned.version();
        }
        return map == null ? -1 : (System.identityHashCode(map) << 16) ^ map.size();
    }

    @Inject(
            method = "getState(Lcom/fs/starfarer/loading/specs/EngineSlot;)Lcom/fs/starfarer/combat/entities/Engine$EngineState;",
            at = @At("HEAD"),
            cancellable = true
    )
    private void ssoptimizer$fastGetState(final EngineSlot slot, final CallbackInfoReturnable<EngineState> cir) {
        if (slot == null || !this.ssoptimizer$isStatesCacheValid()) {
            return;
        }
        if (slot == this.ssoptimizer$lastSlot && this.ssoptimizer$lastState != null) {
            cir.setReturnValue(this.ssoptimizer$lastState);
            return;
        }
        final EngineSlot[] slots = this.ssoptimizer$cachedSlots;
        final EngineState[] states = this.ssoptimizer$cachedStates;
        final int count = this.ssoptimizer$cachedCount;
        if (slots != null && states != null && count <= SSOPTIMIZER$LINEAR_SCAN_LIMIT) {
            for (int i = 0; i < count; i++) {
                if (slots[i] == slot) {
                    final EngineState state = states[i];
                    if (state != null) {
                        this.ssoptimizer$lastSlot = slot;
                        this.ssoptimizer$lastState = state;
                        cir.setReturnValue(state);
                    }
                    return;
                }
            }
        }
    }

    @Inject(
            method = "getState(Lcom/fs/starfarer/loading/specs/EngineSlot;)Lcom/fs/starfarer/combat/entities/Engine$EngineState;",
            at = @At("RETURN")
    )
    private void ssoptimizer$recordGetState(final EngineSlot slot, final CallbackInfoReturnable<EngineState> cir) {
        final EngineState state = cir.getReturnValue();
        if (slot == null || state == null) {
            return;
        }
        final int curVersion = this.ssoptimizer$currentStatesVersion();
        final boolean wasValid = this.engineStates == this.ssoptimizer$cachedStatesMap
                && curVersion == this.ssoptimizer$cachedStatesVersion;
        this.ssoptimizer$lastSlot = slot;
        this.ssoptimizer$lastState = state;
        if (wasValid) {
            final EngineSlot[] slots = this.ssoptimizer$cachedSlots;
            final EngineState[] states = this.ssoptimizer$cachedStates;
            final int count = this.ssoptimizer$cachedCount;
            if (slots != null && states != null) {
                for (int i = 0; i < count; i++) {
                    if (slots[i] == slot) {
                        states[i] = state;
                        break;
                    }
                }
            }
        } else {
            // 若外部修改过 Map，不标记数组缓存有效，留给下一次 advance 按新版本重建数组。
            this.ssoptimizer$cachedStatesMap = this.engineStates;
            this.ssoptimizer$cachedStatesVersion = curVersion;
            this.ssoptimizer$cachedCount = 0;
        }
    }

    @Inject(method = "init()V", at = @At("RETURN"))
    private void ssoptimizer$invalidateEmittersAfterInit(final CallbackInfo ci) {
        if (this.engineStates != null && !(this.engineStates instanceof EngineVersionedMap<?, ?>)) {
            this.engineStates = new EngineVersionedMap<>(this.engineStates);
        }
        if (this.contrailEmitters != null && !(this.contrailEmitters instanceof EngineVersionedMap<?, ?>)) {
            this.contrailEmitters = new EngineVersionedMap<>(this.contrailEmitters);
        }
        this.ssoptimizer$cachedStatesVersion = -1;
        this.ssoptimizer$cachedEmittersVersion = -1;
    }

    @Inject(method = "cleanup()V", at = @At("RETURN"))
    private void ssoptimizer$invalidateEmittersAfterCleanup(final CallbackInfo ci) {
        this.ssoptimizer$cachedStatesVersion = -1;
        this.ssoptimizer$cachedEmittersVersion = -1;
    }

    @Inject(method = "updateContrailColors()V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$skipEmptyContrailColorUpdate(final CallbackInfo ci) {
        if (this.contrailEmitters.isEmpty()) {
            ci.cancel();
        }
    }

    @Inject(method = "advance(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastAdvance(final float amount, final CallbackInfo ci) {
        final List<EngineSlot> locations = this.owner.getEngineLocations();
        if (!(locations instanceof RandomAccess)) {
            return;
        }

        if (this.owner.isDoNotFlareEnginesWhenStrafingOrDecelerating()) {
            this.decelGlowActive = false;
        }
        this.colorShifter.advance(amount);
        this.contrailColorShifter.advance(amount);

        final int size = locations.size();
        EngineSlot[] slots = this.ssoptimizer$cachedSlots;
        EngineState[] states = this.ssoptimizer$cachedStates;
        boolean needsRebuild = slots == null || states == null
                || this.ssoptimizer$cachedCount != size
                || !this.ssoptimizer$isStatesCacheValid();
        if (!needsRebuild) {
            for (int i = 0; i < size; i++) {
                if (locations.get(i) != slots[i]) {
                    needsRebuild = true;
                    break;
                }
            }
        }
        if (needsRebuild) {
            this.ssoptimizer$rebuildSlotCache(locations, size);
            slots = this.ssoptimizer$cachedSlots;
            states = this.ssoptimizer$cachedStates;
        }

        if (this.contrailColorShifter.isShifted() && !this.contrailEmitters.isEmpty() && size > 0) {
            final ContrailEmitter[] emitters = this.ssoptimizer$ensureEmitterCache(slots, size);
            for (int i = 0; i < size; i++) {
                final ContrailEmitter emitter = emitters[i];
                if (emitter != null) {
                    final Color baseColor = slots[i].getContrailColor();
                    final Color blended = RenderStateUtils.blendColors(
                            baseColor,
                            this.contrailColorShifter.getCurrForBase(baseColor),
                            this.colorShiftFraction
                    );
                    emitter.setColor(blended);
                }
            }
        }

        this.lengthShifter.advance(amount);
        this.widthShifter.advance(amount);
        this.glowShifter.advance(amount);
        this.primaryFader.advance(amount);
        this.secondaryFader.advance(amount);
        this.accelTimer += amount;
        this.decelTimer += amount;

        boolean firstActiveSlot = true;
        boolean contrailReady = false;
        ContrailEngine contrailEngine = null;
        Vector2f ownerLoc = null;
        float ownerFacing = 0.0f;
        float cosFacing = 0.0f;
        float sinFacing = 0.0f;
        float ownerAngVel = 0.0f;
        float baseSpeed = 0.0f;
        Vector2f scratchPos = null;
        boolean hasDir = false;
        float lastMidAngle = 0.0f;
        float lastDirX = 0.0f;
        float lastDirY = 0.0f;

        final boolean emit = this.emitContrails;
        final boolean decelGlow = this.decelGlowActive;
        final boolean decayingFlame = !emit && this.accelTimer > 0.05f;

        for (int i = 0; i < size; i++) {
            final EngineSlot slot = locations.get(i);
            EngineState state;
            if (slot == slots[i]) {
                state = states[i];
            } else {
                this.ssoptimizer$rebuildSlotCache(locations, size);
                slots = this.ssoptimizer$cachedSlots;
                states = this.ssoptimizer$cachedStates;
                state = states[i];
            }

            if (state.active) {
                final float delta = (1.0f / slot.getAccelTimeToMaxGlow()) * amount;
                state.flameLevel -= delta;
                if (state.flameLevel < 0.0f) {
                    state.flameLevel = 0.0f;
                }
                continue;
            }

            if (state.flameLevel < 0.4f) {
                final float delta = (1.0f / slot.getAccelTimeToMaxGlow()) * amount;
                state.flameLevel += delta;
                if (state.flameLevel > 0.4f) {
                    state.flameLevel = 0.4f;
                }
                continue;
            }

            state.texU -= amount;
            while (state.texU < 0.0f) {
                state.texU += 1.0f;
            }

            this.pulseTimer += amount;
            state.coreRotation = (float) Math.sin(this.pulseTimer * 4.0f) * 0.5f;

            if (decayingFlame) {
                if (state.flameLevel != 0.4f) {
                    final float delta = (1.0f / slot.getAccelTimeToMaxGlow()) * amount
                            * Math.signum(0.4f - state.flameLevel);
                    state.flameLevel += delta;
                }
                this.boostedFlameMode = false;
            } else {
                if (state.flameLevel < 1.0f) {
                    final float delta = (1.0f / slot.getAccelTimeToMaxGlow()) * amount;
                    state.flameLevel += delta;
                    if (state.flameLevel > 1.0f) {
                        state.flameLevel = 1.0f;
                    }
                } else if (state.flameLevel > 1.0f) {
                    state.flameLevel = 1.0f;
                }
                this.boostedFlameMode = true;
            }

            if (decelGlow && state.flameLevel <= 0.4f) {
                state.flameLevel += 0.01f;
            }

            if (firstActiveSlot) {
                firstActiveSlot = false;
                if (state.spread <= 0.0f) {
                    this.engineLevel = state.flameLevel;
                    this.engineLevelFromGlow = true;
                } else {
                    final float maxSpread = slot.getMaxSpread();
                    this.engineLevel = maxSpread > 0.0f ? (state.spread / maxSpread) : 1.0f;
                    this.engineLevelFromGlow = false;
                }
            }

            if (!decelGlow) {
                if (state.spread > 0.0f) {
                    final float spreadDelta = amount * slot.getMaxSpread() * 3.0f;
                    state.spread -= spreadDelta;
                    if (state.spread < 0.0f) {
                        state.spread = 0.0f;
                    }
                }
                this.spreadIncreasing = false;
            } else {
                final float maxSpread = slot.getMaxSpread();
                if (state.spread < maxSpread) {
                    final float spreadDelta = amount * maxSpread * 3.0f;
                    state.spread += spreadDelta;
                    if (state.spread > maxSpread) {
                        state.spread = maxSpread;
                    }
                } else if (state.spread > maxSpread) {
                    state.spread = maxSpread;
                }
                this.spreadIncreasing = true;
            }

            if (emit && slot.getContrailMode() == EngineSlot.ContrailMode.QUAD_STRIP) {
                if (!contrailReady) {
                    contrailReady = true;
                    contrailEngine = CombatEngine.getInstance().getContrailEngine();
                    ownerLoc = this.owner.getLocation();
                    ownerFacing = this.owner.getFacing();
                    final double facingRad = Math.toRadians(ownerFacing);
                    cosFacing = (float) Math.cos(facingRad);
                    sinFacing = (float) Math.sin(facingRad);
                    ownerAngVel = this.owner.getAngularVelocity();
                    baseSpeed = (this.owner instanceof Missile)
                            ? this.engineController.getEffectiveMaxSpeed()
                            : this.engineController.getMaxSpeedWithoutBoost();
                    scratchPos = this.ssoptimizer$scratchPos;
                    if (scratchPos == null) {
                        scratchPos = new Vector2f();
                        this.ssoptimizer$scratchPos = scratchPos;
                    }
                }

                final float midAngle = slot.computeMidArcAngle(ownerFacing);
                if (!hasDir || midAngle != lastMidAngle) {
                    final float rad = midAngle * Utils.degreesToRadians;
                    lastDirX = (float) Math.cos(rad);
                    lastDirY = (float) Math.sin(rad);
                    lastMidAngle = midAngle;
                    hasDir = true;
                }

                final Vector2f nodeLoc = slot.getNode().getLocation();
                final float flameFactor = slot.getLength()
                        * Math.min(0.4f, state.flameLevel)
                        * slot.getContrailSpawnDistMult();
                scratchPos.x = ownerLoc.x + (nodeLoc.x * cosFacing - nodeLoc.y * sinFacing) + lastDirX * flameFactor;
                scratchPos.y = ownerLoc.y + (nodeLoc.x * sinFacing + nodeLoc.y * cosFacing) + lastDirY * flameFactor;

                final float velScale = baseSpeed * slot.getContrailSpeedMultMaxSpeed()
                        + Math.abs(ownerAngVel * slot.getContrailSpeedMultAngVel());
                final Vector2f vel = new Vector2f(lastDirX * velScale, lastDirY * velScale);
                contrailEngine.addSegment(slot, scratchPos, vel, state.flameLevel);
            }
        }

        this.emitContrails = false;
        this.decelGlowActive = false;
        ci.cancel();
    }

    @Unique
    private void ssoptimizer$rebuildSlotCache(final List<EngineSlot> locations, final int size) {
        final int prevCount = this.ssoptimizer$cachedCount;
        if (size == 0) {
            ssoptimizer$clearTail(this.ssoptimizer$cachedSlots, 0, prevCount);
            ssoptimizer$clearTail(this.ssoptimizer$cachedStates, 0, prevCount);
            ssoptimizer$clearTail(this.ssoptimizer$cachedEmitters, 0, prevCount);
            this.ssoptimizer$cachedCount = 0;
            this.ssoptimizer$cachedStatesMap = this.engineStates;
            this.ssoptimizer$cachedStatesVersion = this.ssoptimizer$currentStatesVersion();
            this.ssoptimizer$cachedEmittersVersion = -1;
            this.ssoptimizer$lastSlot = null;
            this.ssoptimizer$lastState = null;
            return;
        }
        EngineSlot[] slots = this.ssoptimizer$cachedSlots;
        EngineState[] states = this.ssoptimizer$cachedStates;
        if (slots == null || slots.length < size) {
            slots = new EngineSlot[size];
            states = new EngineState[size];
            this.ssoptimizer$cachedSlots = slots;
            this.ssoptimizer$cachedStates = states;
        } else if (prevCount > size) {
            ssoptimizer$clearTail(slots, size, prevCount);
            ssoptimizer$clearTail(states, size, prevCount);
            ssoptimizer$clearTail(this.ssoptimizer$cachedEmitters, size, prevCount);
        }
        final Engine self = (Engine) (Object) this;
        final Map<EngineSlot, EngineState> stateMap = this.engineStates;
        for (int i = 0; i < size; i++) {
            final EngineSlot slot = locations.get(i);
            slots[i] = slot;
            EngineState state = stateMap.get(slot);
            if (state == null) {
                state = self.new EngineState();
                stateMap.put(slot, state);
            }
            states[i] = state;
        }
        this.ssoptimizer$cachedCount = size;
        this.ssoptimizer$cachedStatesMap = stateMap;
        this.ssoptimizer$cachedStatesVersion = this.ssoptimizer$currentStatesVersion();
        this.ssoptimizer$cachedEmittersVersion = -1;
        this.ssoptimizer$lastSlot = slots[0];
        this.ssoptimizer$lastState = states[0];
    }

    @Unique
    private static void ssoptimizer$clearTail(final Object[] array, final int from, final int to) {
        if (array == null) {
            return;
        }
        final int limit = Math.min(to, array.length);
        for (int i = from; i < limit; i++) {
            array[i] = null;
        }
    }

    @Unique
    private ContrailEmitter[] ssoptimizer$ensureEmitterCache(final EngineSlot[] slots, final int size) {
        final int emitterVersion = this.ssoptimizer$currentEmittersVersion();
        ContrailEmitter[] emitters = this.ssoptimizer$cachedEmitters;
        if (emitters != null && emitters.length >= size
                && this.contrailEmitters == this.ssoptimizer$cachedEmittersMap
                && this.ssoptimizer$cachedEmittersVersion == emitterVersion) {
            return emitters;
        }
        if (emitters == null || emitters.length < size) {
            emitters = new ContrailEmitter[size];
            this.ssoptimizer$cachedEmitters = emitters;
        }
        for (int i = 0; i < size; i++) {
            emitters[i] = this.contrailEmitters.get(slots[i]);
        }
        this.ssoptimizer$cachedEmittersMap = this.contrailEmitters;
        this.ssoptimizer$cachedEmittersVersion = emitterVersion;
        return emitters;
    }
}
