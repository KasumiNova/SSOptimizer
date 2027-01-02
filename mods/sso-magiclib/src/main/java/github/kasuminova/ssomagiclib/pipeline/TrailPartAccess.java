package github.kasuminova.ssomagiclib.pipeline;

public interface TrailPartAccess {

    void ssoTick(float amount);

    void ssoAppendPart(TrailFrameData data, int outIndex);

}
