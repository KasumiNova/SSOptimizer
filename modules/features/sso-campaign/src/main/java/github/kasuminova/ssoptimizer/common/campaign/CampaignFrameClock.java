package github.kasuminova.ssoptimizer.common.campaign;

public final class CampaignFrameClock {

    private static long frame = 1L;

    private CampaignFrameClock() {
    }

    public static long currentFrame() {
        return frame;
    }

    public static void advanceFrame() {
        frame++;
    }

    public static void advanceFrameBy(final long delta) {
        if (delta > 0L) {
            frame += delta;
        }
    }

}
