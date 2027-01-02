package github.kasuminova.ssoptimizer.util.jvm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class ProcessSchedulingProbeTest {

    @Test
    void parsesSingleAndMultiWordCpusAllowedMaskAndNice() {
        final String status = """
                Name:\tjava
                Cpus_allowed:\t00000fff
                Cpus_allowed_list:\t0-11
                """;
        final String stat = "12345 (java (main)) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 20 -5 1 0 99";
        final ProcessSchedulingInfo info = ProcessSchedulingProbe.parseLinuxStatusAndStat(status, stat);
        assertEquals("0xFFF", info.affinityMask());
        assertEquals(12, info.affinityCores());
        assertEquals("nice=-5", info.processPriority());
        assertEquals("", info.ecoQos());

        final String wideStatus = "Cpus_allowed:\t00000000,0000000f,ffffffff\n";
        final ProcessSchedulingInfo wide = ProcessSchedulingProbe.parseLinuxStatusAndStat(wideStatus, "");
        assertEquals("0xF,FFFFFFFF", wide.affinityMask());
        assertEquals(36, wide.affinityCores());
        assertEquals("", wide.processPriority());

        final ProcessSchedulingInfo zeroMask = ProcessSchedulingProbe.parseLinuxStatusAndStat(
                "Cpus_allowed:\t00000000,00000000\n", "");
        assertEquals("0x0", zeroMask.affinityMask());
        assertEquals(0, zeroMask.affinityCores());
    }

    @Test
    void rejectsMalformedStatusAndStatGracefully() {
        for (final String badMask : new String[] {"not_hex", "fff,", "+fff", "000000001"}) {
            final ProcessSchedulingInfo malformed = ProcessSchedulingProbe.parseLinuxStatusAndStat(
                    "Cpus_allowed:\t" + badMask + "\n",
                    "123 (short) S 1 2 3"
            );
            assertEquals("", malformed.affinityMask(), badMask);
            assertEquals(-1, malformed.affinityCores(), badMask);
            assertEquals("", malformed.processPriority(), badMask);
        }
        assertNull(ProcessSchedulingProbe.parseLinuxNice("no_parens_here"));
    }

}
