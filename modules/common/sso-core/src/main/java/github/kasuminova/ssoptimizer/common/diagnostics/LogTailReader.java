package github.kasuminova.ssoptimizer.common.diagnostics;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

final class LogTailReader {

    static final int DEFAULT_MAX_LINES = 80;
    static final int DEFAULT_MAX_BYTES = 32 * 1024;

    record TailResult(@Nullable Path sourcePath, List<String> lines, boolean truncatedByWindow, @Nullable String errorMessage) {

        static TailResult error(final @Nullable Path sourcePath, final String message) {
            return new TailResult(sourcePath, List.of(), false, message);
        }

    }

    private LogTailReader() {
    }

    static TailResult readTail(final @Nullable Path logFile, final int maxLines, final int maxBytes) {
        if (logFile == null) {
            return TailResult.error(null, "未配置日志文件路径");
        }
        if (maxLines <= 0 || maxBytes <= 0) {
            return new TailResult(logFile, List.of(), false, null);
        }
        if (!Files.isRegularFile(logFile)) {
            return TailResult.error(logFile, "日志文件不存在: " + logFile);
        }
        try (FileChannel channel = FileChannel.open(logFile, StandardOpenOption.READ)) {
            final long fileSize = channel.size();
            if (fileSize <= 0L) {
                return new TailResult(logFile, List.of(), false, null);
            }
            final long startOffset = Math.max(0L, fileSize - maxBytes);
            final int bytesToRead = (int) (fileSize - startOffset);
            final byte[] raw = new byte[bytesToRead];
            final ByteBuffer buffer = ByteBuffer.wrap(raw);
            long pos = startOffset;
            while (buffer.hasRemaining()) {
                final int read = channel.read(buffer, pos);
                if (read < 0) {
                    break;
                }
                pos += read;
            }
            final int actualLen = buffer.position();
            return parseTailBytes(logFile, raw, actualLen, startOffset > 0L, maxLines);
        } catch (final IOException e) {
            return TailResult.error(logFile, "读取日志尾部失败: " + e.getMessage());
        }
    }

    static TailResult parseTailBytes(final @Nullable Path sourcePath,
                                     final byte[] raw,
                                     final int length,
                                     final boolean startedMidFile,
                                     final int maxLines) {
        if (length <= 0 || maxLines <= 0) {
            return new TailResult(sourcePath, List.of(), startedMidFile, null);
        }
        int contentOffset = 0;
        if (startedMidFile) {
            // 从文件中段开始读取时跳过可能被截断的首行，避免出现半截行或损坏的 UTF-8 前导字节。
            int firstNewline = -1;
            for (int i = 0; i < length; i++) {
                if (raw[i] == '\n') {
                    firstNewline = i;
                    break;
                }
            }
            if (firstNewline >= 0 && firstNewline + 1 < length) {
                contentOffset = firstNewline + 1;
            } else if (firstNewline >= 0) {
                return new TailResult(sourcePath, List.of(), true, null);
            }
        }

        final String decoded = new String(raw, contentOffset, length - contentOffset, StandardCharsets.UTF_8);
        final List<String> allLines = splitLines(decoded);
        if (allLines.size() <= maxLines) {
            return new TailResult(sourcePath, List.copyOf(allLines), startedMidFile, null);
        }
        return new TailResult(
                sourcePath,
                List.copyOf(allLines.subList(allLines.size() - maxLines, allLines.size())),
                true,
                null
        );
    }

    private static List<String> splitLines(final String text) {
        final List<String> lines = new ArrayList<>(64);
        final int len = text.length();
        int lineStart = 0;
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) == '\n') {
                int lineEnd = i;
                if (lineEnd > lineStart && text.charAt(lineEnd - 1) == '\r') {
                    lineEnd--;
                }
                lines.add(text.substring(lineStart, lineEnd));
                lineStart = i + 1;
            }
        }
        if (lineStart < len) {
            int lineEnd = len;
            if (lineEnd > lineStart && text.charAt(lineEnd - 1) == '\r') {
                lineEnd--;
            }
            lines.add(text.substring(lineStart, lineEnd));
        }
        return lines;
    }

}
