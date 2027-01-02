package github.kasuminova.ssoptimizer.common.frame;

public final class FpsDisplayState {

    private final FrameIdleSampler idleSampler = new FrameIdleSampler();

    private String hudText = FrameIdleSampler.formatHudText(0, 0, 0);

    public boolean recordFrameNow() {
        if (!this.idleSampler.recordFrameNow()) {
            return false;
        }
        this.hudText = FrameIdleSampler.formatHudText(
                this.idleSampler.fps(),
                this.idleSampler.logicIdlePercent(),
                this.idleSampler.renderIdlePercent()
        );
        return true;
    }

    public int fps() {
        return this.idleSampler.fps();
    }

    public int logicIdlePercent() {
        return this.idleSampler.logicIdlePercent();
    }

    public String hudText() {
        return this.hudText;
    }

}
