package github.kasuminova.ssoptimizer.common.font;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

final class SfntKerningTable {

    private static final Logger LOGGER = Logger.getLogger(SfntKerningTable.class);

    private static final int TAG_TTCF        = 0x74746366; // 'ttcf'
    private static final int TAG_OTTO        = 0x4F54544F; // 'OTTO'
    private static final int TAG_TRUE        = 0x74727565; // 'true'
    private static final int TAG_TRUETYPE    = 0x00010000;
    private static final int TAG_KERN        = 0x6B65726E; // 'kern'
    private static final int MAX_SANE_TABLES = 512;

    private SfntKerningTable() {
    }

    /**
     * 检查字体文件对应 face 的 SFNT 表目录是否包含传统 'kern' 表。
     * 文件缺失、格式非标准或读取异常时保守返回 true，由后端自行决定 kerning 值。
     */
    static boolean mayHaveKernTable(final @Nullable Path fontPath, final int faceIndex) {
        if (fontPath == null || faceIndex < 0 || !Files.isRegularFile(fontPath)) {
            return true;
        }
        try (SeekableByteChannel channel = Files.newByteChannel(fontPath, StandardOpenOption.READ)) {
            final long fileSize = channel.size();
            if (fileSize < 12L) {
                return true;
            }
            final ByteBuffer header = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN);
            if (!readFully(channel, 0L, header)) {
                return true;
            }
            final int magic = header.getInt(0);
            final long tableDirOffset;
            if (magic == TAG_TTCF) {
                final int numFonts = header.getInt(8);
                if (numFonts <= 0 || faceIndex >= numFonts) {
                    return true;
                }
                final long entryOffset = 12L + (long) faceIndex * 4L;
                if (entryOffset + 4L > fileSize) {
                    return true;
                }
                final ByteBuffer offsetBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN);
                if (!readFully(channel, entryOffset, offsetBuf)) {
                    return true;
                }
                tableDirOffset = Integer.toUnsignedLong(offsetBuf.getInt(0));
            } else if (isSfntVersion(magic)) {
                if (faceIndex != 0) {
                    return true;
                }
                tableDirOffset = 0L;
            } else {
                return true;
            }
            return scanSfntTableDirectory(channel, fileSize, tableDirOffset);
        } catch (IOException e) {
            LOGGER.debug("[SSOptimizer] 读取字体 SFNT 表目录失败，保守保留 kerning 查询: " + fontPath, e);
            return true;
        }
    }

    private static boolean scanSfntTableDirectory(final SeekableByteChannel channel,
                                                  final long fileSize,
                                                  final long offset)
            throws IOException {
        if (offset < 0L || offset + 12L > fileSize) {
            return true;
        }
        final ByteBuffer sfntHeader = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN);
        if (!readFully(channel, offset, sfntHeader)) {
            return true;
        }
        if (!isSfntVersion(sfntHeader.getInt(0))) {
            return true;
        }
        final int numTables = Short.toUnsignedInt(sfntHeader.getShort(4));
        if (numTables == 0 || numTables > MAX_SANE_TABLES) {
            return true;
        }
        final long recordsBytes = (long) numTables * 16L;
        if (offset + 12L + recordsBytes > fileSize) {
            return true;
        }
        final ByteBuffer records = ByteBuffer.allocate((int) recordsBytes).order(ByteOrder.BIG_ENDIAN);
        if (!readFully(channel, offset + 12L, records)) {
            return true;
        }
        for (int i = 0; i < numTables; i++) {
            if (records.getInt(i * 16) == TAG_KERN) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSfntVersion(final int magic) {
        return magic == TAG_TRUETYPE || magic == TAG_OTTO || magic == TAG_TRUE;
    }

    private static boolean readFully(final SeekableByteChannel channel,
                                     final long position,
                                     final ByteBuffer dst)
            throws IOException {
        channel.position(position);
        dst.clear();
        while (dst.hasRemaining()) {
            if (channel.read(dst) < 0) {
                return false;
            }
        }
        dst.flip();
        return true;
    }

}
