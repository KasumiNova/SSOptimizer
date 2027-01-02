package github.kasuminova.ssoptimizer.util.jvm;

import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;

/**
 * 纯字节扫描 `.class` 文件中所有方法的 {@code StackMapTable} 属性，
 * 仅在类结构完好但帧表本身违反 JVM 规范时返回具体错误说明。
 */
public final class StackMapTableValidator {

    private static final byte[] CODE_ATTR = "Code".getBytes(StandardCharsets.US_ASCII);

    private static final byte[] STACK_MAP_TABLE_ATTR = "StackMapTable".getBytes(StandardCharsets.US_ASCII);

    private static final int ERR_VTI_TRUNCATED         = -1;
    private static final int ERR_VTI_BAD_OBJECT_CP     = -2;
    private static final int ERR_VTI_BAD_UNINIT_OFFSET = -3;
    private static final int ERR_VTI_BAD_TAG_BASE      = -1000;

    private StackMapTableValidator() {
    }

    /**
     * 校验类字节码内各方法的 {@code StackMapTable} 属性格式。
     *
     * @param  bytes 原始 `.class` 字节数组，允许为 {@code null}
     * @return       若所有帧表均合法、类文件不包含 {@code StackMapTable}，或类整体结构已截断无法定位帧表，返回 {@code null}；
     *               若定位到格式损坏的 {@code StackMapTable}，返回包含方法签名与错误位置的可读原因。
     */
    public static @Nullable String findMalformedReason(final byte @Nullable [] bytes) {
        if (bytes == null) {
            return null;
        }
        final ClassConstantPool cp = ClassConstantPool.parse(bytes, STACK_MAP_TABLE_ATTR);
        if (cp == null || !cp.hasStackMapTableUtf8) {
            return null;
        }

        int pos = cp.afterConstantPoolOffset;
        if (pos + 8L > bytes.length) {
            return null;
        }
        final int interfacesCount = ClassConstantPool.readUnsignedShort(bytes, pos + 6);
        final long afterInterfaces = pos + 8L + (long) interfacesCount * 2L;
        if (afterInterfaces > bytes.length) {
            return null;
        }
        pos = (int) afterInterfaces;

        if (pos + 2L > bytes.length) {
            return null;
        }
        final int fieldsCount = ClassConstantPool.readUnsignedShort(bytes, pos);
        pos += 2;
        for (int i = 0; i < fieldsCount; i++) {
            if (pos + 8L > bytes.length) {
                return null;
            }
            final int attrCount = ClassConstantPool.readUnsignedShort(bytes, pos + 6);
            pos = skipAttributes(bytes, pos + 8, attrCount);
            if (pos < 0) {
                return null;
            }
        }

        if (pos + 2L > bytes.length) {
            return null;
        }
        final int methodsCount = ClassConstantPool.readUnsignedShort(bytes, pos);
        pos += 2;
        for (int i = 0; i < methodsCount; i++) {
            if (pos + 8L > bytes.length) {
                return null;
            }
            final int nameIndex = ClassConstantPool.readUnsignedShort(bytes, pos + 2);
            final int descIndex = ClassConstantPool.readUnsignedShort(bytes, pos + 4);
            final int attrCount = ClassConstantPool.readUnsignedShort(bytes, pos + 6);
            pos += 8;

            for (int a = 0; a < attrCount; a++) {
                if (pos + 6L > bytes.length) {
                    return null;
                }
                final int attrNameIndex = ClassConstantPool.readUnsignedShort(bytes, pos);
                final long attrLen = ClassConstantPool.readUnsignedInt(bytes, pos + 2);
                pos += 6;
                final long attrEndLong = pos + attrLen;
                if (attrEndLong > bytes.length) {
                    return null;
                }
                final int attrEnd = (int) attrEndLong;
                if (cp.matchesUtf8Ascii(bytes, attrNameIndex, CODE_ATTR)) {
                    final String failure = inspectCodeAttribute(bytes, pos, attrEnd, cp);
                    if (failure != null) {
                        final String methodName = formatUtf8(bytes, cp, nameIndex);
                        final String methodDesc = formatUtf8(bytes, cp, descIndex);
                        return methodName + methodDesc + ": " + failure;
                    }
                }
                pos = attrEnd;
            }
        }
        return null;
    }

    private static @Nullable String inspectCodeAttribute(final byte[] bytes,
                                                         final int start,
                                                         final int end,
                                                         final ClassConstantPool cp) {
        if (start + 8L > end) {
            return null;
        }
        final long codeLenLong = ClassConstantPool.readUnsignedInt(bytes, start + 4);
        final long afterCode = start + 8L + codeLenLong;
        if (afterCode + 2L > end || codeLenLong > Integer.MAX_VALUE) {
            return null;
        }
        final int codeLen = (int) codeLenLong;
        int pos = (int) afterCode;

        final int exceptionTableLen = ClassConstantPool.readUnsignedShort(bytes, pos);
        pos += 2;
        final long afterExceptions = pos + (long) exceptionTableLen * 8L;
        if (afterExceptions + 2L > end) {
            return null;
        }
        pos = (int) afterExceptions;

        final int subAttrCount = ClassConstantPool.readUnsignedShort(bytes, pos);
        pos += 2;
        for (int i = 0; i < subAttrCount; i++) {
            if (pos + 6L > end) {
                return null;
            }
            final int subNameIndex = ClassConstantPool.readUnsignedShort(bytes, pos);
            final long subLen = ClassConstantPool.readUnsignedInt(bytes, pos + 2);
            pos += 6;
            final long subEndLong = pos + subLen;
            if (subEndLong > end) {
                return null;
            }
            final int subEnd = (int) subEndLong;
            if (cp.matchesUtf8Ascii(bytes, subNameIndex, STACK_MAP_TABLE_ATTR)) {
                final String failure = validateStackMapTable(bytes, pos, subEnd, codeLen, cp);
                if (failure != null) {
                    return failure;
                }
            }
            pos = subEnd;
        }
        return null;
    }

    private static @Nullable String validateStackMapTable(final byte[] bytes,
                                                          final int start,
                                                          final int end,
                                                          final int codeLength,
                                                          final ClassConstantPool cp) {
        if (end - start < 2) {
            return "StackMapTable truncated before number_of_entries";
        }
        final int numEntries = ClassConstantPool.readUnsignedShort(bytes, start);
        int pos = start + 2;
        long bytecodeOffset = -1L;

        for (int frameIndex = 0; frameIndex < numEntries; frameIndex++) {
            if (pos >= end) {
                return "frame " + frameIndex + "/" + numEntries + " truncated at frame_type";
            }
            final int frameType = bytes[pos++] & 0xFF;
            final int offsetDelta;

            if (frameType <= 63) {
                offsetDelta = frameType;
            } else if (frameType <= 127) {
                offsetDelta = frameType - 64;
                pos = readVerificationTypeInfo(bytes, pos, end, codeLength, cp);
                if (pos < 0) {
                    return formatVtiError(frameIndex, numEntries, frameType, pos);
                }
            } else if (frameType == 247) {
                if (pos + 2L > end) {
                    return "frame " + frameIndex + "/" + numEntries + " truncated at offset_delta";
                }
                offsetDelta = ClassConstantPool.readUnsignedShort(bytes, pos);
                pos += 2;
                pos = readVerificationTypeInfo(bytes, pos, end, codeLength, cp);
                if (pos < 0) {
                    return formatVtiError(frameIndex, numEntries, frameType, pos);
                }
            } else if (frameType >= 248 && frameType <= 251) {
                if (pos + 2L > end) {
                    return "frame " + frameIndex + "/" + numEntries + " truncated at offset_delta";
                }
                offsetDelta = ClassConstantPool.readUnsignedShort(bytes, pos);
                pos += 2;
            } else if (frameType >= 252 && frameType <= 254) {
                if (pos + 2L > end) {
                    return "frame " + frameIndex + "/" + numEntries + " truncated at offset_delta";
                }
                offsetDelta = ClassConstantPool.readUnsignedShort(bytes, pos);
                pos += 2;
                final int appendCount = frameType - 251;
                for (int k = 0; k < appendCount; k++) {
                    pos = readVerificationTypeInfo(bytes, pos, end, codeLength, cp);
                    if (pos < 0) {
                        return formatVtiError(frameIndex, numEntries, frameType, pos);
                    }
                }
            } else if (frameType == 255) {
                if (pos + 4L > end) {
                    return "frame " + frameIndex + "/" + numEntries + " truncated in full_frame header";
                }
                offsetDelta = ClassConstantPool.readUnsignedShort(bytes, pos);
                final int numLocals = ClassConstantPool.readUnsignedShort(bytes, pos + 2);
                pos += 4;
                for (int k = 0; k < numLocals; k++) {
                    pos = readVerificationTypeInfo(bytes, pos, end, codeLength, cp);
                    if (pos < 0) {
                        return formatVtiError(frameIndex, numEntries, frameType, pos);
                    }
                }
                if (pos + 2L > end) {
                    return "frame " + frameIndex + "/" + numEntries + " truncated at number_of_stack_items";
                }
                final int numStack = ClassConstantPool.readUnsignedShort(bytes, pos);
                pos += 2;
                for (int k = 0; k < numStack; k++) {
                    pos = readVerificationTypeInfo(bytes, pos, end, codeLength, cp);
                    if (pos < 0) {
                        return formatVtiError(frameIndex, numEntries, frameType, pos);
                    }
                }
            } else {
                return "frame " + frameIndex + "/" + numEntries + " has invalid frame_type " + frameType;
            }

            bytecodeOffset = frameIndex == 0 ? offsetDelta : bytecodeOffset + 1L + offsetDelta;
            if (bytecodeOffset < 0L || bytecodeOffset >= codeLength) {
                return "frame " + frameIndex + "/" + numEntries
                        + " bytecode offset " + bytecodeOffset + " out of code bounds [0, " + codeLength + ")";
            }
        }

        if (pos != end) {
            return "StackMapTable has " + (end - pos) + " trailing byte(s)";
        }
        return null;
    }

    private static int readVerificationTypeInfo(final byte[] bytes,
                                                final int pos,
                                                final int end,
                                                final int codeLength,
                                                final ClassConstantPool cp) {
        if (pos >= end) {
            return ERR_VTI_TRUNCATED;
        }
        final int tag = bytes[pos] & 0xFF;
        if (tag <= 6) {
            return pos + 1;
        }
        if (tag == 7) {
            if (pos + 3L > end) {
                return ERR_VTI_TRUNCATED;
            }
            final int cpIndex = ClassConstantPool.readUnsignedShort(bytes, pos + 1);
            if (cpIndex == 0 || cpIndex >= cp.cpCount || !cp.isClassTag[cpIndex]) {
                return ERR_VTI_BAD_OBJECT_CP;
            }
            return pos + 3;
        }
        if (tag == 8) {
            if (pos + 3L > end) {
                return ERR_VTI_TRUNCATED;
            }
            final int newOffset = ClassConstantPool.readUnsignedShort(bytes, pos + 1);
            if (newOffset >= codeLength) {
                return ERR_VTI_BAD_UNINIT_OFFSET;
            }
            return pos + 3;
        }
        return ERR_VTI_BAD_TAG_BASE - tag;
    }

    private static String formatVtiError(final int frameIndex, final int numEntries, final int frameType, final int code) {
        final String prefix = "frame " + frameIndex + "/" + numEntries + " (type=" + frameType + ") ";
        if (code == ERR_VTI_TRUNCATED) {
            return prefix + "truncated in verification_type_info";
        }
        if (code == ERR_VTI_BAD_OBJECT_CP) {
            return prefix + "ITEM_Object references non-Class constant pool entry";
        }
        if (code == ERR_VTI_BAD_UNINIT_OFFSET) {
            return prefix + "ITEM_Uninitialized offset out of code bounds";
        }
        return prefix + "invalid verification_type_info tag " + (ERR_VTI_BAD_TAG_BASE - code);
    }

    private static int skipAttributes(final byte[] bytes, int pos, final int count) {
        for (int i = 0; i < count; i++) {
            if (pos + 6L > bytes.length) {
                return -1;
            }
            final long len = ClassConstantPool.readUnsignedInt(bytes, pos + 2);
            final long next = pos + 6L + len;
            if (next > bytes.length) {
                return -1;
            }
            pos = (int) next;
        }
        return pos;
    }

    private static String formatUtf8(final byte[] bytes, final ClassConstantPool cp, final int index) {
        final String decoded = cp.decodeUtf8(bytes, index);
        return decoded != null ? decoded : "#" + index;
    }

}
