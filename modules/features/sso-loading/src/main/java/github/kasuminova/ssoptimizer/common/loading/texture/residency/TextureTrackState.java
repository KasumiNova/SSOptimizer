package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import org.jspecify.annotations.Nullable;

public final class TextureTrackState {

    public volatile long    fastReadyContextGen = Long.MIN_VALUE;
    public @Nullable String fastTrackedPath;

}
