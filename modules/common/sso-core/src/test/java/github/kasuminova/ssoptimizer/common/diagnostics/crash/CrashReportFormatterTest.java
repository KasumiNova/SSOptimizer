package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CrashReportFormatterTest {

    @Test
    void formatsArchiveFileNameWithReadableTimestampAndScenario() {
        final Instant ts = Instant.parse("2027-01-01T10:05:55Z");
        assertEquals(
                "crash-2027-01-01_18-05-55-campaign-combat.zip",
                CrashReportExporter.formatArchiveFileName(ts, ZoneOffset.ofHours(8), CrashScenario.CAMPAIGN_COMBAT, 1, ".zip")
        );
        assertEquals(
                "crash-2027-01-01_10-05-55-fatal-2.zip",
                CrashReportExporter.formatArchiveFileName(ts, ZoneOffset.UTC, CrashScenario.FATAL_UNRECOVERABLE, 2, ".zip")
        );
    }

    @Test
    void handlesCircularAndDeepCauseChainsWithoutInfiniteRecursion() {
        final RuntimeException a = new RuntimeException("outer error");
        final RuntimeException b = new RuntimeException("inner error", a);
        a.initCause(b);

        final String formatted = CrashReportFormatter.format(new CrashReportFormatter.ReportInput(
                Instant.parse("2027-01-01T10:05:55Z"),
                CrashScenario.CAMPAIGN,
                "com.fs.starfarer.campaign.CampaignState",
                "test summary",
                a,
                1,
                Thread.currentThread(),
                Thread.currentThread(),
                null,
                null,
                null,
                List.of(),
                List.of(),
                "Test CPU"
        ));
        assertTrue(formatted.contains("CIRCULAR REFERENCE"));
        assertTrue(formatted.contains("outer error"));
        assertTrue(formatted.contains("inner error"));
    }

    @Test
    void filtersJdkFramesWhenExtractingSuspectFrames() {
        final RuntimeException ex = new RuntimeException("mod bug");
        ex.setStackTrace(new StackTraceElement[] {
                new StackTraceElement("java.util.Objects", "requireNonNull", "Objects.java", 233),
                new StackTraceElement("org.example.mod.CustomFleetScript", "advance", "CustomFleetScript.java", 88),
                new StackTraceElement("com.fs.starfarer.campaign.CampaignEngine", "advance", "CampaignEngine.java", 120)
        });

        final List<String> clues = CrashReportFormatter.extractSuspectFrames(ex);
        assertFalse(clues.isEmpty());
        assertTrue(clues.get(0).contains("org.example.mod.CustomFleetScript.advance"));
    }

}
