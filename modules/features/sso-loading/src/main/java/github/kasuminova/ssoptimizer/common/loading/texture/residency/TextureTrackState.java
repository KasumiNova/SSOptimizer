package github.kasuminova.ssoptimizer.common.loading.texture.residency;

public final class TextureTrackState {

    public volatile long fastReadyContextGen = Long.MIN_VALUE;
    public String        fastTrackedPath;

}
