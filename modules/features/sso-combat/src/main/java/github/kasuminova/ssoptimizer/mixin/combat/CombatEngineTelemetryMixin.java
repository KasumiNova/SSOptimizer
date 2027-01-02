package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 在 {@code CombatEngine.advanceInner} 权威模拟推进入口累计战斗推进量、暂停与倍率，
 * 并低频采样已有实体容器规模，避免遍历实体增加主线程开销。
 */
@Mixin(targets = GameClassNames.COMBAT_ENGINE_DOTTED, remap = false)
public abstract class CombatEngineTelemetryMixin {

    @Unique
    private static final int SSOPTIMIZER$SCENE_STATS_INTERVAL_FRAMES = 15;

    @Unique
    private int ssoptimizer$sceneStatsCountdown;

    @Inject(method = "advanceInner(FLcom/fs/starfarer/util/InputEventList;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$recordCombatAdvanceTelemetry(final float effectiveAmount,
                                                          final InputEventList events,
                                                          final CallbackInfo ci) {
        if (!GameFrameTelemetry.isFrameTelemetryActive()) {
            return;
        }
        final CombatEngineAPI engine = (CombatEngineAPI) (Object) this;
        final boolean paused = engine.isPaused();
        final float baseMult = engine.getTimeMult() != null ? engine.getTimeMult().getModifiedValue() : 1.0f;
        final float speedMult = StarfarerSettings.getFloat("combatSpeedMult");
        final float timeScale = (Float.isFinite(speedMult) && speedMult > 0.0f) ? (baseMult * speedMult) : baseMult;
        GameFrameTelemetry.recordCombatSimAdvance(effectiveAmount, paused, timeScale);

        if (--ssoptimizer$sceneStatsCountdown <= 0) {
            ssoptimizer$sceneStatsCountdown = SSOPTIMIZER$SCENE_STATS_INTERVAL_FRAMES;
            final List<?> ships = engine.getShips();
            final List<?> projectiles = engine.getProjectiles();
            final List<?> missiles = engine.getMissiles();
            GameFrameTelemetry.recordSceneStats(
                    ships != null ? ships.size() : -1,
                    -1,
                    projectiles != null ? projectiles.size() : -1,
                    missiles != null ? missiles.size() : -1,
                    -1
            );
        }
    }

}
