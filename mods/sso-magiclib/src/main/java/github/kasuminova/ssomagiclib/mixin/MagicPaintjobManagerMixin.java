package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import github.kasuminova.ssomagiclib.pipeline.MagicPaintjobState;
import github.kasuminova.ssomagiclib.pipeline.PaintjobNotificationState;
import github.kasuminova.ssomagiclib.pipeline.PaintjobStateAccess;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.magiclib.paintjobs.MagicPaintjobIntel;
import org.magiclib.paintjobs.MagicPaintjobManager;
import org.magiclib.paintjobs.MagicPaintjobSpec;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Mixin(value = MagicPaintjobManager.class, remap = false)
public abstract class MagicPaintjobManagerMixin implements PaintjobStateAccess {

    @Shadow
    @Final
    private static Logger  logger;
    @Shadow
    private static boolean isEnabled;

    @Shadow
    @Final
    private static List<MagicPaintjobSpec> paintjobsInner;

    @Shadow
    @Final
    private static Set<String>  unlockedPaintjobsInner;
    @Shadow
    @Final
    private static List<String> completedPaintjobIdsThatUserHasBeenNotifiedFor;

    @Shadow
    public static @Nullable MagicPaintjobIntel getIntel() {
        throw new AssertionError();
    }

    @Override
    public boolean ssoIsUnlocked(String paintjobId) {
        return unlockedPaintjobsInner.contains(paintjobId);
    }

    @Inject(method = "onApplicationLoad", at = @At("RETURN"))
    private static void ssoOnApplicationLoad(CallbackInfo ci) {
        MagicPaintjobState.specIndex().invalidate();
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "loadPaintjobs", at = @At("RETURN"))
    private static void ssoOnLoadPaintjobs(CallbackInfoReturnable<?> cir) {
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "loadUnlockedPaintjobs", at = @At("RETURN"))
    private static void ssoOnLoadUnlockedPaintjobs(CallbackInfo ci) {
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "markAsAlreadyNotifiedPlayerOfNewUnlock", at = @At("RETURN"))
    private void ssoOnMarkAsAlreadyNotified(Set<String> paintjobIds, CallbackInfo ci) {
        MagicPaintjobState.notificationState().markNotifiedDirty();
    }

    @Inject(method = "addPaintJob", at = @At("RETURN"))
    private static void ssoOnAddPaintJob(MagicPaintjobSpec paintjob, CallbackInfo ci) {
        MagicPaintjobState.specIndex().invalidate();
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "unlockPaintjob", at = @At("RETURN"))
    private static void ssoOnUnlockPaintjob(String id, CallbackInfo ci) {
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "lockPaintjob", at = @At("RETURN"))
    private static void ssoOnLockPaintjob(String id, CallbackInfo ci) {
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "setEnabled", at = @At("RETURN"))
    private static void ssoOnSetEnabled(boolean enabled, CallbackInfo ci) {
        MagicPaintjobState.notificationState().markDirty();
    }

    @Inject(method = "getUnlockedPaintjobs", at = @At("HEAD"), cancellable = true)
    private static void ssoOnGetUnlockedPaintjobs(CallbackInfoReturnable<List<MagicPaintjobSpec>> cir) {
        cir.setReturnValue(MagicPaintjobState.<MagicPaintjobSpec>specIndex().resolveAll(
                unlockedPaintjobsInner, paintjobsInner, MagicPaintjobSpec::getId));
    }

    @Inject(method = "getPaintjob", at = @At("HEAD"), cancellable = true)
    private static void ssoOnGetPaintjob(@Nullable String paintjobId,
                                         CallbackInfoReturnable<@Nullable MagicPaintjobSpec> cir) {
        if (paintjobId == null) {
            return;
        }
        cir.setReturnValue(MagicPaintjobState.<MagicPaintjobSpec>specIndex().findById(
                paintjobId, paintjobsInner, MagicPaintjobSpec::getId));
    }

    @Inject(method = "advance", at = @At("HEAD"), cancellable = true)
    private static void ssoOnAdvance(float amount, CallbackInfo ci) {
        if (!isEnabled || Global.getCurrentState() != GameState.CAMPAIGN) {
            ci.cancel();
            return;
        }
        SectorAPI sector = Global.getSector();
        if (sector == null) {
            ci.cancel();
            return;
        }
        CampaignUIAPI campaignUI = sector.getCampaignUI();
        if (campaignUI == null || campaignUI.getCurrentInteractionDialog() != null) {
            ci.cancel();
            return;
        }

        PaintjobNotificationState state = MagicPaintjobState.notificationState();
        int unlockedSize = unlockedPaintjobsInner.size();
        int paintjobsSize = paintjobsInner.size();
        int notifiedSize = completedPaintjobIdsThatUserHasBeenNotifiedFor.size();
        if (!state.needsScan(unlockedSize, paintjobsSize, notifiedSize)) {
            ci.cancel();
            return;
        }

        MagicPaintjobIntel intel = getIntel();
        if (intel == null) {
            ci.cancel();
            return;
        }

        long scanStartVersion = state.currentVersion();
        state.ensureNotifiedIndex(completedPaintjobIdsThatUserHasBeenNotifiedFor);
        boolean hadError = false;
        Set<String> failedIdsThisScan = null;

        for (int i = 0; i < paintjobsInner.size(); i++) {
            MagicPaintjobSpec spec = paintjobsInner.get(i);
            if (spec == null || spec.isShiny()) {
                continue;
            }
            String id = spec.getId();
            if (!unlockedPaintjobsInner.contains(id) || state.isNotified(id)) {
                continue;
            }
            if (failedIdsThisScan != null && failedIdsThisScan.contains(id)) {
                continue;
            }
            try {
                intel.setTempPaintjobForIntelNotification(spec);
                intel.sendUpdateIfPlayerHasIntel(null, false, false);
                intel.setTempPaintjobForIntelNotification(null);
                completedPaintjobIdsThatUserHasBeenNotifiedFor.add(id);
                state.recordNotified(id, completedPaintjobIdsThatUserHasBeenNotifiedFor);
            } catch (Exception e) {
                hadError = true;
                if (failedIdsThisScan == null) {
                    failedIdsThisScan = new HashSet<>();
                }
                failedIdsThisScan.add(id);
                if (logger.isEnabledFor(Level.WARN)) {
                    logger.warn("Unable to notify intel of paintjob " + id, e);
                }
            }
        }

        state.markSynced(
                scanStartVersion,
                unlockedPaintjobsInner.size(),
                paintjobsInner.size(),
                completedPaintjobIdsThatUserHasBeenNotifiedFor.size(),
                hadError);
        ci.cancel();
    }

}
