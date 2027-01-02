package github.kasuminova.ssoptimizer.common.diagnostics;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LogTailReaderTest {

    private static final Path DUMMY_LOG = Path.of("starsector.log");

    @Test
    void parsesCrLfAndLfLinesAndLimitsToTailWindow() {
        final byte[] bytes = "line1\r\nline2\nline3\r\nline4\n".getBytes(StandardCharsets.UTF_8);
        final LogTailReader.TailResult result = LogTailReader.parseTailBytes(DUMMY_LOG, bytes, bytes.length, false, 2);

        assertNull(result.errorMessage());
        assertTrue(result.truncatedByWindow());
        assertEquals(List.of("line3", "line4"), result.lines());
    }

    @Test
    void dropsPartialLeadingLineAndBrokenUtf8LeadBytesWhenStartingMidFile() {
        final byte[] utf8Text = "中文日志第一行\n第二行正常内容\n第三行无响应前记录".getBytes(StandardCharsets.UTF_8);
        final int midOffset = 1;
        final int sliceLen = utf8Text.length - midOffset;
        final byte[] sliced = new byte[sliceLen];
        System.arraycopy(utf8Text, midOffset, sliced, 0, sliceLen);

        final LogTailReader.TailResult result = LogTailReader.parseTailBytes(DUMMY_LOG, sliced, sliced.length, true, 10);

        assertNull(result.errorMessage());
        assertTrue(result.truncatedByWindow());
        assertEquals(List.of("第二行正常内容", "第三行无响应前记录"), result.lines());
    }

    @Test
    void handlesEmptyInputCleanly() {
        final LogTailReader.TailResult result = LogTailReader.parseTailBytes(DUMMY_LOG, new byte[0], 0, false, 80);

        assertNull(result.errorMessage());
        assertFalse(result.truncatedByWindow());
        assertTrue(result.lines().isEmpty());
    }

}
