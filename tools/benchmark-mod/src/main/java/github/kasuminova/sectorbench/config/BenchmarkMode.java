package github.kasuminova.sectorbench.config;

public enum BenchmarkMode {

    VANILLA_STANDARD("sb_vanilla_std", "原版恒定压测", false, false),
    VANILLA_STEP("sb_vanilla_step", "原版阶梯压测", false, true),
    MODDED_STANDARD("sb_modded_std", "模组混战压测", true, false),
    MODDED_STEP("sb_modded_step", "模组混战阶梯", true, true);

    private final String  missionId;
    private final String  displayName;
    private final boolean moddedRoster;
    private final boolean steppedLoad;

    BenchmarkMode(String missionId, String displayName, boolean moddedRoster, boolean steppedLoad) {
        this.missionId = missionId;
        this.displayName = displayName;
        this.moddedRoster = moddedRoster;
        this.steppedLoad = steppedLoad;
    }

    public String missionId() {
        return missionId;
    }

    public String displayName() {
        return displayName;
    }

    public boolean isModdedRoster() {
        return moddedRoster;
    }

    public boolean isSteppedLoad() {
        return steppedLoad;
    }

}
