package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.campaign.CharacterStats;
import github.kasuminova.ssoptimizer.common.campaign.CharacterStatsEffectsCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.CharacterStatsEffectsState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

@Mixin(targets = GameClassNames.CHARACTER_STATS_DOTTED, remap = false)
public abstract class CharacterStatsEffectsCacheMixin implements CharacterStatsEffectsCacheBridge {

    @Unique
    private static final int SLOT_ALL_SHIPS     = 0;
    @Unique
    private static final int SLOT_ALL_FIGHTERS  = 1;
    @Unique
    private static final int SLOT_SHIP_FIGHTERS = 2;
    @Unique
    private static final int SLOT_SHIP          = 3;

    @Shadow
    private transient @Nullable List<CharacterStats.SkillLevel> skills;

    @Unique
    private transient @Nullable CharacterStatsEffectsState ssoptimizer$effectsState;

    @Unique
    private CharacterStatsEffectsState ssoptimizer$ensureEffectsState() {
        CharacterStatsEffectsState state = this.ssoptimizer$effectsState;
        if (state == null || state.owner != (Object) this) {
            state = new CharacterStatsEffectsState(this);
            this.ssoptimizer$effectsState = state;
        }
        return state;
    }

    @Override
    public void ssoptimizer$invalidateSkillEffectsCache() {
        final CharacterStatsEffectsState state = this.ssoptimizer$effectsState;
        if (state == null || state.owner != (Object) this) {
            this.ssoptimizer$effectsState = null;
            return;
        }
        state.cachedSkillsSize = -1;
        state.cachedSkillsSignature = 0L;
        final CharacterStats.SkillEffectEntry @Nullable [] @Nullable [] caches = state.effectCaches;
        if (caches != null) {
            for (int i = 0; i < caches.length; i++) {
                caches[i] = null;
            }
        }
    }

    @Unique
    private boolean ssoptimizer$isCacheConsistent(final CharacterStatsEffectsState state) {
        final List<CharacterStats.SkillLevel> list = this.skills;
        final int currentSize = list == null ? 0 : list.size();
        long signature = 0x9E3779B97F4A7C15L;
        if (list != null) {
            for (int i = 0; i < currentSize; i++) {
                final CharacterStats.SkillLevel skillLevel = list.get(i);
                signature = signature * 31L + System.identityHashCode(skillLevel);
                if (skillLevel != null) {
                    signature = signature * 31L + Float.floatToRawIntBits(skillLevel.getLevel());
                }
            }
        }
        if (state.cachedSkillsSize != currentSize
                || state.cachedSkillsSignature != signature) {
            ssoptimizer$invalidateSkillEffectsCache();
            state.cachedSkillsSize = currentSize;
            state.cachedSkillsSignature = signature;
            return false;
        }
        return true;
    }

    @Unique
    private void ssoptimizer$tryServeCached(final int slot,
                                            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        final CharacterStatsEffectsState state = ssoptimizer$ensureEffectsState();
        final CharacterStats.SkillEffectEntry @Nullable [] @Nullable [] caches = state.effectCaches;
        if (!ssoptimizer$isCacheConsistent(state) || caches == null) {
            return;
        }
        final CharacterStats.SkillEffectEntry[] cached = caches[slot];
        if (cached == null) {
            return;
        }
        final ArrayList<CharacterStats.SkillEffectEntry> copy = new ArrayList<>(cached.length);
        for (int i = 0; i < cached.length; i++) {
            copy.add(cached[i]);
        }
        cir.setReturnValue(copy);
    }

    @Unique
    private void ssoptimizer$storeCached(final int slot,
                                         final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        final CharacterStatsEffectsState state = ssoptimizer$ensureEffectsState();
        CharacterStats.SkillEffectEntry @Nullable [] @Nullable [] caches = state.effectCaches;
        if (caches == null) {
            caches = new CharacterStats.SkillEffectEntry[4][];
            state.effectCaches = caches;
        }
        // HEAD 缓存命中早退返回时也会触发 RETURN，已有缓存时跳过写回。
        if (caches[slot] == null) {
            final List<CharacterStats.SkillEffectEntry> list = cir.getReturnValue();
            caches[slot] = (list == null || list.isEmpty())
                    ? CharacterStatsEffectsState.EMPTY_ENTRIES
                    : list.toArray(new CharacterStats.SkillEffectEntry[0]);
        }
    }

    @Inject(method = "getAllShipsInFleetEffects()Ljava/util/List;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedAllShipsEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$tryServeCached(SLOT_ALL_SHIPS, cir);
    }

    @Inject(method = "getAllShipsInFleetEffects()Ljava/util/List;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeAllShipsEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$storeCached(SLOT_ALL_SHIPS, cir);
    }

    @Inject(method = "getAllFightersInFleetEffects()Ljava/util/List;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedAllFightersEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$tryServeCached(SLOT_ALL_FIGHTERS, cir);
    }

    @Inject(method = "getAllFightersInFleetEffects()Ljava/util/List;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeAllFightersEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$storeCached(SLOT_ALL_FIGHTERS, cir);
    }

    @Inject(method = "getShipFightersEffects()Ljava/util/List;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedShipFightersEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$tryServeCached(SLOT_SHIP_FIGHTERS, cir);
    }

    @Inject(method = "getShipFightersEffects()Ljava/util/List;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeShipFightersEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$storeCached(SLOT_SHIP_FIGHTERS, cir);
    }

    @Inject(method = "getShipEffects()Ljava/util/List;", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedShipEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$tryServeCached(SLOT_SHIP, cir);
    }

    @Inject(method = "getShipEffects()Ljava/util/List;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeShipEffects(final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        ssoptimizer$storeCached(SLOT_SHIP, cir);
    }

    @Inject(
            method = {
                    "setSkillLevel(Ljava/lang/String;F)V",
                    "setAptitudeLevel(Ljava/lang/String;F)V",
                    "increaseSkill(Ljava/lang/String;)V",
                    "decreaseSkill(Ljava/lang/String;)V",
                    "refreshCharacterStatsEffects(Z)V"
            },
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$invalidateOnSkillMutation(final CallbackInfo ci) {
        ssoptimizer$invalidateSkillEffectsCache();
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateSkillEffectsCache();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/CharacterStats;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateOnClone(final CallbackInfoReturnable<CharacterStats> cir) {
        final CharacterStats cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof CharacterStatsEffectsCacheBridge bridge) {
            bridge.ssoptimizer$invalidateSkillEffectsCache();
        }
    }

}
