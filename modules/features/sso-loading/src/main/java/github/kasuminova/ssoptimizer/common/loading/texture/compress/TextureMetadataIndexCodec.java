package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

final class TextureMetadataIndexCodec {
    static final int MAGIC = 0x53534D49; // "SSMI"
    static final int VERSION = 5;
    static final String FILE_NAME = "metadata-index.v" + VERSION + ".bin";

    private static final int MIN_FILE_BYTES = 20;
    private static final int MAX_ROOTS = 1_000_000;
    private static final int MAX_ENTRIES = 5_000_000;
    private static final byte HASH_TAG_SHA256_BYTES = 1;
    private static final byte HASH_TAG_UTF = 2;
    private static final int SHA256_BYTE_LENGTH = 32;
    private static final int SHA256_HEX_LENGTH = 64;
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private TextureMetadataIndexCodec() {
    }

    static byte[] encode(final Collection<TextureConversionCache.IndexEntry> entries) throws IOException {
        final List<String> roots = new ArrayList<>();
        final Map<String, Integer> rootIds = new HashMap<>();
        final List<TextureConversionCache.IndexEntry> snapshot = new ArrayList<>(entries.size());
        for (final TextureConversionCache.IndexEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            snapshot.add(entry);
            final String rootPrefix = entry.rootPrefix();
            if (rootPrefix != null && !rootIds.containsKey(rootPrefix)) {
                rootIds.put(rootPrefix, roots.size());
                roots.add(rootPrefix);
            }
        }

        final ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.max(256, snapshot.size() * 128 + 64));
        try (DataOutputStream output = new DataOutputStream(new BufferedOutputStream(buffer))) {
            output.writeInt(MAGIC);
            output.writeInt(VERSION);
            output.writeInt(roots.size());
            for (final String root : roots) {
                output.writeUTF(root);
            }
            output.writeInt(snapshot.size());
            for (final TextureConversionCache.IndexEntry entry : snapshot) {
                output.writeUTF(entry.normalizedResourcePath());
                final String rootPrefix = entry.rootPrefix();
                if (rootPrefix == null) {
                    output.writeInt(-1);
                    output.writeUTF(entry.sourceSuffix());
                } else {
                    output.writeInt(rootIds.get(rootPrefix));
                    final String suffix = entry.sourceSuffix();
                    output.writeUTF(suffix == null ? "" : suffix);
                }
                output.writeLong(entry.lastModifiedMillis());
                output.writeLong(entry.sizeBytes());
                writeHash(output, entry.sourceHash());

                final TextureConversionCache.CachedTextureMetadata metadata = entry.metadata();
                output.writeInt(metadata.imageWidth());
                output.writeInt(metadata.imageHeight());
                final int flags = (metadata.hasAlpha() ? 1 : 0) | ((metadata.alphaKind().ordinal() & 0x07) << 1);
                output.writeByte(flags);
                output.writeInt(metadata.textureWidth());
                output.writeInt(metadata.textureHeight());
                output.writeInt(metadata.averageColorRgb());
                output.writeInt(metadata.upperHalfColorRgb());
                output.writeInt(metadata.lowerHalfColorRgb());
                output.writeInt(metadata.bufferLength());
            }
            output.flush();
        }

        final byte[] payload = buffer.toByteArray();
        final CRC32 crc32 = new CRC32();
        crc32.update(payload);
        final int checksum = (int) crc32.getValue();

        final byte[] result = new byte[payload.length + 4];
        System.arraycopy(payload, 0, result, 0, payload.length);
        result[payload.length] = (byte) (checksum >>> 24);
        result[payload.length + 1] = (byte) (checksum >>> 16);
        result[payload.length + 2] = (byte) (checksum >>> 8);
        result[payload.length + 3] = (byte) checksum;
        return result;
    }

    static List<TextureConversionCache.IndexEntry> decode(final byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < MIN_FILE_BYTES) {
            throw new IOException("Texture metadata index is truncated");
        }

        final int payloadLength = bytes.length - 4;
        final int expectedCrc = ((bytes[payloadLength] & 0xFF) << 24)
                | ((bytes[payloadLength + 1] & 0xFF) << 16)
                | ((bytes[payloadLength + 2] & 0xFF) << 8)
                | (bytes[payloadLength + 3] & 0xFF);
        final CRC32 crc32 = new CRC32();
        crc32.update(bytes, 0, payloadLength);
        if ((int) crc32.getValue() != expectedCrc) {
            throw new IOException("Texture metadata index checksum mismatch");
        }

        final ByteArrayInputStream byteStream = new ByteArrayInputStream(bytes, 0, payloadLength);
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(byteStream))) {
            final int magic = input.readInt();
            if (magic != MAGIC) {
                throw new IOException("Texture metadata index magic mismatch: 0x" + Integer.toHexString(magic));
            }
            final int version = input.readInt();
            if (version != VERSION) {
                throw new IOException("Texture metadata index version mismatch: " + version);
            }

            final int rootCount = input.readInt();
            if (rootCount < 0 || rootCount > MAX_ROOTS) {
                throw new IOException("Texture metadata index root count out of range: " + rootCount);
            }
            final String[] roots = new String[rootCount];
            for (int i = 0; i < rootCount; i++) {
                roots[i] = input.readUTF();
            }

            final int entryCount = input.readInt();
            if (entryCount < 0 || entryCount > MAX_ENTRIES) {
                throw new IOException("Texture metadata index entry count out of range: " + entryCount);
            }

            final List<TextureConversionCache.IndexEntry> entries = new ArrayList<>(entryCount);
            for (int i = 0; i < entryCount; i++) {
                final String normalizedPath = input.readUTF();
                if (normalizedPath.isEmpty()) {
                    throw new IOException("Texture metadata index entry has empty resource path");
                }
                final int rootId = input.readInt();
                final String rawSuffix = input.readUTF();
                final String rootPrefix;
                final String sourceSuffix;
                if (rootId == -1) {
                    if (rawSuffix.isEmpty()) {
                        throw new IOException("Texture metadata index entry has empty source path");
                    }
                    rootPrefix = null;
                    sourceSuffix = rawSuffix;
                } else if (rootId >= 0 && rootId < rootCount) {
                    rootPrefix = roots[rootId];
                    sourceSuffix = rawSuffix.isEmpty() ? null : rawSuffix;
                } else {
                    throw new IOException("Texture metadata index root id out of range: " + rootId);
                }

                final long lastModifiedMillis = input.readLong();
                final long sizeBytes = input.readLong();
                if (sizeBytes < 0L) {
                    throw new IOException("Texture metadata index entry has negative size: " + sizeBytes);
                }
                final String sourceHash = readHash(input);

                final int imageWidth = input.readInt();
                final int imageHeight = input.readInt();
                final int flags = input.readUnsignedByte();
                final boolean hasAlpha = (flags & 1) != 0;
                final AlphaKind alphaKind;
                try {
                    alphaKind = AlphaKind.fromOrdinal((flags >>> 1) & 0x07);
                } catch (final IllegalArgumentException e) {
                    throw new IOException("Texture metadata index entry has invalid alpha kind", e);
                }
                final int textureWidth = input.readInt();
                final int textureHeight = input.readInt();
                final int averageColorRgb = input.readInt();
                final int upperHalfColorRgb = input.readInt();
                final int lowerHalfColorRgb = input.readInt();
                final int bufferLength = input.readInt();

                final long expectedBufferLength =
                        TextureConversionCache.expectedBufferLength(textureWidth, textureHeight, hasAlpha);
                if (imageWidth <= 0
                        || imageHeight <= 0
                        || expectedBufferLength <= 0L
                        || (long) bufferLength != expectedBufferLength) {
                    throw new IOException("Texture metadata index entry has invalid dimensions or buffer length: image="
                            + imageWidth + 'x' + imageHeight
                            + ", texture=" + textureWidth + 'x' + textureHeight
                            + ", hasAlpha=" + hasAlpha
                            + ", expected=" + expectedBufferLength
                            + ", actual=" + bufferLength);
                }

                final TextureConversionCache.CachedTextureMetadata metadata =
                        new TextureConversionCache.CachedTextureMetadata(
                                imageWidth,
                                imageHeight,
                                hasAlpha,
                                alphaKind,
                                textureWidth,
                                textureHeight,
                                averageColorRgb,
                                upperHalfColorRgb,
                                lowerHalfColorRgb,
                                bufferLength
                        );
                entries.add(new TextureConversionCache.IndexEntry(
                        normalizedPath,
                        rootPrefix,
                        sourceSuffix,
                        lastModifiedMillis,
                        sizeBytes,
                        sourceHash,
                        metadata
                ));
            }

            if (input.read() != -1) {
                throw new IOException("Texture metadata index contains trailing bytes");
            }
            return entries;
        }
    }

    private static void writeHash(final DataOutputStream output, final String sourceHash) throws IOException {
        if (sourceHash.length() == SHA256_HEX_LENGTH) {
            final byte[] raw = tryDecodeLowerHex32(sourceHash);
            if (raw != null) {
                output.writeByte(HASH_TAG_SHA256_BYTES);
                output.write(raw);
                return;
            }
        }
        output.writeByte(HASH_TAG_UTF);
        output.writeUTF(sourceHash);
    }

    private static String readHash(final DataInputStream input) throws IOException {
        final byte tag = input.readByte();
        if (tag == HASH_TAG_SHA256_BYTES) {
            final byte[] raw = new byte[SHA256_BYTE_LENGTH];
            input.readFully(raw);
            return encodeLowerHex(raw);
        }
        if (tag == HASH_TAG_UTF) {
            final String hash = input.readUTF();
            if (hash.isEmpty()) {
                throw new IOException("Texture metadata index entry has empty source hash");
            }
            return hash;
        }
        throw new IOException("Texture metadata index entry has unknown hash tag: " + tag);
    }

    private static byte[] tryDecodeLowerHex32(final String hex) {
        final byte[] out = new byte[SHA256_BYTE_LENGTH];
        for (int i = 0; i < SHA256_BYTE_LENGTH; i++) {
            final int hi = hexNibble(hex.charAt(i * 2));
            final int lo = hexNibble(hex.charAt(i * 2 + 1));
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static int hexNibble(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        return -1;
    }

    private static String encodeLowerHex(final byte[] bytes) {
        final char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            final int b = bytes[i] & 0xFF;
            chars[i * 2] = HEX_DIGITS[b >>> 4];
            chars[i * 2 + 1] = HEX_DIGITS[b & 0x0F];
        }
        return new String(chars);
    }
}
