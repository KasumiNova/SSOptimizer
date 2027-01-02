package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import com.fs.starfarer.api.util.IntervalUtil;
import github.kasuminova.ssomagiclib.pipeline.TrailDataAccess;
import github.kasuminova.ssomagiclib.pipeline.TrailPartMath;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.vector.Vector2f;
import org.magiclib.plugins.MagicAutoTrails;
import org.magiclib.plugins.MagicTrailPlugin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Mixin(value = MagicAutoTrails.class, remap = false)
public abstract class MagicAutoTrailsMixin {

    @Shadow
    private static Map<String, List<MagicAutoTrails.trailData>> PROJ_TRAILS;

    @Shadow
    private Map<DamagingProjectileAPI, List<Float>> slowProjTrailIDs;
    @Shadow
    private Map<DamagingProjectileAPI, List<Float>> fastProjTrailIDs;
    @Shadow
    private Map<DamagingProjectileAPI, Vector2f>    fastProjLoc;

    @Shadow
    private IntervalUtil timer;

    @Inject(method = "advance", at = @At("HEAD"), cancellable = true)
    private void ssoOnAdvance(float amount, List<InputEventAPI> events, CallbackInfo ci) {
        CombatEngineAPI engine = Global.getCombatEngine();
        if (engine == null || engine.isPaused()) {
            ci.cancel();
            return;
        }
        Map<String, List<MagicAutoTrails.trailData>> trailMap = PROJ_TRAILS;
        if (trailMap == null || trailMap.isEmpty()) {
            ci.cancel();
            return;
        }

        List<DamagingProjectileAPI> projectiles = engine.getProjectiles();
        int projCount = projectiles.size();
        for (int i = 0; i < projCount; i++) {
            DamagingProjectileAPI proj = projectiles.get(i);
            String specId = proj.getProjectileSpecId();
            if (specId == null) {
                continue;
            }
            List<MagicAutoTrails.trailData> dataList = trailMap.get(specId);
            if (dataList == null || dataList.isEmpty()) {
                continue;
            }

            Vector2f prevLoc = fastProjLoc.get(proj);
            if (prevLoc != null) {
                Vector2f curLoc = proj.getLocation();
                float dx = curLoc.x - prevLoc.x;
                float dy = curLoc.y - prevLoc.y;
                float minLen = ((TrailDataAccess) (Object) dataList.get(0)).ssoGetMinLength();
                if (minLen >= 0.0f && (dx * dx + dy * dy) <= (minLen * minLen)) {
                    continue;
                }
                prevLoc.set(curLoc.x, curLoc.y);
                List<Float> fastIds = fastProjTrailIDs.get(proj);
                if (fastIds != null) {
                    ssoCreateTrailSegment(proj, dataList, fastIds, proj.getVelocity());
                }
                continue;
            }

            // 保持与原版一致：仅在未进入 fastProjLoc 时推进 timer，不改变慢速弹丸拖尾采样频率。
            timer.advance(amount);

            List<Float> slowIds = slowProjTrailIDs.get(proj);
            if (slowIds != null) {
                if (timer.intervalElapsed()) {
                    ssoCreateTrailSegment(proj, dataList, slowIds, proj.getVelocity());
                }
                continue;
            }

            int trailCount = dataList.size();
            List<Float> newIds = new ArrayList<>(trailCount);
            float firstMinLen = ((TrailDataAccess) (Object) dataList.get(0)).ssoGetMinLength();
            if (firstMinLen < 0.0f) {
                slowProjTrailIDs.put(proj, newIds);
            } else {
                fastProjTrailIDs.put(proj, newIds);
                fastProjLoc.put(proj, new Vector2f(proj.getLocation()));
            }
            for (int t = 0; t < trailCount; t++) {
                newIds.add(MagicTrailPlugin.getUniqueID());
            }

            Vector2f velocity = proj.getVelocity();
            if (velocity.lengthSquared() < 0.01f) {
                ShipAPI source = proj.getSource();
                if (source != null) {
                    velocity = source.getVelocity();
                }
            }
            ssoCreateTrailSegment(proj, dataList, newIds, velocity);
        }

        ci.cancel();
    }

    @Unique
    private static void ssoCreateTrailSegment(DamagingProjectileAPI proj,
                                              List<MagicAutoTrails.trailData> dataList,
                                              List<Float> ids,
                                              Vector2f vel) {
        SettingsAPI settings = Global.getSettings();
        int count = ids.size();
        float vx = vel.x;
        float vy = vel.y;
        float velLenSq = vx * vx + vy * vy;
        boolean velFastEnough = velLenSq > 0.01f;
        boolean notBallisticBeam = proj.getSpawnType() != ProjectileSpawnType.BALLISTIC_AS_BEAM;
        float velFacing = Float.NaN;

        for (int i = 0; i < count; i++) {
            TrailDataAccess data = (TrailDataAccess) (Object) dataList.get(i);
            SpriteAPI sprite = settings.getSprite("fx", data.ssoGetSprite());

            if (data.ssoIsAngleAdjustment() && velFastEnough && notBallisticBeam) {
                if (Float.isNaN(velFacing)) {
                    velFacing = ssoVectorFacingDeg(vx, vy);
                }
                proj.setFacing(velFacing);
            }

            float facing = proj.getFacing();
            double facingRad = facing * (Math.PI / 180.0);
            float cosF = (float) Math.cos(facingRad);
            float sinF = (float) Math.sin(facingRad);

            Vector2f baseLoc = proj.getLocation();
            float distance = data.ssoGetDistance();
            Vector2f spawnLoc = distance != 0.0f
                    ? new Vector2f(baseLoc.x + distance * cosF, baseLoc.y + distance * sinF)
                    : baseLoc;

            float lateralSpeed = -vx * sinF + vy * cosF;
            float drift = data.ssoGetDrift();
            float driftX = -lateralSpeed * sinF * drift;
            float driftY = lateralSpeed * cosF * drift;

            float dispersion = data.ssoGetDispersion();
            if (dispersion > 0.0f) {
                double angle = TrailPartMath.nextUnitDouble() * (Math.PI * 2.0);
                double u = TrailPartMath.nextUnitDouble() + TrailPartMath.nextUnitDouble();
                double r = (u > 1.0 ? 2.0 - u : u) * dispersion;
                driftX += (float) (r * Math.cos(angle));
                driftY += (float) (r * Math.sin(angle));
            }
            Vector2f offsetVel = new Vector2f(driftX, driftY);

            float rotIn = data.ssoGetRotationIn();
            float rotOut = data.ssoGetRotationOut();
            if (data.ssoIsRandomRotation()) {
                float rotScale = TrailPartMath.nextSignedUnitFloat();
                rotIn *= rotScale;
                rotOut *= rotScale;
            }

            float velIn = data.ssoGetVelocityIn();
            float velOut = data.ssoGetVelocityOut();
            float randVel = data.ssoGetRandomVelocity();
            if (randVel > 0.0f) {
                float velScale = 1.0f + randVel * TrailPartMath.nextSignedUnitFloat();
                velIn *= velScale;
                velOut *= velScale;
            }

            float opacityMult = 1.0f;
            if (data.ssoIsFadeOnFadeOut() && proj.isFading()) {
                opacityMult = Math.max(0.0f, Math.min(1.0f, proj.getDamageAmount() / proj.getBaseDamageAmount()));
            }

            MagicTrailPlugin.addTrailMemberAdvanced(
                    proj,
                    ids.get(i),
                    sprite,
                    spawnLoc,
                    velIn,
                    velOut,
                    facing - 180.0f + data.ssoGetAngle(),
                    rotIn,
                    rotOut,
                    data.ssoGetSizeIn(),
                    data.ssoGetSizeOut(),
                    data.ssoGetColorIn(),
                    data.ssoGetColorOut(),
                    data.ssoGetOpacity() * opacityMult,
                    data.ssoGetFadeIn(),
                    data.ssoGetDuration(),
                    data.ssoGetFadeOut(),
                    GL11.GL_SRC_ALPHA,
                    data.ssoGetBlendOut(),
                    data.ssoGetTextLength(),
                    data.ssoGetTextScroll(),
                    data.ssoGetTextOffset(),
                    offsetVel,
                    null,
                    data.ssoGetLayer(),
                    data.ssoGetFrameOffsetMult());
        }
    }

    @Unique
    private static float ssoVectorFacingDeg(float x, float y) {
        float deg = (float) Math.toDegrees(Math.atan2(y, x));
        if (deg < 0.0f) {
            deg += 360.0f;
        }
        return deg;
    }

}
