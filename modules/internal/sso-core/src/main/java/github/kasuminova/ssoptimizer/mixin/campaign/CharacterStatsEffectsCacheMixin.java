package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.campaign.CharacterStats;
import github.kasuminova.ssoptimizer.common.campaign.CharacterStatsEffectsCacheBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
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
    private static final CharacterStats.SkillEffectEntry[] EMPTY_ENTRIES = new CharacterStats.SkillEffectEntry[0];

    @Shadow
    private transient List<CharacterStats.SkillLevel> skills;

    @Unique
    private transient int ssoptimizer$cachedSkillsSize = -1;
    @Unique
    private transient long ssoptimizer$cachedSkillsSignature;
    @Unique
    private transient CharacterStats.SkillEffectEntry[] ssoptimizer$allShipsEffects;
    @Unique
    private transient CharacterStats.SkillEffectEntry[] ssoptimizer$allFightersEffects;
    @Unique
    private transient CharacterStats.SkillEffectEntry[] ssoptimizer$shipFightersEffects;
    @Unique
    private transient CharacterStats.SkillEffectEntry[] ssoptimizer$shipEffects;

    @Override
    public void ssoptimizer$invalidateSkillEffectsCache() {
        this.ssoptimizer$cachedSkillsSize = -1;
        this.ssoptimizer$cachedSkillsSignature = 0L;
        this.ssoptimizer$allShipsEffects = null;
        this.ssoptimizer$allFightersEffects = null;
        this.ssoptimizer$shipFightersEffects = null;
        this.ssoptimizer$shipEffects = null;
    }

    @Unique
    private boolean ssoptimizer$isCacheConsistent() {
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
        if (this.ssoptimizer$cachedSkillsSize != currentSize
                || this.ssoptimizer$cachedSkillsSignature != signature) {
            ssoptimizer$invalidateSkillEffectsCache();
            this.ssoptimizer$cachedSkillsSize = currentSize;
            this.ssoptimizer$cachedSkillsSignature = signature;
            return false;
        }
        return true;
    }

    @Unique
    private static CharacterStats.SkillEffectEntry[] ssoptimizer$toArray(
            final List<CharacterStats.SkillEffectEntry> list) {
        if (list == null || list.isEmpty()) {
            return EMPTY_ENTRIES;
        }
        return list.toArray(new CharacterStats.SkillEffectEntry[0]);
    }

    @Unique
    private static List<CharacterStats.SkillEffectEntry> ssoptimizer$materialize(
            final CharacterStats.SkillEffectEntry[] cached) {
        final ArrayList<CharacterStats.SkillEffectEntry> copy = new ArrayList<>(cached.length);
        for (int i = 0; i < cached.length; i++) {
            copy.add(cached[i]);
        }
        return copy;
    }

    @Inject(method = "getAllShipsInFleetEffects()Ljava/util/List;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedAllShipsEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (ssoptimizer$isCacheConsistent() && this.ssoptimizer$allShipsEffects != null) {
            cir.setReturnValue(ssoptimizer$materialize(this.ssoptimizer$allShipsEffects));
        }
    }

    @Inject(method = "getAllShipsInFleetEffects()Ljava/util/List;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeAllShipsEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        // HEAD 缓存命中走早退返回时也会经过 RETURN 注入，已有缓存时跳过写回。
        if (this.ssoptimizer$allShipsEffects == null) {
            this.ssoptimizer$allShipsEffects = ssoptimizer$toArray(cir.getReturnValue());
        }
    }

    @Inject(method = "getAllFightersInFleetEffects()Ljava/util/List;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedAllFightersEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (ssoptimizer$isCacheConsistent() && this.ssoptimizer$allFightersEffects != null) {
            cir.setReturnValue(ssoptimizer$materialize(this.ssoptimizer$allFightersEffects));
        }
    }

    @Inject(method = "getAllFightersInFleetEffects()Ljava/util/List;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeAllFightersEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (this.ssoptimizer$allFightersEffects == null) {
            this.ssoptimizer$allFightersEffects = ssoptimizer$toArray(cir.getReturnValue());
        }
    }

    @Inject(method = "getShipFightersEffects()Ljava/util/List;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedShipFightersEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (ssoptimizer$isCacheConsistent() && this.ssoptimizer$shipFightersEffects != null) {
            cir.setReturnValue(ssoptimizer$materialize(this.ssoptimizer$shipFightersEffects));
        }
    }

    @Inject(method = "getShipFightersEffects()Ljava/util/List;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeShipFightersEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (this.ssoptimizer$shipFightersEffects == null) {
            this.ssoptimizer$shipFightersEffects = ssoptimizer$toArray(cir.getReturnValue());
        }
    }

    @Inject(method = "getShipEffects()Ljava/util/List;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$getCachedShipEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (ssoptimizer$isCacheConsistent() && this.ssoptimizer$shipEffects != null) {
            cir.setReturnValue(ssoptimizer$materialize(this.ssoptimizer$shipEffects));
        }
    }

    @Inject(method = "getShipEffects()Ljava/util/List;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$storeShipEffects(
            final CallbackInfoReturnable<List<CharacterStats.SkillEffectEntry>> cir) {
        if (this.ssoptimizer$shipEffects == null) {
            this.ssoptimizer$shipEffects = ssoptimizer$toArray(cir.getReturnValue());
        }
    }

    @Inject(method = {
            "setSkillLevel(Ljava/lang/String;F)V",
            "setAptitudeLevel(Ljava/lang/String;F)V",
            "increaseSkill(Ljava/lang/String;)V",
            "decreaseSkill(Ljava/lang/String;)V",
            "refreshCharacterStatsEffects(Z)V"
    }, at = @At("HEAD"), remap = false)
    private void ssoptimizer$invalidateOnSkillMutation(final CallbackInfo ci) {
        ssoptimizer$invalidateSkillEffectsCache();
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateSkillEffectsCache();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/CharacterStats;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateOnClone(final CallbackInfoReturnable<CharacterStats> cir) {
        final CharacterStats cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof CharacterStatsEffectsCacheBridge bridge) {
            bridge.ssoptimizer$invalidateSkillEffectsCache();
        }
    }
}
