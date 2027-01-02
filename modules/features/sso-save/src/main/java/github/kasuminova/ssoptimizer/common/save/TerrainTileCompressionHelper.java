package github.kasuminova.ssoptimizer.common.save;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.jspecify.annotations.Nullable;

import javax.xml.bind.DatatypeConverter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class TerrainTileCompressionHelper {

    private static final String STANDALONE_NAMESPACE_PROPERTY = "ssoptimizer.standalone.namespace";

    private static final String OBF_NAMESPACE = "obf";

    private static final String ZSTD_PREFIX    = "SSOZ1:";
    private static final int    IO_BUFFER_SIZE = 256;

    private static final int LEGACY_DEFLATE_CHUNK_BYTES = 100;

    private TerrainTileCompressionHelper() {
    }

    public static String encodeBinaryTiles(final int[][] tiles) {
        return encodePackedPayload(packBinaryTiles(tiles));
    }

    public static int[][] decodeBinaryTiles(final @Nullable String encoded,
                                            final int width,
                                            final int height)
            throws DataFormatException {
        return unpackBinaryTiles(decodePackedPayload(encoded), width, height);
    }

    public static String encodeQuaternaryTiles(final int[][] tiles) {
        return encodePackedPayload(packQuaternaryTiles(tiles));
    }

    public static int[][] decodeQuaternaryTiles(final @Nullable String encoded,
                                                final int width,
                                                final int height)
            throws DataFormatException {
        return unpackQuaternaryTiles(decodePackedPayload(encoded), width, height);
    }

    /**
     * 将 SSOZ1 数据回译为旧 Deflater 格式，绕过离线 JAXB 的 Base64 长度缺陷。
     */
    public static @Nullable String toLegacyDeflateFormat(final @Nullable String encoded) throws DataFormatException {
        if (encoded == null || !encoded.startsWith(ZSTD_PREFIX)) {
            return encoded;
        }
        return encodeLegacyDeflaterPayload(decodePackedPayload(encoded));
    }

    private static byte[] packBinaryTiles(final int[][] tiles) {
        final int width = tiles.length;
        final int height = tiles[0].length;
        final int tileCount = width * height;
        final byte[] packed = new byte[(tileCount + 7) >>> 3];

        for (int index = 0; index < tileCount; index++) {
            final int x = index % width;
            final int y = index / width;
            if (tiles[x][y] >= 0) {
                final int byteIndex = index >>> 3;
                final int shift = 7 - (index & 7);
                packed[byteIndex] = (byte) (packed[byteIndex] | (1 << shift));
            }
        }

        return packed;
    }

    private static int[][] unpackBinaryTiles(final byte[] packed,
                                             final int width,
                                             final int height)
            throws DataFormatException {
        final int tileCount = width * height;

        final int[][] tiles = new int[width][height];
        int tileIndex = 0;
        for (final byte currentByte : packed) {
            for (int shift = 7; shift >= 0; shift--) {
                final int x = tileIndex % width;
                final int y = tileIndex / width;
                tileIndex++;
                if (tileIndex > tileCount) {
                    return tiles;
                }

                final int value = (Byte.toUnsignedInt(currentByte) >>> shift) & 1;
                tiles[x][y] = value != 0 ? 1 : -1;
            }
        }

        return tiles;
    }

    private static byte[] packQuaternaryTiles(final int[][] tiles) {
        final int width = tiles.length;
        final int height = tiles[0].length;
        final int tileCount = width * height;
        final byte[] packed = new byte[(tileCount + 3) >>> 2];

        for (int index = 0; index < tileCount; index++) {
            final int x = index % width;
            final int y = index / width;
            final int value = tiles[x][y];
            if (value >= 0) {
                final int byteIndex = index >>> 2;
                final int shift = 6 - ((index & 3) << 1);
                packed[byteIndex] = (byte) (packed[byteIndex] | ((value & 0x3) << shift));
            }
        }

        return packed;
    }

    private static int[][] unpackQuaternaryTiles(final byte[] packed,
                                                 final int width,
                                                 final int height)
            throws DataFormatException {
        final int tileCount = width * height;

        final int[][] tiles = new int[width][height];
        int tileIndex = 0;
        for (final byte currentByte : packed) {
            for (int shift = 3; shift >= 0; shift--) {
                final int x = tileIndex % width;
                final int y = tileIndex / width;
                tileIndex++;
                if (tileIndex > tileCount) {
                    return tiles;
                }

                tiles[x][y] = (Byte.toUnsignedInt(currentByte) >>> (shift * 2)) & 0x3;
            }
        }

        return tiles;
    }

    private static String encodePackedPayload(final byte[] packed) {
        if (!SsoConfig.getBoolean(SsoConfigSchema.SAVE_TERRAIN_ZSTD)
                || OBF_NAMESPACE.equals(System.getProperty(STANDALONE_NAMESPACE_PROPERTY))) {
            return encodeLegacyDeflaterPayload(packed);
        }

        final byte[] compressed = compressWithZstd(packed);
        return ZSTD_PREFIX + Base64.getEncoder().encodeToString(compressed);
    }

    private static byte[] decodePackedPayload(final @Nullable String encoded) throws DataFormatException {
        if (encoded == null) {
            throw dataFormat("地形 tile 字符串为空", null);
        }

        if (encoded.startsWith(ZSTD_PREFIX)) {
            final byte[] compressed = decodeBase64(encoded.substring(ZSTD_PREFIX.length()));
            return decompressWithZstd(compressed);
        }

        return decompressWithDeflater(decodeLegacyBase64Payload(encoded));
    }

    private static String encodeLegacyDeflaterPayload(final byte[] payload) {
        final Deflater deflater = new Deflater();
        deflater.setInput(payload);
        deflater.finish();

        final StringBuilder encoded = new StringBuilder(Math.max(32, payload.length));
        final byte[] buffer = new byte[LEGACY_DEFLATE_CHUNK_BYTES];
        try {
            while (!deflater.finished()) {
                final int written = deflater.deflate(buffer);
                if (written <= 0) {
                    throw new IllegalStateException("Deflater 未产出任何字节但也未结束");
                }
                encoded.append(DatatypeConverter.printBase64Binary(Arrays.copyOf(buffer, written)));
            }
            return encoded.toString();
        } finally {
            deflater.end();
        }
    }

    private static byte[] compressWithZstd(final byte[] payload) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(32, payload.length));
             ZstdOutputStream zstd = new ZstdOutputStream(output)) {
            zstd.write(payload);
            zstd.flush();
            zstd.close();
            return output.toByteArray();
        } catch (final IOException exception) {
            throw new IllegalStateException("Zstd 压缩地形 tile 数据失败", exception);
        }
    }

    private static byte[] decompressWithZstd(final byte[] compressed) throws DataFormatException {
        try (ByteArrayInputStream input = new ByteArrayInputStream(compressed);
             ZstdInputStream zstd = new ZstdInputStream(input);
             ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(IO_BUFFER_SIZE, compressed.length * 2))) {
            final byte[] buffer = new byte[IO_BUFFER_SIZE];
            int read;
            while ((read = zstd.read(buffer)) >= 0) {
                if (read == 0) {
                    continue;
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        } catch (final IOException exception) {
            throw dataFormat("Zstd 地形 tile 数据解压失败", exception);
        }
    }

    private static byte[] decompressWithDeflater(final byte[] compressed) throws DataFormatException {
        final Inflater inflater = new Inflater();
        inflater.setInput(compressed);

        try (ByteArrayOutputStream output = new ByteArrayOutputStream(Math.max(IO_BUFFER_SIZE, compressed.length * 2))) {
            final byte[] buffer = new byte[IO_BUFFER_SIZE];
            while (!inflater.finished()) {
                final int read = inflater.inflate(buffer);
                if (read > 0) {
                    output.write(buffer, 0, read);
                    continue;
                }
                if (inflater.needsDictionary()) {
                    throw dataFormat("旧版地形 tile 数据要求字典", null);
                }
                if (inflater.needsInput()) {
                    throw dataFormat("旧版地形 tile 数据已截断", null);
                }
            }
            return output.toByteArray();
        } catch (final IOException exception) {
            throw dataFormat("旧版地形 tile 数据读取失败", exception);
        } finally {
            inflater.end();
        }
    }

    private static byte[] decodeBase64(final String encoded) throws DataFormatException {
        try {
            return Base64.getMimeDecoder().decode(encoded);
        } catch (final IllegalArgumentException exception) {
            throw dataFormat("地形 tile Base64 数据非法", exception);
        }
    }

    private static byte[] decodeLegacyBase64Payload(final String encoded) throws DataFormatException {
        try {
            return DatatypeConverter.parseBase64Binary(encoded);
        } catch (final IllegalArgumentException exception) {
            throw dataFormat("旧版地形 tile Base64 数据非法", exception);
        }
    }

    private static DataFormatException dataFormat(final String message,
                                                  final @Nullable Throwable cause) {
        final DataFormatException exception = new DataFormatException(message);
        if (cause != null) {
            exception.initCause(cause);
        }
        return exception;
    }

}
