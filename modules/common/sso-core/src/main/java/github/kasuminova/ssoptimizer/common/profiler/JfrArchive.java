package github.kasuminova.ssoptimizer.common.profiler;

import com.github.luben.zstd.ZstdInputStreamNoFinalizer;
import com.github.luben.zstd.ZstdOutputStreamNoFinalizer;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Objects;

/**
 * 只处理已经停止并完成 AP 追加的 JFR。发布前从临时文件解压并与原始录制逐字节比较。
 */
final class JfrArchive {

    static final int         LEVEL  = 6;
    static final int         HEADER = 68;
    private static final int BUFFER = 128 * 1024;

    private JfrArchive() {
    }

    static Path destination(final Path source, final boolean shuffle) {
        final Path fileName = source.getFileName();
        if (fileName == null) {
            throw new IllegalArgumentException("无效的 JFR 路径: " + source);
        }
        final String name = fileName.toString();
        return source.resolveSibling(shuffle ? name.substring(0, name.length() - 4) + ".ssojfr" : name + ".zst");
    }

    static Path compress(final Path source, final boolean shuffle) throws IOException {
        final Path target = destination(source, shuffle);
        final BasicFileAttributes before = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() < HEADER || !source.toString().endsWith(".jfr")) {
            throw new IOException("无效的 JFR 录制文件 " + source);
        }
        AtomicFileWriter.write(target, true, temp -> {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new FileAlreadyExistsException(target.toString());
            }
            try (var input = new DataInputStream(Files.newInputStream(source))) {
                if (shuffle) {
                    JfrShuffle.write(input, before.size(), temp);
                } else {
                    writeStandard(input, before.size(), temp);
                }
            }
            try (var original = new DataInputStream(Files.newInputStream(source));
                 var archive = Files.newInputStream(temp)) {
                if (shuffle) {
                    JfrShuffle.verify(archive, before.size(), original);
                } else {
                    try (var decoded = new ZstdInputStreamNoFinalizer(archive)) {
                        compare(original, decoded);
                    }
                }
            }
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new FileAlreadyExistsException(target.toString());
            }
        });
        final var after = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!Objects.equals(before.fileKey(), after.fileKey()) || before.size() != after.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new IOException("压缩期间录制文件已更改，保留原文件 " + source);
        }
        Files.delete(source);
        return target;
    }

    static long readChunk(final DataInputStream input, final byte[] buffer, final long remaining) throws IOException {
        input.readFully(buffer, 0, HEADER);
        final ByteBuffer header = ByteBuffer.wrap(buffer);
        final long size = header.getLong(8);
        final long metadata = header.getLong(24);
        if (header.getInt(0) != 0x464c5200 || size > remaining || metadata < HEADER || metadata >= size) {
            throw new IOException("JFR Chunk 未完成或缺少元数据，剩余字节 " + remaining);
        }
        return size;
    }

    private static void writeStandard(final DataInputStream input, long remaining, final Path temp) throws IOException {
        final byte[] buffer = new byte[BUFFER];
        try (var file = Files.newOutputStream(temp);
             var output = new ZstdOutputStreamNoFinalizer(file, LEVEL)) {
            output.setChecksum(true);
            while (remaining > 0) {
                long chunk = readChunk(input, buffer, remaining);
                remaining -= chunk;
                output.write(buffer, 0, HEADER);
                chunk -= HEADER;
                while (chunk > 0) {
                    final int count = (int) Math.min(chunk, BUFFER);
                    input.readFully(buffer, 0, count);
                    output.write(buffer, 0, count);
                    chunk -= count;
                }
            }
        }
    }

    private static void compare(final DataInputStream original, final InputStream decoded) throws IOException {
        final byte[] expected = new byte[BUFFER];
        final byte[] actual = new byte[BUFFER];
        int count;
        while ((count = decoded.read(actual)) != -1) {
            original.readFully(expected, 0, count);
            if (!Arrays.equals(expected, 0, count, actual, 0, count)) {
                throw new IOException("Zstd 还原结果与原始 JFR 不一致");
            }
        }
        if (original.read() != -1) {
            throw new IOException("Zstd 归档缺少 JFR 尾部数据");
        }
    }

}
