package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.mission.FleetSide;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.config.BenchmarkConfigLoader;
import github.kasuminova.sectorbench.config.BenchmarkMode;
import org.apache.log4j.Logger;

import java.util.List;
import java.util.Locale;

public final class BenchmarkMissionSetup {

    private static final Logger LOG = Global.getLogger(BenchmarkMissionSetup.class);

    private static final int PREVIEW_SHIP_COUNT = 10;

    private BenchmarkMissionSetup() {
    }

    public static void define(MissionDefinitionAPI api, BenchmarkMode mode) {
        BenchmarkConfig config = BenchmarkConfigLoader.loadFromGame();
        RosterPools pools = mode.isModdedRoster()
                ? ModdedRosterBuilder.build(
                        config.rosterSeed(), config.includeRestrictedInModded(), config.maxModdedFleetPoints())
                : VanillaRoster.pools();

        api.initFleet(FleetSide.PLAYER, "SB-A", FleetGoal.ATTACK, false, 5);
        api.initFleet(FleetSide.ENEMY, "SB-B", FleetGoal.ATTACK, false, 5);
        api.setFleetTagline(FleetSide.PLAYER, mode.isModdedRoster() ? "全模组混战绿方" : "原版标准编队绿方");
        api.setFleetTagline(FleetSide.ENEMY, mode.isModdedRoster() ? "全模组混战红方" : "原版标准编队红方");

        if (mode.isSteppedLoad()) {
            api.addBriefingItem(String.format(Locale.ROOT,
                    "阶梯压力: %d DP 起步，每 %d 秒 +%d DP，上限 %d DP，总计 %d 秒",
                    config.stepInitialDp(), config.stepIntervalSeconds(), config.stepIncrementDp(),
                    config.stepMaxDp(), config.stepTotalSeconds()));
        } else {
            api.addBriefingItem(String.format(Locale.ROOT,
                    "恒定规模: %d DP，预热 %d 秒 + 稳态采样 %d 秒",
                    config.standardBattleSize(), config.standardWarmupSeconds(), config.standardSampleSeconds()));
        }
        api.addBriefingItem(String.format(Locale.ROOT,
                "舰级配额(主/巡/驱/护): %d/%d/%d/%d | 船池: %d 种 | 默认视野宽度: %.0f",
                config.capitalDpWeight(), config.cruiserDpWeight(), config.destroyerDpWeight(), config.frigateDpWeight(),
                pools.totalCount(), config.effectiveCameraWidth()));
        api.addBriefingItem("战斗快捷键: [ / ] 缩放视野 | C 切换锁定/自由镜头 | F9 提前结束并导出报告");

        List<String> preview = pools.samplePreview(PREVIEW_SHIP_COUNT);
        addPreviewFleet(api, FleetSide.PLAYER, preview);
        addPreviewFleet(api, FleetSide.ENEMY, preview);

        float width = config.mapWidth();
        float height = config.mapHeight();
        api.initMap(-width * 0.5f, width * 0.5f, -height * 0.5f, height * 0.5f);

        float minX = -width * 0.5f;
        float minY = -height * 0.5f;
        api.addNebula(minX + width * 0.35f, minY + height * 0.45f, 180f);
        api.addNebula(minX + width * 0.65f, minY + height * 0.45f, 180f);
        api.addNebula(minX + width * 0.65f, minY + height * 0.55f, 180f);
        api.addNebula(minX + width * 0.35f, minY + height * 0.55f, 180f);
        api.addNebula(minX + width * 0.50f, minY + height * 0.50f, 200f);

        api.addAsteroidField(0f, 0f, 45f, Math.min(4500f, height * 0.35f), 40f, 90f, 80);

        api.addObjective(0f, 0f, "comm_relay");
        api.addObjective(-width * 0.16f, -height * 0.08f, "nav_buoy");
        api.addObjective(width * 0.16f, -height * 0.08f, "sensor_array");
        api.addObjective(width * 0.16f, height * 0.08f, "nav_buoy");
        api.addObjective(-width * 0.16f, height * 0.08f, "sensor_array");

        api.addPlugin(new BenchmarkCombatPlugin(mode, config, pools));
    }

    private static void addPreviewFleet(MissionDefinitionAPI api, FleetSide side, List<String> preview) {
        for (String variantId : preview) {
            try {
                api.addToFleet(side, variantId, FleetMemberType.SHIP, false);
            } catch (RuntimeException e) {
                LOG.warn("添加预览舰船失败，已跳过: " + variantId, e);
            }
        }
    }

}
