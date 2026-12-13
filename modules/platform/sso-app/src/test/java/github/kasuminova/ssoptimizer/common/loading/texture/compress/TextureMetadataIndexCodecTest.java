package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextureMetadataIndexCodecTest {

    @Test
    void roundTripsEntriesWithRootDeduplicationAndSha256Encoding() throws Exception {
        final String sha256A = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        final String sha256B = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";

        final TextureConversionCache.CachedTextureMetadata metaA = new TextureConversionCache.CachedTextureMetadata(
                128, 64, true, AlphaKind.BINARY, 128, 64,
                new Color(10, 20, 30, 255),
                new Color(40, 50, 60, 255),
                new Color(70, 80, 90, 255),
                128 * 64 * 4
        );
        final TextureConversionCache.CachedTextureMetadata metaB = new TextureConversionCache.CachedTextureMetadata(
                256, 256, false, AlphaKind.OPAQUE, 256, 256,
                new Color(1, 2, 3, 255),
                new Color(4, 5, 6, 255),
                new Color(7, 8, 9, 255),
                256 * 256 * 3
        );
        final TextureConversionCache.CachedTextureMetadata metaC = new TextureConversionCache.CachedTextureMetadata(
                32, 32, true, AlphaKind.FULL, 32, 32,
                new Color(100, 110, 120, 255),
                new Color(130, 140, 150, 255),
                new Color(160, 170, 180, 255),
                32 * 32 * 4
        );

        final TextureConversionCache.IndexEntry entryA = TextureConversionCache.IndexEntry.create(
                "graphics/ships/onslaught.png",
                "/games/starsector/mods/core/graphics/ships/onslaught.png",
                1_700_000_000_000L,
                12_345L,
                sha256A,
                metaA,
                s -> s
        );
        final TextureConversionCache.IndexEntry entryB = TextureConversionCache.IndexEntry.create(
                "graphics/weapons/railgun.png",
                "/games/starsector/mods/core/graphics/weapons/Railgun.PNG",
                1_700_000_000_500L,
                6_789L,
                sha256B,
                metaB,
                s -> s
        );
        final TextureConversionCache.IndexEntry entryC = TextureConversionCache.IndexEntry.create(
                "flat.png",
                "flat.png",
                42L,
                0L,
                "custom-non-sha256-hash",
                metaC,
                s -> s
        );

        assertNull(entryA.sourceSuffix(), "标准根后缀路径在内存中不应重复保存后缀字符串");
        assertNull(entryC.rootPrefix(), "无分隔符路径不应产生根目录前缀");

        final byte[] encoded = TextureMetadataIndexCodec.encode(List.of(entryA, entryB, entryC));
        final List<TextureConversionCache.IndexEntry> decoded = TextureMetadataIndexCodec.decode(encoded);

        assertEquals(3, decoded.size());
        assertEquals(entryA, decoded.get(0));
        assertEquals(entryB, decoded.get(1));
        assertEquals(entryC, decoded.get(2));
        assertEquals("/games/starsector/mods/core/graphics/ships/onslaught.png", decoded.get(0).resolvedSourcePath());
        assertEquals("/games/starsector/mods/core/graphics/weapons/Railgun.PNG", decoded.get(1).resolvedSourcePath());
        assertEquals("flat.png", decoded.get(2).resolvedSourcePath());
        assertTrue(decoded.get(0).matches(new TextureConversionCache.TextureSourceFingerprint(
                "/games/starsector/mods/core/graphics/ships/onslaught.png", 1_700_000_000_000L, 12_345L)));
    }

    @Test
    void rejectsTruncatedInputAndCorruptChecksum() throws Exception {
        final TextureConversionCache.IndexEntry entry = TextureConversionCache.IndexEntry.create(
                "graphics/fx/ring.png",
                "/mod/graphics/fx/ring.png",
                1000L,
                256L,
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                new TextureConversionCache.CachedTextureMetadata(
                        16, 16, true, AlphaKind.FULL, 16, 16, 1, 2, 3, 1024),
                s -> s
        );
        final byte[] encoded = TextureMetadataIndexCodec.encode(List.of(entry));

        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(new byte[0]));
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(new byte[12]));

        final byte[] truncated = new byte[encoded.length - 5];
        System.arraycopy(encoded, 0, truncated, 0, truncated.length);
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(truncated));

        final byte[] flipped = encoded.clone();
        flipped[encoded.length / 2] ^= 0x01;
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(flipped));
    }

    @Test
    void rejectsMagicAndVersionMismatchEvenWithValidChecksum() throws Exception {
        final byte[] badMagic = withValidCrc(out -> {
            out.writeInt(0x11223344);
            out.writeInt(TextureMetadataIndexCodec.VERSION);
            out.writeInt(0);
            out.writeInt(0);
        });
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(badMagic));

        final byte[] badVersion = withValidCrc(out -> {
            out.writeInt(TextureMetadataIndexCodec.MAGIC);
            out.writeInt(TextureMetadataIndexCodec.VERSION + 1);
            out.writeInt(0);
            out.writeInt(0);
        });
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(badVersion));
    }

    @Test
    void rejectsTrailingBytesAndInvalidDimensions() throws Exception {
        final byte[] trailing = withValidCrc(out -> {
            out.writeInt(TextureMetadataIndexCodec.MAGIC);
            out.writeInt(TextureMetadataIndexCodec.VERSION);
            out.writeInt(0);
            out.writeInt(0);
            out.writeByte(0x7F);
        });
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(trailing));

        final byte[] invalidDim = withValidCrc(out -> {
            out.writeInt(TextureMetadataIndexCodec.MAGIC);
            out.writeInt(TextureMetadataIndexCodec.VERSION);
            out.writeInt(0);
            out.writeInt(1);
            out.writeUTF("graphics/ships/bad.png");
            out.writeInt(-1);
            out.writeUTF("/root/graphics/ships/bad.png");
            out.writeLong(1L);
            out.writeLong(10L);
            out.writeByte(2);
            out.writeUTF("hash");
            out.writeInt(0);
            out.writeInt(16);
            out.writeByte(0);
            out.writeInt(16);
            out.writeInt(16);
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(1024);
        });
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(invalidDim));

        final byte[] mismatchedBufferLength = withValidCrc(out -> {
            out.writeInt(TextureMetadataIndexCodec.MAGIC);
            out.writeInt(TextureMetadataIndexCodec.VERSION);
            out.writeInt(0);
            out.writeInt(1);
            out.writeUTF("graphics/ships/mismatched.png");
            out.writeInt(-1);
            out.writeUTF("/root/graphics/ships/mismatched.png");
            out.writeLong(1L);
            out.writeLong(10L);
            out.writeByte(2);
            out.writeUTF("hash");
            out.writeInt(16);
            out.writeInt(16);
            out.writeByte(1);
            out.writeInt(16);
            out.writeInt(16);
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(16 * 16 * 3);
        });
        assertThrows(IOException.class, () -> TextureMetadataIndexCodec.decode(mismatchedBufferLength));
    }

    @FunctionalInterface
    private interface PayloadWriter {
        void write(DataOutputStream output) throws IOException;
    }

    private static byte[] withValidCrc(final PayloadWriter writer) throws IOException {
        final ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            writer.write(out);
            out.flush();
        }
        final byte[] payload = baos.toByteArray();
        final CRC32 crc32 = new CRC32();
        crc32.update(payload);
        final int crc = (int) crc32.getValue();
        final byte[] result = new byte[payload.length + 4];
        System.arraycopy(payload, 0, result, 0, payload.length);
        result[payload.length] = (byte) (crc >>> 24);
        result[payload.length + 1] = (byte) (crc >>> 16);
        result[payload.length + 2] = (byte) (crc >>> 8);
        result[payload.length + 3] = (byte) crc;
        return result;
    }
}
