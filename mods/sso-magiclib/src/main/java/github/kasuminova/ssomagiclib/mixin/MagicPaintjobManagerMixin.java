package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import github.kasuminova.ssomagiclib.pipeline.PaintjobNotificationState;
import github.kasuminova.ssomagiclib.pipeline.PaintjobSpecIndex;
import github.kasuminova.ssomagiclib.pipeline.PaintjobStateAccess;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.magiclib.paintjobs.MagicPaintjobIntel;
import org.magiclib.paintjobs.MagicPaintjobManager;
import org.magiclib.paintjobs.MagicPaintjobSpec;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Mixin(value = MagicPaintjobManager.class, remap = false)
public abstract class MagicPaintjobManagerMixin implements PaintjobStateAccess {
    @Shadow @Final private static Logger logger;
    @Shadow @Final private static Set<String> unlockedPaintjobsInner;
    @Shadow @Final private static List<MagicPaintjobSpec> paintjobsInner;
    @Shadow @Final private static List<String> completedPaintjobIdsThatUserHasBeenNotifiedFor;
    @Shadow private static boolean isEnabled;

    @Shadow
    public static MagicPaintjobIntel getIntel() {
        throw new AssertionError();
    }

    @Unique
    private static PaintjobNotificationState ssoNotificationState;
    @Unique
    private static PaintjobSpecIndex<MagicPaintjobSpec> ssoSpecIndex;

    @Unique
    private static PaintjobNotificationState ssoNotificationState() {
        PaintjobNotificationState state = ssoNotificationState;
        if (state == null) {
            state = new PaintjobNotificationState();
            ssoNotificationState = state;
        }
        return state;
    }

    @Unique
    private static PaintjobSpecIndex<MagicPaintjobSpec> ssoSpecIndex() {
        PaintjobSpecIndex<MagicPaintjobSpec> index = ssoSpecIndex;
        if (index == null) {
            index = new PaintjobSpecIndex<>();
            ssoSpecIndex = index;
        }
        return index;
    }

    @Override
    public boolean ssoIsUnlocked(String paintjobId) {
        return unlockedPaintjobsInner.contains(paintjobId);
    }

    @Inject(method = "onApplicationLoad", at = @At("RETURN"))
    private static void ssoOnApplicationLoad(CallbackInfo ci) {
        ssoSpecIndex().invalidate();
        ssoNotificationState().markDirty();
    }

    @Inject(method = "loadPaintjobs", at = @At("RETURN"))
    private static void ssoOnLoadPaintjobs(CallbackInfoReturnable<?> cir) {
        ssoNotificationState().markDirty();
    }

    @Inject(method = "loadUnlockedPaintjobs", at = @At("RETURN"))
    private static void ssoOnLoadUnlockedPaintjobs(CallbackInfo ci) {
        ssoNotificationState().markDirty();
    }

    @Inject(method = "markAsAlreadyNotifiedPlayerOfNewUnlock", at = @At("RETURN"))
    private void ssoOnMarkAsAlreadyNotified(Set<String> paintjobIds, CallbackInfo ci) {
        ssoNotificationState().markNotifiedDirty();
    }

    @Inject(method = "addPaintJob", at = @At("RETURN"))
    private static void ssoOnAddPaintJob(MagicPaintjobSpec paintjob, CallbackInfo ci) {
        ssoSpecIndex().invalidate();
        ssoNotificationState().markDirty();
    }

    @Inject(method = "unlockPaintjob", at = @At("RETURN"))
    private static void ssoOnUnlockPaintjob(String id, CallbackInfo ci) {
        ssoNotificationState().markDirty();
    }

    @Inject(method = "lockPaintjob", at = @At("RETURN"))
    private static void ssoOnLockPaintjob(String id, CallbackInfo ci) {
        ssoNotificationState().markDirty();
    }

    @Inject(method = "setEnabled", at = @At("RETURN"))
    private static void ssoOnSetEnabled(boolean enabled, CallbackInfo ci) {
        ssoNotificationState().markDirty();
    }

    @Inject(method = "getUnlockedPaintjobs", at = @At("HEAD"), cancellable = true)
    private static void ssoOnGetUnlockedPaintjobs(CallbackInfoReturnable<List<MagicPaintjobSpec>> cir) {
        cir.setReturnValue(ssoSpecIndex().resolveAll(
                unlockedPaintjobsInner, paintjobsInner, MagicPaintjobSpec::getId));
    }

    @Inject(method = "getPaintjob", at = @At("HEAD"), cancellable = true)
    private static void ssoOnGetPaintjob(String paintjobId, CallbackInfoReturnable<MagicPaintjobSpec> cir) {
        if (paintjobId == null) {
            return;
        }
        cir.setReturnValue(ssoSpecIndex().findById(paintjobId, paintjobsInner, MagicPaintjobSpec::getId));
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

        PaintjobNotificationState state = ssoNotificationState();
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
