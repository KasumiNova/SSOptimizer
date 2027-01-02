package github.kasuminova.ssoptimizer.common.loading.texture.residency;

public interface TextureFastState {

    long ssoptimizer$getFastReadyContextGen();

    void ssoptimizer$setFastReadyContextGen(long generation);

    String ssoptimizer$getFastTrackedPath();

    void ssoptimizer$setFastTrackedPath(String path);

}
