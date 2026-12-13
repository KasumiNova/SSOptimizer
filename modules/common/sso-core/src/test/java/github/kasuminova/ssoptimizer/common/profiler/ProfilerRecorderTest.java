package github.kasuminova.ssoptimizer.common.profiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfilerRecorderTest {
    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-12T12:34:56Z");

    @TempDir
    Path tempDir;

    @Test
    void autoStartupRecordsUntilTitleScreenAndIgnoresRedundantStartupEnter() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(1_000_000_000L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(true, false, false, ProfileEvent.CPU, 2, ProfileFormat.JFR));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onAppDriverBegin();
        assertEquals(1, backend.starts.size());
        assertEquals("startup_20261212_123456.jfr", backend.starts.getFirst().primaryFile().getFileName().toString());
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_STARTUP, recorder.snapshot().activeSession().origin());

        recorder.onEnterState(GameFlowPhase.STARTUP);
        assertEquals(1, backend.starts.size());
        assertEquals(0, backend.stops.size());

        nanos.addAndGet(5_500_000_000L);
        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);

        assertFalse(recorder.snapshot().isRecording());
        assertEquals(1, backend.stops.size());
        assertEquals(GameFlowPhase.TITLE_SCREEN, recorder.snapshot().currentPhase());
        assertNotNull(recorder.snapshot().lastExport());
        assertTrue(recorder.snapshot().lastExport().isSuccess());
        assertEquals(5_500L, recorder.snapshot().lastExport().durationMillis());
    }

    @Test
    void autoGameplaySegmentsAcrossCampaignCombatAndStopsAtTitleScreen() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(10_000_000_000L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, true, false, ProfileEvent.WALL, 5, ProfileFormat.HTML));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onAppDriverBegin();
        assertEquals(0, backend.starts.size());

        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        assertEquals(0, backend.starts.size());

        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertEquals(1, backend.starts.size());
        assertEquals("campaign_20261212_123456.html", backend.starts.get(0).primaryFile().getFileName().toString());
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_GAMEPLAY, recorder.snapshot().activeSession().origin());

        nanos.addAndGet(3_000_000_000L);
        recorder.onEnterState(GameFlowPhase.COMBAT);
        assertEquals(1, backend.stops.size());
        assertEquals(2, backend.starts.size());
        assertEquals("combat_20261212_123456.html", backend.starts.get(1).primaryFile().getFileName().toString());

        nanos.addAndGet(4_000_000_000L);
        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertEquals(2, backend.stops.size());
        assertEquals(3, backend.starts.size());
        assertEquals("campaign_20261212_123456-2.html", backend.starts.get(2).primaryFile().getFileName().toString());

        nanos.addAndGet(2_000_000_000L);
        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        assertEquals(3, backend.stops.size());
        assertEquals(3, backend.starts.size());
        assertFalse(recorder.snapshot().isRecording());
    }

    @Test
    void manualRecordingSurvivesStateTransitionsAndStopsOnExitIdempotently() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(0L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, true, false, ProfileEvent.ALLOC, 1, ProfileFormat.JFR_COLLAPSED));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        final ProfilerRecorder.ActionResult startResult = recorder.startManual();
        assertTrue(startResult.success());
        assertEquals(1, backend.starts.size());
        assertEquals("manual_title_20261212_123456.jfr", backend.starts.getFirst().primaryFile().getFileName().toString());
        assertEquals("manual_title_20261212_123456.collapsed.txt",
                recorder.snapshot().activeSession().secondaryFile().getFileName().toString());

        assertFalse(recorder.startManual().success());
        assertEquals(1, backend.starts.size());

        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        recorder.onEnterState(GameFlowPhase.COMBAT);
        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        assertEquals(1, backend.starts.size());
        assertEquals(0, backend.stops.size());
        assertEquals(ProfilerRecorder.SessionOrigin.MANUAL, recorder.snapshot().activeSession().origin());

        nanos.addAndGet(1_500_000_000L);
        recorder.onExitGame();
        recorder.onExitGame();

        assertEquals(1, backend.stops.size());
        assertFalse(recorder.snapshot().isRecording());
        assertEquals(GameFlowPhase.EXIT, recorder.snapshot().currentPhase());
        assertEquals(2, recorder.snapshot().lastExport().exportedFiles().size());
    }

    @Test
    void manualStartReplacesAutoSessionAndStopAndExportStopsAnyActiveSession() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(0L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, true, false, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        assertFalse(recorder.stopAndExport().success());

        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_GAMEPLAY, recorder.snapshot().activeSession().origin());

        final ProfilerRecorder.ActionResult manualResult = recorder.startManual();
        assertTrue(manualResult.success());
        assertEquals(1, backend.stops.size());
        assertEquals(2, backend.starts.size());
        assertEquals(ProfilerRecorder.SessionOrigin.MANUAL, recorder.snapshot().activeSession().origin());
        assertEquals("manual_campaign_20261212_123456.jfr", backend.starts.get(1).primaryFile().getFileName().toString());

        final ProfilerRecorder.ActionResult stopResult = recorder.stopAndExport();
        assertTrue(stopResult.success());
        assertEquals(2, backend.stops.size());
        assertEquals(1, stopResult.exportedFiles().size());
        assertFalse(recorder.snapshot().isRecording());

        recorder.onEnterState(GameFlowPhase.COMBAT);
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_GAMEPLAY, recorder.snapshot().activeSession().origin());
        final ProfilerRecorder.ActionResult stopAutoResult = recorder.stopAndExport();
        assertTrue(stopAutoResult.success());
        assertFalse(recorder.snapshot().isRecording());
    }

    @Test
    void configChangedImmediatelyStartsOrStopsAutoGameplayWithoutInterruptingManual() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(0L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, false, false, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        final ProfilerSettings enabled = new ProfilerSettings(false, true, false, ProfileEvent.CPU, 1, ProfileFormat.JFR);
        settings.set(enabled);
        recorder.onConfigChanged(enabled);
        assertFalse(recorder.snapshot().isRecording());

        final ProfilerSettings disabled = new ProfilerSettings(false, false, false, ProfileEvent.CPU, 1, ProfileFormat.JFR);
        settings.set(disabled);
        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertFalse(recorder.snapshot().isRecording());

        settings.set(enabled);
        recorder.onConfigChanged(enabled);
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_GAMEPLAY, recorder.snapshot().activeSession().origin());

        final ProfilerSettings updatedParams = new ProfilerSettings(false, true, false, ProfileEvent.WALL, 4, ProfileFormat.HTML);
        settings.set(updatedParams);
        recorder.onConfigChanged(updatedParams);
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(1, backend.stops.size());
        assertEquals(2, backend.starts.size());
        assertEquals(ProfileEvent.WALL, recorder.snapshot().activeSession().event());
        assertEquals(4, recorder.snapshot().activeSession().intervalMs());
        assertEquals(ProfileFormat.HTML, recorder.snapshot().activeSession().format());

        settings.set(disabled);
        recorder.onConfigChanged(disabled);
        assertFalse(recorder.snapshot().isRecording());
        assertEquals(2, backend.stops.size());

        assertTrue(recorder.startManual().success());
        settings.set(disabled);
        recorder.onConfigChanged(disabled);
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(ProfilerRecorder.SessionOrigin.MANUAL, recorder.snapshot().activeSession().origin());
    }

    @Test
    void sameSecondFileCollisionAvoidsExistingFilesAndAllocatedNames() throws IOException {
        Files.createFile(tempDir.resolve("manual_combat_20261212_123456.jfr"));
        Files.createFile(tempDir.resolve("manual_combat_20261212_123456-2.collapsed.txt"));

        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(0L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, false, false, ProfileEvent.CPU, 1, ProfileFormat.JFR_COLLAPSED));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onEnterState(GameFlowPhase.COMBAT);
        assertTrue(recorder.startManual().success());
        assertEquals("manual_combat_20261212_123456-3.jfr", backend.starts.get(0).primaryFile().getFileName().toString());
        assertEquals("manual_combat_20261212_123456-3.collapsed.txt",
                recorder.snapshot().activeSession().secondaryFile().getFileName().toString());
        assertTrue(recorder.stopAndExport().success());

        assertTrue(recorder.startManual().success());
        assertEquals("manual_combat_20261212_123456-4.jfr", backend.starts.get(1).primaryFile().getFileName().toString());
    }

    @Test
    void backendUnavailableAndExceptionsAreHandledWithoutLeakingOrStuckSession() {
        final RecordingBackend backend = new RecordingBackend();
        backend.availability = ProfilerBackend.Availability.unavailable("Windows 平台不支持");
        final AtomicLong nanos = new AtomicLong(0L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(true, true, false, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onAppDriverBegin();
        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertFalse(recorder.snapshot().available());
        assertEquals("Windows 平台不支持", recorder.snapshot().unavailableReason());
        assertFalse(recorder.snapshot().isRecording());
        assertFalse(recorder.startManual().success());

        backend.availability = ProfilerBackend.Availability.available("4.5");
        backend.startFailure = new IOException("perf_event_paranoid 限制");
        final ProfilerRecorder.ActionResult failedStart = recorder.startManual();
        assertFalse(failedStart.success());
        assertFalse(recorder.snapshot().isRecording());
        assertNotNull(recorder.snapshot().lastExport());
        assertFalse(recorder.snapshot().lastExport().isSuccess());

        backend.startFailure = null;
        assertTrue(recorder.startManual().success());
        backend.stopFailure = new IOException("磁盘已满");
        final ProfilerRecorder.ActionResult failedStop = recorder.stopAndExport();
        assertFalse(failedStop.success());
        assertFalse(recorder.snapshot().isRecording());
        assertEquals("停止并导出性能报告失败: 磁盘已满", recorder.snapshot().lastExport().errorMessage());

        backend.stopFailure = null;
        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertTrue(recorder.snapshot().isRecording());
        final int startsBeforeSwitch = backend.starts.size();
        backend.stopFailure = new IOException("原生停止超时");
        final ProfilerRecorder.ActionResult failedSwitch = recorder.startManual();
        assertFalse(failedSwitch.success());
        assertEquals(startsBeforeSwitch, backend.starts.size());
        assertEquals("停止并导出性能报告失败: 原生停止超时", recorder.snapshot().lastExport().errorMessage());
    }

    @Test
    void asyncProfilerCommandConstructionCoversAllFormatsAndRejectsUnsafePaths() {
        final Path jfr = tempDir.resolve("campaign_20261212_123456.jfr").toAbsolutePath().normalize();
        final Path html = tempDir.resolve("combat_20261212_123456.html").toAbsolutePath().normalize();

        assertEquals(
                "start,event=cpu,interval=1ms,threads,jfr,file=" + jfr,
                AsyncProfilerBackend.buildStartCommand(ProfileEvent.CPU, 1, ProfileFormat.JFR, jfr));
        assertEquals(
                "stop,file=" + jfr,
                AsyncProfilerBackend.buildStopCommand(ProfileFormat.JFR, jfr));

        assertEquals(
                "start,event=alloc,interval=4ms,threads,jfr,file=" + jfr,
                AsyncProfilerBackend.buildStartCommand(ProfileEvent.ALLOC, 4, ProfileFormat.JFR_COLLAPSED, jfr));
        assertEquals(
                "stop,file=" + jfr,
                AsyncProfilerBackend.buildStopCommand(ProfileFormat.JFR_COLLAPSED, jfr));

        assertEquals(
                "start,event=wall,interval=10ms,threads",
                AsyncProfilerBackend.buildStartCommand(ProfileEvent.WALL, 10, ProfileFormat.HTML, html));
        assertEquals(
                "stop,flamegraph,file=" + html,
                AsyncProfilerBackend.buildStopCommand(ProfileFormat.HTML, html));

        final Path commaPath = tempDir.resolve("bad,dir").resolve("sample.jfr");
        final Path commaHtmlPath = tempDir.resolve("bad,dir").resolve("sample.html");
        assertThrows(IllegalArgumentException.class,
                () -> AsyncProfilerBackend.buildStartCommand(ProfileEvent.CPU, 1, ProfileFormat.JFR, commaPath));
        assertThrows(IllegalArgumentException.class,
                () -> AsyncProfilerBackend.buildStartCommand(ProfileEvent.CPU, 1, ProfileFormat.HTML, commaHtmlPath));
        assertThrows(IllegalArgumentException.class,
                () -> AsyncProfilerBackend.buildStopCommand(ProfileFormat.HTML, commaHtmlPath));
        assertThrows(IllegalArgumentException.class,
                () -> AsyncProfilerBackend.buildStartCommand(ProfileEvent.LOCK, 0, ProfileFormat.HTML, html));
    }

    @Test
    void platformTagDetectionMapsSupportedPlatformsAndRejectsOthers() {
        assertEquals("linux-x64", AsyncProfilerLoader.detectPlatformTag("Linux", "amd64"));
        assertEquals("linux-x64", AsyncProfilerLoader.detectPlatformTag("Linux", "x86_64"));
        assertEquals("linux-arm64", AsyncProfilerLoader.detectPlatformTag("Linux", "aarch64"));
        assertEquals("macos", AsyncProfilerLoader.detectPlatformTag("Mac OS X", "aarch64"));
        assertEquals("macos", AsyncProfilerLoader.detectPlatformTag("Mac OS X", "x86_64"));
        assertNull(AsyncProfilerLoader.detectPlatformTag("Windows 11", "amd64"));
        assertNull(AsyncProfilerLoader.detectPlatformTag("Linux", "riscv64"));
    }

    @Test
    void jfrFlameGraphTreeAggregationSortingAndEscapingAreDeterministicAndSafe() {
        final Map<String, Long> rawTotals = new LinkedHashMap<>();
        rawTotals.put("[Main];pkg.A.run;pkg.B.step", 5L);
        rawTotals.put("[Main];pkg.A.run;pkg.C.calc", 10L);
        rawTotals.put("[Render];gl.Draw.<script>\"&", 10L);
        rawTotals.put("[Empty];ignored", 0L);

        final List<JfrCollapsedExporter.StackSample> sorted = JfrCollapsedExporter.sortSamples(rawTotals);
        assertEquals(3, sorted.size());
        assertEquals("[Main];pkg.A.run;pkg.C.calc", sorted.get(0).stack());
        assertEquals("[Render];gl.Draw.<script>\"&", sorted.get(1).stack());
        assertEquals("[Main];pkg.A.run;pkg.B.step", sorted.get(2).stack());

        final JfrFlameGraphHtmlWriter.TreeNode root = JfrFlameGraphHtmlWriter.buildTree(sorted);
        assertEquals(25L, root.value);
        assertEquals(15L, root.children.get("[Main]").value);
        assertEquals(15L, root.children.get("[Main]").children.get("pkg.A.run").value);
        assertEquals(5L, root.children.get("[Main]").children.get("pkg.A.run").children.get("pkg.B.step").value);
        assertEquals(10L, root.children.get("[Main]").children.get("pkg.A.run").children.get("pkg.C.calc").value);
        assertEquals(10L, root.children.get("[Render]").value);

        final String json = JfrFlameGraphHtmlWriter.serializeNodeJson(root);
        assertEquals(
                "{\"n\":\"all\",\"v\":25,\"c\":[{\"n\":\"[Main]\",\"v\":15,\"c\":[{\"n\":\"pkg.A.run\",\"v\":15,\"c\":["
                        + "{\"n\":\"pkg.B.step\",\"v\":5},{\"n\":\"pkg.C.calc\",\"v\":10}]}]},"
                        + "{\"n\":\"[Render]\",\"v\":10,\"c\":[{\"n\":\"gl.Draw.\\u003cscript\\u003e\\\"\\u0026\",\"v\":10}]}]}",
                json);

        assertEquals("{\"n\":\"all\",\"v\":0}",
                JfrFlameGraphHtmlWriter.serializeNodeJson(JfrFlameGraphHtmlWriter.buildTree(List.of())));
        assertEquals("Title &lt;tag&gt; &amp; &quot;q&quot; &#39;s&#39;",
                JfrFlameGraphHtmlWriter.escapeHtml("Title <tag> & \"q\" 's'"));
        assertEquals("a_b_c_", JfrCollapsedExporter.sanitizeFrameToken("a;b\nc\r"));
        assertEquals("300/s", JfrProfilerBackend.allocThrottleRate(1));
        assertEquals("150/s", JfrProfilerBackend.allocThrottleRate(2));
        assertEquals("50/s", JfrProfilerBackend.allocThrottleRate(20));
    }

    @Test
    void autoSaveLoadRecordsStandaloneSaveAndLoadWithoutOverwritingCurrentPhase() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(1_000_000_000L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, false, true, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        recorder.onBeginSaveLoad(GameFlowPhase.LOAD);
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_SAVE_LOAD, recorder.snapshot().activeSession().origin());
        assertEquals(GameFlowPhase.LOAD, recorder.snapshot().activeSession().phase());
        assertEquals(GameFlowPhase.TITLE_SCREEN, recorder.snapshot().currentPhase());
        assertEquals("load_20261212_123456.jfr", backend.starts.get(0).primaryFile().getFileName().toString());

        nanos.addAndGet(2_500_000_000L);
        recorder.onEndSaveLoad(GameFlowPhase.LOAD);
        assertFalse(recorder.snapshot().isRecording());
        assertEquals(1, backend.stops.size());
        assertEquals(2_500L, recorder.snapshot().lastExport().durationMillis());

        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertFalse(recorder.snapshot().isRecording());

        recorder.onBeginSaveLoad(GameFlowPhase.SAVE);
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(GameFlowPhase.SAVE, recorder.snapshot().activeSession().phase());
        assertEquals(GameFlowPhase.CAMPAIGN, recorder.snapshot().currentPhase());
        assertEquals("save_20261212_123456.jfr", backend.starts.get(1).primaryFile().getFileName().toString());

        nanos.addAndGet(1_200_000_000L);
        recorder.onEndSaveLoad(GameFlowPhase.SAVE);
        assertFalse(recorder.snapshot().isRecording());
        assertEquals(2, backend.stops.size());
        assertEquals(1_200L, recorder.snapshot().lastExport().durationMillis());
    }

    @Test
    void autoSaveLoadSegmentsAutoGameplayResumesAfterwardsAndRespectsManualAndNesting() {
        final RecordingBackend backend = new RecordingBackend();
        final AtomicLong nanos = new AtomicLong(0L);
        final AtomicReference<ProfilerSettings> settings = new AtomicReference<>(
                new ProfilerSettings(false, true, true, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        final ProfilerRecorder recorder = newRecorder(backend, nanos, settings);

        recorder.onEnterState(GameFlowPhase.TITLE_SCREEN);
        recorder.onBeginSaveLoad(GameFlowPhase.LOAD);
        assertEquals("load_20261212_123456.jfr", backend.starts.get(0).primaryFile().getFileName().toString());
        recorder.onEndSaveLoad(GameFlowPhase.LOAD);
        assertFalse(recorder.snapshot().isRecording());
        assertEquals(1, backend.stops.size());

        recorder.onEnterState(GameFlowPhase.CAMPAIGN);
        assertEquals("campaign_20261212_123456.jfr", backend.starts.get(1).primaryFile().getFileName().toString());

        recorder.onBeginSaveLoad(GameFlowPhase.SAVE);
        assertEquals(2, backend.stops.size());
        assertEquals("save_20261212_123456.jfr", backend.starts.get(2).primaryFile().getFileName().toString());
        recorder.onBeginSaveLoad(GameFlowPhase.SAVE);
        assertEquals(3, backend.starts.size());
        recorder.onEndSaveLoad(GameFlowPhase.SAVE);
        assertTrue(recorder.snapshot().isRecording());
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_SAVE_LOAD, recorder.snapshot().activeSession().origin());

        recorder.onEndSaveLoad(GameFlowPhase.SAVE);
        assertEquals(3, backend.stops.size());
        assertEquals(4, backend.starts.size());
        assertEquals(ProfilerRecorder.SessionOrigin.AUTO_GAMEPLAY, recorder.snapshot().activeSession().origin());
        assertEquals("campaign_20261212_123456-2.jfr", backend.starts.get(3).primaryFile().getFileName().toString());

        settings.set(new ProfilerSettings(false, true, false, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        recorder.onBeginSaveLoad(GameFlowPhase.LOAD);
        recorder.onEndSaveLoad(GameFlowPhase.LOAD);
        assertEquals(4, backend.starts.size());
        assertEquals(3, backend.stops.size());

        settings.set(new ProfilerSettings(false, true, true, ProfileEvent.CPU, 1, ProfileFormat.JFR));
        assertTrue(recorder.startManual().success());
        assertEquals(5, backend.starts.size());
        assertEquals(4, backend.stops.size());
        recorder.onBeginSaveLoad(GameFlowPhase.SAVE);
        recorder.onEndSaveLoad(GameFlowPhase.SAVE);
        assertEquals(5, backend.starts.size());
        assertEquals(4, backend.stops.size());
        assertEquals(ProfilerRecorder.SessionOrigin.MANUAL, recorder.snapshot().activeSession().origin());

        assertThrows(IllegalArgumentException.class, () -> recorder.onEnterState(GameFlowPhase.SAVE));
        assertThrows(IllegalArgumentException.class, () -> recorder.onEnterState(GameFlowPhase.LOAD));
        assertThrows(IllegalArgumentException.class, () -> recorder.onBeginSaveLoad(GameFlowPhase.CAMPAIGN));
        assertThrows(IllegalArgumentException.class, () -> recorder.onEndSaveLoad(GameFlowPhase.COMBAT));
    }

    private ProfilerRecorder newRecorder(final RecordingBackend backend,
                                         final AtomicLong nanos,
                                         final AtomicReference<ProfilerSettings> settings) {
        return new ProfilerRecorder(
                backend,
                Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC),
                nanos::get,
                () -> tempDir,
                settings::get
        );
    }

    private record StartCall(ProfileEvent event, int intervalMs, ProfileFormat format, Path primaryFile) {
    }

    private record StopCall(ProfileFormat format, Path primaryFile, Path secondaryFile) {
    }

    private static final class RecordingBackend implements ProfilerBackend {
        Availability availability = Availability.available("4.5");
        IOException startFailure;
        IOException stopFailure;
        final List<StartCall> starts = new ArrayList<>();
        final List<StopCall> stops = new ArrayList<>();

        @Override
        public Availability availability() {
            return availability;
        }

        @Override
        public void start(final ProfileEvent event,
                          final int intervalMs,
                          final ProfileFormat format,
                          final Path primaryFile) throws IOException {
            if (startFailure != null) {
                throw startFailure;
            }
            starts.add(new StartCall(event, intervalMs, format, primaryFile));
        }

        @Override
        public List<Path> stop(final ProfileFormat format,
                               final Path primaryFile,
                               final Path secondaryFile) throws IOException {
            if (stopFailure != null) {
                throw stopFailure;
            }
            stops.add(new StopCall(format, primaryFile, secondaryFile));
            if (format == ProfileFormat.JFR_COLLAPSED && secondaryFile != null) {
                return List.of(primaryFile, secondaryFile);
            }
            return List.of(primaryFile);
        }
    }
}
