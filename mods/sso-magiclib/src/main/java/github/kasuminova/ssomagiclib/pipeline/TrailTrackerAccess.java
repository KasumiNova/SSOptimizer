package github.kasuminova.ssomagiclib.pipeline;

public interface TrailTrackerAccess {

    int ssoPartCount();

    void ssoTickTimers(float amount);

    void ssoCollectIfVisible(int mapTextureId,
                             TrailFrameData data,
                             float llx,
                             float lly,
                             float vpMaxX,
                             float vpMaxY,
                             boolean everythingNear);

}
