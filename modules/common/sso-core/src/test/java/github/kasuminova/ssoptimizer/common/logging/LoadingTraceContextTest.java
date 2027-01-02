package github.kasuminova.ssoptimizer.common.logging;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadingTraceContextTest {

    @BeforeEach
    void setUp() {
        LoadingTraceContext.beginStartupSession();
    }

    @AfterEach
    void tearDown() {
        LoadingTraceContext.endStartupSession();
    }

    @Test
    void mergesAdjacentStreamAndJsonAccessForSamePathAndWrapsRing() {
        try (LoadingTraceContext.TaskScope ignored = LoadingTraceContext.enterTask("factions")) {
            LoadingTraceContext.recordResourceAccess(
                    "STREAM",
                    "data/world/factions/player.faction",
                    List.of("mod:alpha (dir=Alpha)", "core (data)"),
                    false,
                    null
            );
            LoadingTraceContext.recordResourceAccess(
                    "JSON",
                    "data/world/factions/player.faction",
                    List.of("mod:alpha (dir=Alpha)"),
                    true,
                    null
            );

            final LoadingTraceContext.ThreadSnapshot afterMerge = LoadingTraceContext.snapshotCurrentThread();
            assertEquals(1, afterMerge.recentAccesses().size());
            final LoadingTraceContext.ResourceAccess mergedAccess = afterMerge.currentAccess();
            assertNotNull(mergedAccess);
            assertEquals("JSON", mergedAccess.kind());
            assertTrue(mergedAccess.fullOverride());
            assertEquals(List.of("mod:alpha (dir=Alpha)"), mergedAccess.sources());

            for (int i = 0; i < LoadingTraceContext.DEFAULT_RECENT_ACCESS_CAPACITY + 4; i++) {
                LoadingTraceContext.recordResourceAccess(
                        "JSON",
                        "data/test/" + i + ".json",
                        List.of("mod:test_" + i),
                        false,
                        null
                );
            }
            final LoadingTraceContext.ThreadSnapshot wrapped = LoadingTraceContext.snapshotCurrentThread();
            assertEquals(LoadingTraceContext.DEFAULT_RECENT_ACCESS_CAPACITY, wrapped.recentAccesses().size());
            assertEquals("data/test/4.json", wrapped.recentAccesses().get(0).logicalPath());
            final LoadingTraceContext.ResourceAccess wrappedAccess = wrapped.currentAccess();
            assertNotNull(wrappedAccess);
            assertEquals("data/test/19.json", wrappedAccess.logicalPath());
        }
    }

    @Test
    void capturesWorkerResourceAccessAndReplaysIntoConsumerConflictReport() throws InterruptedException {
        try (LoadingTraceContext.TaskScope ignored = LoadingTraceContext.enterTask("factions")) {
            LoadingTraceContext.setCurrentRowSource("core/data/world/factions/factions.csv (row #1)");
            LoadingTraceContext.setCurrentItem("csvRow: data/world/factions/player.faction");
            LoadingTraceContext.recordResourceAccess(
                    "JSON",
                    "data/world/factions/player.faction",
                    List.of("core (data)"),
                    false,
                    null
            );
            assertNull(LoadingTraceContext.recordSpecRegistration("FactionSpec", "player", false));

            final AtomicReference<LoadingTraceContext.CapturedTrace> captured = new AtomicReference<>(LoadingTraceContext.CapturedTrace.EMPTY);
            final Thread worker = new Thread(() -> {
                final LoadingTraceContext.CaptureSession session = LoadingTraceContext.beginCapture();
                try {
                    LoadingTraceContext.setCurrentRowSource("mods/DupMod/data/world/factions/factions.csv (entry #99)");
                    LoadingTraceContext.setCurrentItem("csvRow: data/world/factions/dup_player.faction");
                    LoadingTraceContext.recordResourceAccess(
                            "JSON",
                            "data/world/factions/dup_player.faction",
                            List.of("mod:dup_mod (Dup Mod | dir=DupMod)"),
                            false,
                            null
                    );
                } finally {
                    captured.set(session.finish());
                }
            });
            worker.start();
            worker.join();

            LoadingTraceContext.replayCaptured(captured.get());

            final LoadingTraceContext.SpecConflict conflict = LoadingTraceContext.recordSpecRegistration("FactionSpec", "player", true);
            assertNotNull(conflict);
            final LoadingTraceContext.SpecOrigin existing = conflict.existing();
            assertNotNull(existing);
            assertEquals("core/data/world/factions/factions.csv (row #1)", existing.rowSource());
            assertEquals("mods/DupMod/data/world/factions/factions.csv (entry #99)", conflict.incoming().rowSource());
            final LoadingTraceContext.ResourceAccess incomingAccess = conflict.incoming().access();
            assertNotNull(incomingAccess);
            assertEquals("data/world/factions/dup_player.faction", incomingAccess.logicalPath());

            final String report = LoadingTraceContext.formatDiagnosticReport(
                    "Spec 加载任务 [factions] 失败",
                    new RuntimeException("Spec of class [com.fs.starfarer.loading.O0oO] with id [player] already exists"),
                    LoadingTraceContext.snapshotCurrentThread(),
                    List.of("LoadingUtils: Loading JSON from [mods/DupMod (data/world/factions/dup_player.faction)]")
            );
            assertTrue(report.contains("Spec 重复注册冲突: type=FactionSpec, id=player"));
            assertTrue(report.contains("core/data/world/factions/factions.csv (row #1)"));
            assertTrue(report.contains("mods/DupMod/data/world/factions/factions.csv (entry #99)"));
            assertTrue(report.contains("mod:dup_mod (Dup Mod | dir=DupMod)"));
            assertTrue(report.contains("本线程近期被折叠的加载日志 (1 条):"));
        }
    }

    @Test
    void truncatesLongSourceChainKeepingHeadAndTailAndClearsSpecType() {
        final List<String> sources = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            sources.add("mod:m" + i);
        }
        final String formatted = LoadingTraceContext.formatSourceChain(sources, false, "  ");
        assertTrue(formatted.contains("15 个来源"));
        assertTrue(formatted.contains("[1] mod:m1"));
        assertTrue(formatted.contains("[6] mod:m6"));
        assertTrue(formatted.contains("已省略 5 个中间来源"));
        assertTrue(formatted.contains("[12] mod:m12"));
        assertTrue(formatted.contains("[15] mod:m15"));
        assertTrue(!formatted.contains("[7] mod:m7"));

        LoadingTraceContext.recordSpecRegistration("FactionSpec", "hegemony", false);
        LoadingTraceContext.clearSpecTypeRegistrations("FactionSpec");
        final LoadingTraceContext.SpecConflict afterClear = LoadingTraceContext.recordSpecRegistration("FactionSpec", "hegemony", true);
        assertNotNull(afterClear);
        assertNull(afterClear.existing());
    }

}
