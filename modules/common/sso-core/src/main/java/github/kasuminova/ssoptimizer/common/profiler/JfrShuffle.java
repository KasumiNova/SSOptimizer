package github.kasuminova.ssoptimizer.common.profiler;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * 实验归档。每块独立记录原始顺序，保留 JFR 的变长整数、填充字节和 Chunk 头。
 */
final class JfrShuffle {

    private static final long MAGIC      = 0x53534f4a46520001L; // SSOJFR, v1
    private static final int  BLOCK      = 4 << 20;
    private static final int  MAX_GROUPS = 65536;
    private static final int  MAX_PACKED = 3 * BLOCK;

    private JfrShuffle() {
    }

    static void write(final DataInputStream source, long remaining, final Path temp) throws IOException {
        final int capacity = (int) Math.min(BLOCK, remaining);
        final byte[] data = new byte[capacity];
        final byte[] compressed = new byte[(int) Zstd.compressBound(3L * capacity)];
        final ByteBuffer packed = ByteBuffer.allocate(capacity * 3);
        final Groups groups = new Groups(capacity);
        try (var out = new DataOutputStream(Files.newOutputStream(temp));
             var zstd = new ZstdCompressCtx()) {
            zstd.setLevel(JfrArchive.LEVEL).setChecksum(true);
            out.writeLong(MAGIC);
            out.writeLong(remaining);
            while (remaining > 0) {
                long chunk = JfrArchive.readChunk(source, data, remaining);
                int buffered = JfrArchive.HEADER;
                int fragment = buffered;
                while (chunk > 0) {
                    final int limit = (int) Math.min(chunk, capacity);
                    source.readFully(data, buffered, limit - buffered);
                    final ByteBuffer input = ByteBuffer.wrap(data, 0, limit);
                    groups.reset();
                    if (fragment > 0) {
                        final int length = Math.min(fragment, limit);
                        groups.add(-1, length);
                        input.position(length);
                        fragment -= length;
                    }
                    // 保留足够字节读取完整的事件长度与类型。大事件的后续片段按原字节顺序写入。
                    while (input.hasRemaining() && (chunk == limit || input.remaining() >= 18)) {
                        final int start = input.position();
                        final int length = readVar(input);
                        final int type = readVar(input);
                        if (length < input.position() - start || length > chunk - start) {
                            throw new IOException("无效的 JFR 事件长度 " + length);
                        }
                        final int part = Math.min(length, limit - start);
                        groups.add(type, part);
                        input.position(start + part);
                        fragment = length - part;
                    }
                    final int raw = input.position();
                    groups.encode(data, packed.clear());
                    final int size = zstd.compressByteArray(compressed, 0, compressed.length,
                            packed.array(), 0, packed.position());
                    out.writeInt(raw);
                    out.writeInt(packed.position());
                    out.writeInt(size);
                    out.writeInt(checksum(remaining, data, raw));
                    out.write(compressed, 0, size);
                    remaining -= raw;
                    chunk -= raw;
                    buffered = limit - raw;
                    System.arraycopy(data, raw, data, 0, buffered);
                }
            }
        }
    }

    static void verify(final InputStream archive, long remaining, final DataInputStream original) throws IOException {
        final DataInputStream input = new DataInputStream(archive);
        if (input.readLong() != MAGIC || input.readLong() != remaining) {
            throw new IOException("SSOJFR 文件头不匹配");
        }
        final int capacity = (int) Math.min(BLOCK, remaining);
        final byte[] expected = new byte[capacity];
        final byte[] actual = new byte[capacity];
        final byte[] compressed = new byte[(int) Zstd.compressBound(3L * capacity)];
        final byte[] packed = new byte[3 * capacity];
        try (var zstd = new ZstdDecompressCtx()) {
            while (remaining > 0) {
                final int raw = input.readInt();
                final int length = input.readInt();
                final int size = input.readInt();
                final int crc = input.readInt();
                if (raw <= 0 || raw > Math.min(remaining, BLOCK) || length < raw || length > MAX_PACKED
                        || size <= 0 || size > compressed.length) {
                    throw new IOException("SSOJFR 数据块长度无效");
                }
                input.readFully(compressed, 0, size);
                if (zstd.decompressByteArray(packed, 0, packed.length, compressed, 0, size) != length) {
                    throw new IOException("SSOJFR 解压长度不一致");
                }
                restore(ByteBuffer.wrap(packed, 0, length), actual, raw);
                original.readFully(expected, 0, raw);
                if (crc != checksum(remaining, actual, raw) || !Arrays.equals(expected, 0, raw, actual, 0, raw)) {
                    throw new IOException("SSOJFR 还原结果与原始 JFR 不一致");
                }
                remaining -= raw;
            }
        }
        if (input.read() != -1 || original.read() != -1) {
            throw new IOException("SSOJFR 尾部长度不一致");
        }
    }

    private static int checksum(final long remaining, final byte[] data, final int length) {
        final CRC32 crc = new CRC32();
        crc.update(ByteBuffer.allocate(8).putLong(remaining).array());
        crc.update(data, 0, length);
        return (int) crc.getValue();
    }

    // JFR 允许非最短编码，例如 Checkpoint 的长度字段可以预留八字节。
    private static int readVar(final ByteBuffer input) throws IOException {
        long result = 0;
        for (int i = 0; i < 9 && input.hasRemaining(); i++) {
            final int b = input.get() & 255;
            if (i >= 5 && (b & 127) != 0) {
                break;
            }
            result |= (long) (b & 127) << (7 * i);
            if (b < 128 && result <= Integer.MAX_VALUE) {
                return (int) result;
            }
        }
        throw new IOException("JFR 整数截断或越界");
    }

    private static void putVar(final ByteBuffer out, int value) {
        while (value >= 128) {
            out.put((byte) (value | 128));
            value >>>= 7;
        }
        out.put((byte) value);
    }

    private static final class Group {

        final int id;
        final int width;
        int       count;
        int       start;
        int       row;

        Group(final int id, final int width) {
            this.id = id;
            this.width = width;
        }

        boolean transpose() {
            return count >= 32 && width <= 256;
        }

    }

    private static final class Groups {

        private final ArrayList<Group> groups = new ArrayList<>();
        private final ByteBuffer       order;

        private final Long2ObjectOpenHashMap<Group> index = new Long2ObjectOpenHashMap<>();

        Groups(final int limit) {
            order = ByteBuffer.allocate(limit + limit / 2);
        }

        void reset() {
            groups.clear();
            index.clear();
            order.clear();
        }

        void add(final int type, final int width) throws IOException {
            final long key = ((long) type << 32) | width;
            Group group = index.get(key);
            if (group == null) {
                if (groups.size() == MAX_GROUPS) {
                    throw new IOException("SSOJFR 事件分组过多");
                }
                group = new Group(groups.size(), width);
                groups.add(group);
                index.put(key, group);
            }
            group.count++;
            putVar(order, group.id);
        }

        void encode(final byte[] data, final ByteBuffer out) throws IOException {
            putVar(out, groups.size());
            putVar(out, order.position());
            out.put(order.flip());
            for (final Group group : groups) {
                putVar(out, group.width);
                putVar(out, group.count);
                group.start = out.position();
                out.position(group.start + group.width * group.count);
            }
            int pos = 0;
            order.rewind();
            while (order.hasRemaining()) {
                final Group group = groups.get(readVar(order));
                if (group.transpose()) {
                    for (int i = 0; i < group.width; i++) {
                        out.array()[group.start + i * group.count + group.row] = data[pos + i];
                    }
                } else {
                    System.arraycopy(data, pos, out.array(), group.start + group.row * group.width, group.width);
                }
                group.row++;
                pos += group.width;
            }
        }

    }

    private static void restore(final ByteBuffer input, final byte[] result, final int raw) throws IOException {
        final int count = readVar(input);
        final int orderLen = readVar(input);
        if (count > MAX_GROUPS || orderLen > input.remaining()) {
            throw new IOException("SSOJFR 组索引越界");
        }
        final ByteBuffer order = input.slice(input.position(), orderLen);
        input.position(input.position() + orderLen);
        final Group[] groups = new Group[count];
        long total = 0;
        for (int i = 0; i < count; i++) {
            final Group group = new Group(i, readVar(input));
            group.count = readVar(input);
            group.start = input.position();
            final long length = (long) group.width * group.count;
            if (length == 0 || length > input.remaining()) {
                throw new IOException("SSOJFR 分组长度无效");
            }
            input.position(group.start + (int) length);
            total += length;
            groups[i] = group;
        }
        if (input.hasRemaining() || total != raw) {
            throw new IOException("SSOJFR 分组总长度不一致");
        }
        int pos = 0;
        while (order.hasRemaining()) {
            final int id = readVar(order);
            if (id >= count || groups[id].row >= groups[id].count) {
                throw new IOException("SSOJFR 顺序索引越界");
            }
            final Group group = groups[id];
            if (group.transpose()) {
                for (int i = 0; i < group.width; i++) {
                    result[pos + i] = input.array()[group.start + i * group.count + group.row];
                }
            } else {
                System.arraycopy(input.array(), group.start + group.row * group.width, result, pos, group.width);
            }
            group.row++;
            pos += group.width;
        }
        if (pos != raw) {
            throw new IOException("SSOJFR 顺序索引不完整");
        }
    }

}
