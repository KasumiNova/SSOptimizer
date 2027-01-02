package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import org.jspecify.annotations.Nullable;

public interface TextureFastState {

    long ssoptimizer$getFastReadyContextGen();

    void ssoptimizer$setFastReadyContextGen(long generation);

    @Nullable
    String ssoptimizer$getFastTrackedPath();

    void ssoptimizer$setFastTrackedPath(@Nullable String path);

}
