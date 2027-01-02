package github.kasuminova.ssoptimizer.util.jvm;

import org.jspecify.annotations.Nullable;

import java.io.UTFDataFormatException;

final class ClassConstantPool {

    static final int CLASS_MAGIC = 0xCAFEBABE;

    final int       cpCount;
    final int       afterConstantPoolOffset;
    final boolean[] isClassTag;
    final int[]     utf8Offsets;
    final int[]     classNameIndices;
    final boolean   hasStackMapTableUtf8;

    private ClassConstantPool(final int cpCount,
                              final int afterConstantPoolOffset,
                              final boolean[] isClassTag,
                              final int[] utf8Offsets,
                              final int[] classNameIndices,
                              final boolean hasStackMapTableUtf8) {
        this.cpCount = cpCount;
        this.afterConstantPoolOffset = afterConstantPoolOffset;
        this.isClassTag = isClassTag;
        this.utf8Offsets = utf8Offsets;
        this.classNameIndices = classNameIndices;
        this.hasStackMapTableUtf8 = hasStackMapTableUtf8;
    }

    static @Nullable ClassConstantPool parse(final byte @Nullable [] bytes, final byte @Nullable [] detectUtf8Ascii) {
        if (bytes == null || bytes.length < 10) {
            return null;
        }
        if (readInt(bytes, 0) != CLASS_MAGIC) {
            return null;
        }
        final int cpCount = readUnsignedShort(bytes, 8);
        if (cpCount < 1) {
            return null;
        }
        final boolean[] isClassTag = new boolean[cpCount];
        final int[] utf8Offsets = new int[cpCount];
        final int[] classNameIndices = new int[cpCount];
        boolean detected = false;

        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            if (pos >= bytes.length) {
                return null;
            }
            final int tag = bytes[pos++] & 0xFF;
            switch (tag) {
                case 1 -> {
                    if (pos + 2L > bytes.length) {
                        return null;
                    }
                    final int utfLen = readUnsignedShort(bytes, pos);
                    if (pos + 2L + utfLen > bytes.length) {
                        return null;
                    }
                    utf8Offsets[i] = pos;
                    if (!detected && detectUtf8Ascii != null && matchesAscii(bytes, pos + 2, utfLen, detectUtf8Ascii)) {
                        detected = true;
                    }
                    pos += 2 + utfLen;
                }
                case 7 -> {
                    if (pos + 2L > bytes.length) {
                        return null;
                    }
                    isClassTag[i] = true;
                    classNameIndices[i] = readUnsignedShort(bytes, pos);
                    pos += 2;
                }
                case 8, 16, 19, 20 -> {
                    if (pos + 2L > bytes.length) {
                        return null;
                    }
                    pos += 2;
                }
                case 3, 4, 9, 10, 11, 12, 17, 18 -> {
                    if (pos + 4L > bytes.length) {
                        return null;
                    }
                    pos += 4;
                }
                case 5, 6 -> {
                    if (pos + 8L > bytes.length) {
                        return null;
                    }
                    pos += 8;
                    i++;
                    if (i >= cpCount) {
                        return null;
                    }
                }
                case 15 -> {
                    if (pos + 3L > bytes.length) {
                        return null;
                    }
                    pos += 3;
                }
                default -> {
                    return null;
                }
            }
        }
        return new ClassConstantPool(cpCount, pos, isClassTag, utf8Offsets, classNameIndices, detected);
    }

    boolean matchesUtf8Ascii(final byte[] bytes, final int index, final byte[] ascii) {
        if (index <= 0 || index >= utf8Offsets.length) {
            return false;
        }
        final int offset = utf8Offsets[index];
        if (offset == 0) {
            return false;
        }
        final int len = readUnsignedShort(bytes, offset);
        return matchesAscii(bytes, offset + 2, len, ascii);
    }

    @Nullable
    String decodeUtf8(final byte[] bytes, final int index) {
        if (index <= 0 || index >= utf8Offsets.length) {
            return null;
        }
        final int offset = utf8Offsets[index];
        if (offset == 0) {
            return null;
        }
        final int len = readUnsignedShort(bytes, offset);
        try {
            return decodeModifiedUtf8(bytes, offset + 2, len);
        } catch (UTFDataFormatException malformed) {
            return null;
        }
    }

    @Nullable
    String resolveClassName(final byte[] bytes, final int classIndex) {
        if (classIndex <= 0 || classIndex >= classNameIndices.length || !isClassTag[classIndex]) {
            return null;
        }
        return decodeUtf8(bytes, classNameIndices[classIndex]);
    }

    /**
     * 按 JVMS §4.4.7 Modified UTF-8 规范解码，与 ASM ClassReader.readUTF8 保持一致。
     */
    static String decodeModifiedUtf8(final byte[] bytes, final int start, final int len) throws UTFDataFormatException {
        final char[] chars = new char[len];
        int charCount = 0;
        int pos = start;
        final int end = start + len;
        while (pos < end) {
            final int b1 = bytes[pos++] & 0xFF;
            if ((b1 & 0x80) == 0) {
                chars[charCount++] = (char) b1;
            } else if ((b1 & 0xE0) == 0xC0) {
                if (pos >= end) {
                    throw new UTFDataFormatException("Truncated 2-byte Modified UTF-8 sequence");
                }
                final int b2 = bytes[pos++] & 0xFF;
                if ((b2 & 0xC0) != 0x80) {
                    throw new UTFDataFormatException("Invalid continuation byte in 2-byte Modified UTF-8 sequence");
                }
                chars[charCount++] = (char) (((b1 & 0x1F) << 6) | (b2 & 0x3F));
            } else if ((b1 & 0xF0) == 0xE0) {
                if (pos + 1 >= end) {
                    throw new UTFDataFormatException("Truncated 3-byte Modified UTF-8 sequence");
                }
                final int b2 = bytes[pos++] & 0xFF;
                final int b3 = bytes[pos++] & 0xFF;
                if ((b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    throw new UTFDataFormatException("Invalid continuation byte in 3-byte Modified UTF-8 sequence");
                }
                chars[charCount++] = (char) (((b1 & 0x0F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F));
            } else {
                throw new UTFDataFormatException("Invalid leading byte in Modified UTF-8: " + b1);
            }
        }
        return new String(chars, 0, charCount);
    }

    static boolean matchesAscii(final byte[] bytes, final int offset, final int len, final byte[] ascii) {
        if (len != ascii.length) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            if (bytes[offset + i] != ascii[i]) {
                return false;
            }
        }
        return true;
    }

    static int readUnsignedShort(final byte[] bytes, final int offset) {
        return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
    }

    static long readUnsignedInt(final byte[] bytes, final int offset) {
        return readInt(bytes, offset) & 0xFFFF_FFFFL;
    }

    static int readInt(final byte[] bytes, final int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

}
