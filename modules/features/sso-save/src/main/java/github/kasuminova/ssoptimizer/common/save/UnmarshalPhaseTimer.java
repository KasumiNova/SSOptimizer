package github.kasuminova.ssoptimizer.common.save;

import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Locale;

public final class UnmarshalPhaseTimer {

    private static final Logger LOGGER = Logger.getLogger(UnmarshalPhaseTimer.class);

    private static volatile long beginNanos      = -1;
    private static volatile long lastUnmarshalMs = -1;

    private static volatile SsoJfrEvents.@Nullable SsoSaveStageEvent activeStageEvent;

    private UnmarshalPhaseTimer() {
    }

    public static void begin() {
        if (beginNanos < 0) {
            beginNanos = System.nanoTime();
            activeStageEvent = GameFrameTelemetry.beginSaveStage("UNMARSHAL_XML", "campaign.xml");
        }
    }

    public static void end() {
        final long begin = beginNanos;
        if (begin < 0) {
            return;
        }
        beginNanos = -1;
        lastUnmarshalMs = (System.nanoTime() - begin) / 1_000_000;
        final SsoJfrEvents.SsoSaveStageEvent stage = activeStageEvent;
        activeStageEvent = null;
        GameFrameTelemetry.endSaveStage(stage, 1);
        LOGGER.debug(String.format(Locale.ROOT, "[SSO-Save] campaign.xml unmarshal: %d ms", lastUnmarshalMs));
    }

    public static long lastUnmarshalMs() {
        return lastUnmarshalMs;
    }

}
