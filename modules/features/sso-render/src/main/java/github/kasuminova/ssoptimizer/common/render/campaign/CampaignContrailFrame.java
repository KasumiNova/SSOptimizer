package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.lwjgl.util.vector.Vector2f;

import java.util.Map;

public final class CampaignContrailFrame {
    private static volatile boolean contrailLodEnabled =
            SsoConfig.getBoolean(SsoConfigSchema.RENDER_CONTRAIL_LOD);

    static {
        SsoConfig.addChangeListener(cfg -> contrailLodEnabled = cfg.getBoolean(SsoConfigSchema.RENDER_CONTRAIL_LOD));
    }

    public static final float CONTRAIL_LOD_MARGIN =
            Float.parseFloat(System.getProperty("ssoptimizer.render.contrail.lod.margin", "3000"));

    public static final int CONTRAIL_FAR_ADVANCE_STRIDE = Math.max(
            1, Integer.getInteger("ssoptimizer.render.contrail.lod.far.stride", 4));

    public static final int FLEET_VIEW_FAR_ADVANCE_STRIDE = Math.max(
            1, Integer.getInteger("ssoptimizer.render.fleetview.lod.far.stride", CONTRAIL_FAR_ADVANCE_STRIDE));

    public static final float CONTRAIL_ZOOM_SEG_PX =
            Float.parseFloat(System.getProperty("ssoptimizer.render.contrail.lod.zoom.segpx", "2.5"));

    private CampaignContrailFrame() {
    }

    public static boolean isContrailLodEnabled() {
        return contrailLodEnabled;
    }

    public static float effectiveMinSegLength(final float baseMinSeg, final float viewMult) {
        return effectiveMinSegLength(baseMinSeg, viewMult, CONTRAIL_ZOOM_SEG_PX);
    }

    public static float effectiveMinSegLength(final float baseMinSeg,
                                              final float viewMult,
                                              final float zoomSegPx) {
        if (zoomSegPx <= 0.0f || !(viewMult > 0.0f)) {
            return baseMinSeg;
        }
        final float adaptive = viewMult * zoomSegPx;
        return adaptive > baseMinSeg ? adaptive : baseMinSeg;
    }

    public static boolean isNearViewportForContrails(final Vector2f fleetLocation,
                                                     final ViewportAPI viewport) {
        if (!contrailLodEnabled || fleetLocation == null || viewport == null) {
            return true;
        }
        return viewport.isNearViewport(fleetLocation, CONTRAIL_LOD_MARGIN);
    }

    public static void advanceContrailsIfNeeded(final ContrailEngineV2 contrails,
                                                final float amount) {
        if (!hasActiveContrails(contrails)) {
            return;
        }
        contrails.advance(amount);
    }

    public static void advanceContrailsIfNeeded(final ContrailEngineV2 contrails,
                                                final float amount,
                                                final Vector2f fleetLocation,
                                                final ViewportAPI viewport,
                                                final LodThrottleState throttleState) {
        if (!hasActiveContrails(contrails)) {
            throttleState.reset();
            return;
        }
        if (isNearViewportForContrails(fleetLocation, viewport) || CONTRAIL_FAR_ADVANCE_STRIDE <= 1) {
            final float totalAmount = throttleState.consume(amount);
            contrails.advance(totalAmount);
            return;
        }
        final float dueAmount = throttleState.accumulateAndPoll(amount, CONTRAIL_FAR_ADVANCE_STRIDE);
        if (dueAmount >= 0.0f) {
            contrails.advance(dueAmount);
        }
    }

    public static final class LodThrottleState {
        private float pendingDt;
        private int skippedFrames;

        public boolean hasPending() {
            return skippedFrames > 0 || pendingDt != 0.0f;
        }

        public void reset() {
            pendingDt = 0.0f;
            skippedFrames = 0;
        }

        public float consume(final float amount) {
            final float total = pendingDt + amount;
            pendingDt = 0.0f;
            skippedFrames = 0;
            return total;
        }

        public float accumulateAndPoll(final float amount, final int stride) {
            if (amount < 0.0f) {
                return consume(amount);
            }
            pendingDt += amount;
            skippedFrames++;
            if (skippedFrames >= stride) {
                final float total = pendingDt;
                pendingDt = 0.0f;
                skippedFrames = 0;
                return total;
            }
            return -1.0f;
        }
    }

    public static void renderContrailsIfNeeded(final ContrailEngineV2 contrails,
                                               final float alphaMult,
                                               final Vector2f fleetLocation,
                                               final ViewportAPI viewport) {
        if (!hasActiveContrails(contrails)) {
            return;
        }
        if (!isNearViewportForContrails(fleetLocation, viewport)) {
            return;
        }
        contrails.render(alphaMult);
    }

    public static boolean hasActiveContrails(final ContrailEngineV2 contrails) {
        if (contrails == null) {
            return false;
        }

        final Map<?, ?> activeContrails = contrails.getContrails();
        return activeContrails != null && !activeContrails.isEmpty();
    }
}
