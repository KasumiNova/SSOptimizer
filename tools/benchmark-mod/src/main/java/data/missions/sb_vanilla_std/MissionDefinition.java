package data.missions.sb_vanilla_std;

import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.api.mission.MissionDefinitionPlugin;
import github.kasuminova.sectorbench.combat.BenchmarkMissionSetup;
import github.kasuminova.sectorbench.config.BenchmarkMode;

public class MissionDefinition implements MissionDefinitionPlugin {

    @Override
    public void defineMission(MissionDefinitionAPI api) {
        BenchmarkMissionSetup.define(api, BenchmarkMode.VANILLA_STANDARD);
    }

}
