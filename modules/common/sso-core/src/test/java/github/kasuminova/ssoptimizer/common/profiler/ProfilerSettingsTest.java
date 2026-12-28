package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class ProfilerSettingsTest {
    @Test
    void performanceOptionsPreserveOrderAndExcludeFreeTextAndPaths() {
        assertEquals("-Xms1g -Xmx8G -Xss512k -XX:+UseG1GC -XX:-UseNUMA -XX:MaxRAMPercentage=70.5 -XX:MaxGCPauseMillis=40 -Xbatch",
                GameFrameTelemetry.performanceOptions(List.of("-Xms1g", "-Xmx8G", "-Xss512k", "-XX:+UseG1GC",
                        "-Dtoken=12345", "-XX:-UseNUMA", "-XX:MaxRAMPercentage=70.5", "-XX:MaxGCPauseMillis=40",
                        "-XX:ErrorFile=/home/user/error.log", "-Xlog:gc:file=gc.log", "-javaagent:/tmp/test.jar",
                        "-agentpath:/tmp/agent.so", "-Xmx4g -Dsecret=abc", "-XX:OnError=echo secret", "-Xbatch")));
    }

    @Test
    void traceTargetPreservesExactOverloadAndNormalizesOnlyClassName() {
        assertEquals("game.Engine$Inner.update(F)V",
                ProfilerSettings.checkedTraceMethod("game.Engine$Inner.update(F)V"));
        assertEquals("game.Engine$Inner.update([[ILgame/World;)Ljava/lang/Object;",
                ProfilerSettings.checkedTraceMethod("game/Engine$Inner.update([[ILgame/World;)Ljava/lang/Object;"));
    }

    @Test
    void traceTargetRejectsInvalidDescriptorsAndExtraProfilerOptions() {
        for (final String invalid : List.of("", "update(F)V", "game.Engine.update", "game.Engine.*()V",
                "game..Engine.update(F)V", "game.Engine.up/date(F)V", "game.Engine.update(V)V",
                "game.Engine.update(Lgame.World;)V", "game.Engine.update(F)V:1ms",
                "game.Engine.update(F)V,file=out.jfr", "game.Engine.update()V\nstop")) {
            assertThrows(IllegalArgumentException.class, () -> ProfilerSettings.checkedTraceMethod(invalid), invalid);
        }
    }

    @Test
    void jfcRoundTripPreservesAllEventGroupsAndSettings() throws Exception {
        for (final ProfilerPreset preset : ProfilerPreset.values()) {
            final ProfilerSettings settings = ProfilerSettings.fromConfig(SsoConfigData.defaults()
                    .with(SsoConfigSchema.PROFILER_PRESET, preset.configValue()));
            for (final boolean async : List.of(false, true)) {
                try (Recording source = new Recording()) {
                    ProfilerRecorder.configureRecording(source, settings, async);
                    final String xml = AsyncProfilerLoader.toJfc(source.getSettings());
                    final Configuration decoded = Configuration.create(new StringReader(xml));
                    assertEquals(source.getSettings(), decoded.getSettings());
                }
            }
        }
    }
}
