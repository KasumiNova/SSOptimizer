package github.kasuminova.ssoptimizer.util.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.util.Locale;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * 基于同目录临时文件与原子重命名的文件写入工具。
 * 写入失败时自动删除临时文件，确保目标文件不留下半写入状态。
 */
public final class AtomicFileWriter {
    private static final System.Logger LOGGER = System.getLogger(AtomicFileWriter.class.getName());
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final int WINDOWS_MOVE_MAX_ATTEMPTS = 5;
    private static final long WINDOWS_MOVE_INITIAL_BACKOFF_MS = 10L;

    private AtomicFileWriter() {
    }

    /** 面向临时文件路径的写入回调。 */
    @FunctionalInterface
    public interface PathWriter {
        void write(Path tempFile) throws IOException;
    }

    /** 将字节数组原子写入目标文件，不强制刷盘。 */
    public static void write(final Path target, final byte[] bytes) throws IOException {
        write(target, bytes, false);
    }

    /** 将字节数组原子写入目标文件；当 {@code sync} 为 {@code true} 时在替换前强制刷盘。 */
    public static void write(final Path target, final byte[] bytes, final boolean sync) throws IOException {
        Objects.requireNonNull(bytes, "bytes");
        write(target, sync, temp -> {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                final ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                if (sync) {
                    channel.force(true);
                }
            }
        }, false);
    }

    /** 将 UTF-8 字符串原子写入目标文件；当 {@code sync} 为 {@code true} 时在替换前强制刷盘。 */
    public static void write(final Path target, final String text, final boolean sync) throws IOException {
        Objects.requireNonNull(text, "text");
        write(target, text.getBytes(StandardCharsets.UTF_8), sync);
    }

    /** 通过回调向临时文件写入内容后再原子替换目标文件，不强制刷盘。 */
    public static void write(final Path target, final PathWriter writer) throws IOException {
        write(target, false, writer);
    }

    /** 通过回调向临时文件写入内容后再原子替换目标文件；当 {@code sync} 为 {@code true} 时在替换前强制刷盘。 */
    public static void write(final Path target, final boolean sync, final PathWriter writer) throws IOException {
        write(target, sync, writer, sync);
    }

    /**
     * 将源文件移动到目标路径；优先使用 {@code ATOMIC_MOVE}，底层文件系统不支持时退化为普通覆盖重命名。
     */
    public static void moveReplace(final Path source, final Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        final int maxAttempts = IS_WINDOWS ? WINDOWS_MOVE_MAX_ATTEMPTS : 1;
        boolean atomicSupported = true;
        for (int attempt = 0; ; attempt++) {
            try {
                if (atomicSupported) {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (final AtomicMoveNotSupportedException e) {
                atomicSupported = false;
                LOGGER.log(System.Logger.Level.WARNING,
                        "文件系统不支持 ATOMIC_MOVE，改用普通覆盖移动: " + target, e);
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (final AccessDeniedException ade) {
                    if (attempt + 1 >= maxAttempts) {
                        throw ade;
                    }
                    backoffWindowsMove(attempt, ade);
                }
            } catch (final AccessDeniedException e) {
                if (attempt + 1 >= maxAttempts) {
                    throw e;
                }
                backoffWindowsMove(attempt, e);
            }
        }
    }

    private static void backoffWindowsMove(final int attempt, final AccessDeniedException cause)
            throws AccessDeniedException {
        try {
            Thread.sleep(WINDOWS_MOVE_INITIAL_BACKOFF_MS << attempt);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cause.addSuppressed(interrupted);
            throw cause;
        }
    }

    private static void write(final Path target, final boolean sync, final PathWriter writer, final boolean forceAfterCallback)
            throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(writer, "writer");
        final Path normalized = target.toAbsolutePath().normalize();
        final Path directory = normalized.getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }
        final Path temp = Files.createTempFile(directory, tempPrefix(normalized), ".tmp");
        boolean moved = false;
        Throwable failure = null;
        try {
            writer.write(temp);
            if (forceAfterCallback) {
                try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
            }
            moveReplace(temp, normalized);
            moved = true;
        } catch (final Throwable t) {
            failure = t;
            throw t;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temp);
                } catch (final IOException cleanupError) {
                    if (failure != null) {
                        failure.addSuppressed(cleanupError);
                    }
                    LOGGER.log(System.Logger.Level.WARNING, "清理原子写入临时文件失败: " + temp, cleanupError);
                }
            }
        }
    }

    private static String tempPrefix(final Path normalizedTarget) {
        final Path fileName = normalizedTarget.getFileName();
        if (fileName == null) {
            return ".sso-";
        }
        final String raw = fileName.toString();
        final int limit = Math.min(raw.length(), 32);
        final StringBuilder sanitized = new StringBuilder(limit + 6);
        sanitized.append(".sso-");
        for (int i = 0; i < limit; i++) {
            final char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-') {
                sanitized.append(c);
            } else {
                sanitized.append('_');
            }
        }
        sanitized.append('-');
        return sanitized.toString();
    }
}
