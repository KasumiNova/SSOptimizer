package github.kasuminova.sectorbench.config;

public final class BenchmarkConfig {

    public static final int DEFAULT_STANDARD_BATTLE_SIZE    = 1000;
    public static final int DEFAULT_STANDARD_WARMUP_SECONDS = 30;
    public static final int DEFAULT_STANDARD_SAMPLE_SECONDS = 270;

    public static final int DEFAULT_STEP_INITIAL_DP       = 400;
    public static final int DEFAULT_STEP_INCREMENT_DP     = 400;
    public static final int DEFAULT_STEP_MAX_DP           = 1600;
    public static final int DEFAULT_STEP_INTERVAL_SECONDS = 60;
    public static final int DEFAULT_STEP_TOTAL_SECONDS    = 300;
    public static final int DEFAULT_STEP_WARMUP_SECONDS   = 20;

    public static final int DEFAULT_CAPITAL_DP_WEIGHT   = 20;
    public static final int DEFAULT_CRUISER_DP_WEIGHT   = 30;
    public static final int DEFAULT_DESTROYER_DP_WEIGHT = 25;
    public static final int DEFAULT_FRIGATE_DP_WEIGHT   = 25;

    public static final float DEFAULT_CAMERA_VIEWPORT_WIDTH = 9600f;
    public static final float DEFAULT_CAMERA_SCALE          = 1.0f;

    public static final float DEFAULT_MAP_WIDTH  = 10000f;
    public static final float DEFAULT_MAP_HEIGHT = 14000f;

    public static final boolean DEFAULT_INCLUDE_RESTRICTED      = false;
    public static final int     DEFAULT_MAX_MODDED_FLEET_POINTS = 100;

    public static final long  DEFAULT_ROSTER_SEED           = 20260980L;
    public static final float DEFAULT_WRECK_RETENTION_RATIO = 0.5f;

    public static final boolean DEFAULT_EXPORT_REPORT = true;
    public static final String  DEFAULT_REPORT_PREFIX = "sectorbench";

    private final int standardBattleSize;
    private final int standardWarmupSeconds;
    private final int standardSampleSeconds;

    private final int stepInitialDp;
    private final int stepIncrementDp;
    private final int stepMaxDp;
    private final int stepIntervalSeconds;
    private final int stepTotalSeconds;
    private final int stepWarmupSeconds;

    private final int capitalDpWeight;
    private final int cruiserDpWeight;
    private final int destroyerDpWeight;
    private final int frigateDpWeight;

    private final float cameraViewportWidth;
    private final float cameraScale;
    private final float mapWidth;
    private final float mapHeight;

    private final boolean includeRestrictedInModded;
    private final int     maxModdedFleetPoints;
    private final long    rosterSeed;
    private final float   wreckRetentionRatio;
    private final boolean exportReportToCommon;
    private final String  reportFilePrefix;

    private BenchmarkConfig(Builder builder) {
        this.standardBattleSize = clampInt(builder.standardBattleSize, 100, 10000);
        this.standardWarmupSeconds = clampInt(builder.standardWarmupSeconds, 0, 600);
        this.standardSampleSeconds = clampInt(builder.standardSampleSeconds, 10, 3600);

        this.stepInitialDp = clampInt(builder.stepInitialDp, 100, 10000);
        this.stepIncrementDp = clampInt(builder.stepIncrementDp, 50, 5000);
        this.stepMaxDp = Math.max(this.stepInitialDp, clampInt(builder.stepMaxDp, 100, 10000));
        this.stepIntervalSeconds = clampInt(builder.stepIntervalSeconds, 10, 600);
        this.stepTotalSeconds = clampInt(builder.stepTotalSeconds, 30, 3600);
        int maxWarmup = Math.max(0, Math.min(this.stepTotalSeconds - 10, this.stepIntervalSeconds - 5));
        this.stepWarmupSeconds = clampInt(builder.stepWarmupSeconds, 0, maxWarmup);

        int capW = clampInt(builder.capitalDpWeight, 0, 100);
        int cruW = clampInt(builder.cruiserDpWeight, 0, 100);
        int desW = clampInt(builder.destroyerDpWeight, 0, 100);
        int friW = clampInt(builder.frigateDpWeight, 0, 100);
        if (capW + cruW + desW + friW <= 0) {
            capW = DEFAULT_CAPITAL_DP_WEIGHT;
            cruW = DEFAULT_CRUISER_DP_WEIGHT;
            desW = DEFAULT_DESTROYER_DP_WEIGHT;
            friW = DEFAULT_FRIGATE_DP_WEIGHT;
        }
        this.capitalDpWeight = capW;
        this.cruiserDpWeight = cruW;
        this.destroyerDpWeight = desW;
        this.frigateDpWeight = friW;

        this.cameraViewportWidth = clampFloat(builder.cameraViewportWidth, 2500f, 30000f);
        this.cameraScale = clampFloat(builder.cameraScale, 0.35f, 3.0f);
        this.mapWidth = clampFloat(builder.mapWidth, 4000f, 40000f);
        this.mapHeight = clampFloat(builder.mapHeight, 6000f, 40000f);

        this.includeRestrictedInModded = builder.includeRestrictedInModded;
        this.maxModdedFleetPoints = Math.max(0, builder.maxModdedFleetPoints);
        this.rosterSeed = builder.rosterSeed;
        this.wreckRetentionRatio = clampFloat(builder.wreckRetentionRatio, 0f, 2.0f);
        this.exportReportToCommon = builder.exportReportToCommon;
        this.reportFilePrefix = sanitizePrefix(builder.reportFilePrefix);
    }

    public static BenchmarkConfig defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public int standardBattleSize() {
        return standardBattleSize;
    }

    public int standardWarmupSeconds() {
        return standardWarmupSeconds;
    }

    public int standardSampleSeconds() {
        return standardSampleSeconds;
    }

    public int stepInitialDp() {
        return stepInitialDp;
    }

    public int stepIncrementDp() {
        return stepIncrementDp;
    }

    public int stepMaxDp() {
        return stepMaxDp;
    }

    public int stepIntervalSeconds() {
        return stepIntervalSeconds;
    }

    public int stepTotalSeconds() {
        return stepTotalSeconds;
    }

    public int stepWarmupSeconds() {
        return stepWarmupSeconds;
    }

    public int capitalDpWeight() {
        return capitalDpWeight;
    }

    public int cruiserDpWeight() {
        return cruiserDpWeight;
    }

    public int destroyerDpWeight() {
        return destroyerDpWeight;
    }

    public int frigateDpWeight() {
        return frigateDpWeight;
    }

    public int[] hullWeights() {
        return new int[] {capitalDpWeight, cruiserDpWeight, destroyerDpWeight, frigateDpWeight};
    }

    public float cameraViewportWidth() {
        return cameraViewportWidth;
    }

    public float cameraScale() {
        return cameraScale;
    }

    public float effectiveCameraWidth() {
        return cameraViewportWidth * cameraScale;
    }

    public float mapWidth() {
        return mapWidth;
    }

    public float mapHeight() {
        return mapHeight;
    }

    public boolean includeRestrictedInModded() {
        return includeRestrictedInModded;
    }

    public int maxModdedFleetPoints() {
        return maxModdedFleetPoints;
    }

    public long rosterSeed() {
        return rosterSeed;
    }

    public float wreckRetentionRatio() {
        return wreckRetentionRatio;
    }

    public boolean exportReportToCommon() {
        return exportReportToCommon;
    }

    public String reportFilePrefix() {
        return reportFilePrefix;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clampFloat(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String sanitizePrefix(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_REPORT_PREFIX;
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.isEmpty() ? DEFAULT_REPORT_PREFIX : sb.toString();
    }

    public static final class Builder {

        private int standardBattleSize    = DEFAULT_STANDARD_BATTLE_SIZE;
        private int standardWarmupSeconds = DEFAULT_STANDARD_WARMUP_SECONDS;
        private int standardSampleSeconds = DEFAULT_STANDARD_SAMPLE_SECONDS;

        private int stepInitialDp       = DEFAULT_STEP_INITIAL_DP;
        private int stepIncrementDp     = DEFAULT_STEP_INCREMENT_DP;
        private int stepMaxDp           = DEFAULT_STEP_MAX_DP;
        private int stepIntervalSeconds = DEFAULT_STEP_INTERVAL_SECONDS;
        private int stepTotalSeconds    = DEFAULT_STEP_TOTAL_SECONDS;
        private int stepWarmupSeconds   = DEFAULT_STEP_WARMUP_SECONDS;

        private int capitalDpWeight   = DEFAULT_CAPITAL_DP_WEIGHT;
        private int cruiserDpWeight   = DEFAULT_CRUISER_DP_WEIGHT;
        private int destroyerDpWeight = DEFAULT_DESTROYER_DP_WEIGHT;
        private int frigateDpWeight   = DEFAULT_FRIGATE_DP_WEIGHT;

        private float cameraViewportWidth = DEFAULT_CAMERA_VIEWPORT_WIDTH;
        private float cameraScale         = DEFAULT_CAMERA_SCALE;

        private float mapWidth  = DEFAULT_MAP_WIDTH;
        private float mapHeight = DEFAULT_MAP_HEIGHT;

        private boolean includeRestrictedInModded = DEFAULT_INCLUDE_RESTRICTED;
        private int     maxModdedFleetPoints      = DEFAULT_MAX_MODDED_FLEET_POINTS;

        private long  rosterSeed          = DEFAULT_ROSTER_SEED;
        private float wreckRetentionRatio = DEFAULT_WRECK_RETENTION_RATIO;

        private boolean exportReportToCommon = DEFAULT_EXPORT_REPORT;
        private String  reportFilePrefix     = DEFAULT_REPORT_PREFIX;

        private Builder() {
        }

        public Builder standardBattleSize(int value) {
            this.standardBattleSize = value;
            return this;
        }

        public Builder standardWarmupSeconds(int value) {
            this.standardWarmupSeconds = value;
            return this;
        }

        public Builder standardSampleSeconds(int value) {
            this.standardSampleSeconds = value;
            return this;
        }

        public Builder stepInitialDp(int value) {
            this.stepInitialDp = value;
            return this;
        }

        public Builder stepIncrementDp(int value) {
            this.stepIncrementDp = value;
            return this;
        }

        public Builder stepMaxDp(int value) {
            this.stepMaxDp = value;
            return this;
        }

        public Builder stepIntervalSeconds(int value) {
            this.stepIntervalSeconds = value;
            return this;
        }

        public Builder stepTotalSeconds(int value) {
            this.stepTotalSeconds = value;
            return this;
        }

        public Builder stepWarmupSeconds(int value) {
            this.stepWarmupSeconds = value;
            return this;
        }

        public Builder capitalDpWeight(int value) {
            this.capitalDpWeight = value;
            return this;
        }

        public Builder cruiserDpWeight(int value) {
            this.cruiserDpWeight = value;
            return this;
        }

        public Builder destroyerDpWeight(int value) {
            this.destroyerDpWeight = value;
            return this;
        }

        public Builder frigateDpWeight(int value) {
            this.frigateDpWeight = value;
            return this;
        }

        public Builder cameraViewportWidth(float value) {
            this.cameraViewportWidth = value;
            return this;
        }

        public Builder cameraScale(float value) {
            this.cameraScale = value;
            return this;
        }

        public Builder mapWidth(float value) {
            this.mapWidth = value;
            return this;
        }

        public Builder mapHeight(float value) {
            this.mapHeight = value;
            return this;
        }

        public Builder includeRestrictedInModded(boolean value) {
            this.includeRestrictedInModded = value;
            return this;
        }

        public Builder maxModdedFleetPoints(int value) {
            this.maxModdedFleetPoints = value;
            return this;
        }

        public Builder rosterSeed(long value) {
            this.rosterSeed = value;
            return this;
        }

        public Builder wreckRetentionRatio(float value) {
            this.wreckRetentionRatio = value;
            return this;
        }

        public Builder exportReportToCommon(boolean value) {
            this.exportReportToCommon = value;
            return this;
        }

        public Builder reportFilePrefix(String value) {
            this.reportFilePrefix = value;
            return this;
        }

        public BenchmarkConfig build() {
            return new BenchmarkConfig(this);
        }

    }

}
