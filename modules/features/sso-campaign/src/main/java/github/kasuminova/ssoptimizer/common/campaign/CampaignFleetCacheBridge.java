package github.kasuminova.ssoptimizer.common.campaign;

public interface CampaignFleetCacheBridge {

    void ssoptimizer$refreshOwnStrength(long frame);

    float ssoptimizer$getCachedOwnStrength();

    float ssoptimizer$getCachedLowCrStrength();

    float ssoptimizer$getCachedOwnFp();

    boolean ssoptimizer$isCachedAllCiv();

    boolean ssoptimizer$isCachedAllNoFighters();

    void ssoptimizer$refreshOtherStrength(long frame);

    float ssoptimizer$getCachedOtherStrength();

    float ssoptimizer$getCachedOtherFp();

    void ssoptimizer$invalidateFleetCaches();

}
