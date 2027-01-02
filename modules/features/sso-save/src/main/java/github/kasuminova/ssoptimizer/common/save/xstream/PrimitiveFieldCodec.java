package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.SingleValueConverter;
import com.thoughtworks.xstream.converters.basic.BooleanConverter;
import com.thoughtworks.xstream.converters.basic.ByteConverter;
import com.thoughtworks.xstream.converters.basic.DoubleConverter;
import com.thoughtworks.xstream.converters.basic.FloatConverter;
import com.thoughtworks.xstream.converters.basic.IntConverter;
import com.thoughtworks.xstream.converters.basic.LongConverter;
import com.thoughtworks.xstream.converters.basic.ShortConverter;
import com.thoughtworks.xstream.converters.basic.StringConverter;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlReader;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlWriter;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamSingleValueConverterWrapperAccessor;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.VarHandle;

public final class PrimitiveFieldCodec {

    public static final byte KIND_OBJECT  = 0;
    public static final byte KIND_INT     = 1;
    public static final byte KIND_LONG    = 2;
    public static final byte KIND_FLOAT   = 3;
    public static final byte KIND_DOUBLE  = 4;
    public static final byte KIND_BOOLEAN = 5;
    public static final byte KIND_SHORT   = 6;
    public static final byte KIND_BYTE    = 7;
    public static final byte KIND_STRING  = 8;

    public static final byte LEAF_UNRESOLVED    = 0;
    public static final byte LEAF_FAST_STANDARD = 1;
    public static final byte LEAF_GENERAL       = 2;

    private PrimitiveFieldCodec() {
    }

    public static byte classify(final Class<?> fieldType) {
        if (fieldType == int.class) {
            return KIND_INT;
        }
        if (fieldType == float.class) {
            return KIND_FLOAT;
        }
        if (fieldType == boolean.class) {
            return KIND_BOOLEAN;
        }
        if (fieldType == long.class) {
            return KIND_LONG;
        }
        if (fieldType == double.class) {
            return KIND_DOUBLE;
        }
        if (fieldType == short.class) {
            return KIND_SHORT;
        }
        if (fieldType == byte.class) {
            return KIND_BYTE;
        }
        if (fieldType == String.class) {
            return KIND_STRING;
        }
        return KIND_OBJECT;
    }

    public static Class<?> boxIfPrimitive(final Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == char.class) {
            return Character.class;
        }
        return type;
    }

    public static boolean isStandardSingleValueConverter(final byte valueKind, final @Nullable Object converter) {
        if (converter == null) {
            return false;
        }
        final Object unwrapped = converter instanceof XStreamSingleValueConverterWrapperAccessor wrapper
                ? wrapper.ssoptimizer$getWrapped()
                : converter;
        if (unwrapped == null) {
            return false;
        }
        final Class<?> c = unwrapped.getClass();
        return switch (valueKind) {
            case KIND_INT -> c == IntConverter.class;
            case KIND_LONG -> c == LongConverter.class;
            case KIND_FLOAT -> c == FloatConverter.class;
            case KIND_DOUBLE -> c == DoubleConverter.class;
            case KIND_SHORT -> c == ShortConverter.class;
            case KIND_BYTE -> c == ByteConverter.class;
            case KIND_STRING -> c == StringConverter.class;
            case KIND_BOOLEAN -> c == BooleanConverter.class
                    && "true".equals(((SingleValueConverter) unwrapped).toString(Boolean.TRUE))
                    && "false".equals(((SingleValueConverter) unwrapped).toString(Boolean.FALSE));
            default -> false;
        };
    }

    public static boolean isSimpleDecimalOrBool(final byte valueKind, final @Nullable String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        if (valueKind == KIND_FLOAT || valueKind == KIND_DOUBLE || valueKind == KIND_BOOLEAN) {
            return true;
        }
        final int start = (s.charAt(0) == '-' || s.charAt(0) == '+') ? 1 : 0;
        if (start >= s.length()) {
            return false;
        }
        final char first = s.charAt(start);
        if (first == '#' || (first == '0' && start + 1 < s.length())) {
            return false;
        }
        return first >= '0' && first <= '9';
    }

    public static void writeAttributeFromString(final byte valueKind,
                                                final VarHandle handle,
                                                final Object target,
                                                final String rawVal) {
        switch (valueKind) {
            case KIND_INT -> handle.set(target, Integer.parseInt(rawVal));
            case KIND_FLOAT -> handle.set(target, Float.parseFloat(rawVal));
            case KIND_BOOLEAN -> handle.set(target, "true".equalsIgnoreCase(rawVal));
            case KIND_LONG -> handle.set(target, Long.parseLong(rawVal));
            case KIND_DOUBLE -> handle.set(target, Double.parseDouble(rawVal));
            case KIND_SHORT -> handle.set(target, Short.parseShort(rawVal));
            case KIND_BYTE -> handle.set(target, Byte.parseByte(rawVal));
            default -> throw new IllegalStateException("Unexpected primitive kind: " + valueKind);
        }
    }

    public static boolean readLeafIntoField(final byte valueKind,
                                            final VarHandle handle,
                                            final Object target,
                                            final FastUtf8XmlReader reader) {
        switch (valueKind) {
            case KIND_INT -> {
                handle.set(target, reader.getValueAsInt());
                return true;
            }
            case KIND_FLOAT -> {
                handle.set(target, reader.getValueAsFloat());
                return true;
            }
            case KIND_BOOLEAN -> {
                handle.set(target, reader.getValueAsBoolean());
                return true;
            }
            case KIND_LONG -> {
                handle.set(target, reader.getValueAsLong());
                return true;
            }
            case KIND_DOUBLE -> {
                handle.set(target, reader.getValueAsDouble());
                return true;
            }
            case KIND_SHORT -> {
                final int v = reader.getValueAsInt();
                if (v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
                    throw new NumberFormatException("Value out of range for short: " + v);
                }
                handle.set(target, (short) v);
                return true;
            }
            case KIND_BYTE -> {
                final int v = reader.getValueAsInt();
                if (v < Byte.MIN_VALUE || v > Byte.MAX_VALUE) {
                    throw new NumberFormatException("Value out of range for byte: " + v);
                }
                handle.set(target, (byte) v);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    public static boolean writeAttribute(final byte valueKind,
                                         final VarHandle handle,
                                         final Object source,
                                         final byte[] encodedAttrPrefix,
                                         final FastUtf8XmlWriter writer) {
        switch (valueKind) {
            case KIND_INT -> {
                writer.addEncodedIntAttribute(encodedAttrPrefix, (int) handle.get(source));
                return true;
            }
            case KIND_FLOAT -> {
                writer.addEncodedFloatAttribute(encodedAttrPrefix, (float) handle.get(source));
                return true;
            }
            case KIND_BOOLEAN -> {
                writer.addEncodedBooleanAttribute(encodedAttrPrefix, (boolean) handle.get(source));
                return true;
            }
            case KIND_LONG -> {
                writer.addEncodedLongAttribute(encodedAttrPrefix, (long) handle.get(source));
                return true;
            }
            case KIND_DOUBLE -> {
                writer.addEncodedDoubleAttribute(encodedAttrPrefix, (double) handle.get(source));
                return true;
            }
            case KIND_SHORT -> {
                writer.addEncodedIntAttribute(encodedAttrPrefix, (short) handle.get(source));
                return true;
            }
            case KIND_BYTE -> {
                writer.addEncodedIntAttribute(encodedAttrPrefix, (byte) handle.get(source));
                return true;
            }
            case KIND_STRING -> {
                final String str = (String) handle.get(source);
                if (str != null) {
                    writer.addEncodedAttribute(encodedAttrPrefix, str);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    public static boolean writeLeaf(final byte valueKind,
                                    final VarHandle handle,
                                    final Object source,
                                    final XmlUtf8NameCache.EncodedXmlName encodedName,
                                    final FastUtf8XmlWriter writer) {
        switch (valueKind) {
            case KIND_INT -> {
                writer.writeEncodedLeafInt(encodedName, (int) handle.get(source));
                return true;
            }
            case KIND_FLOAT -> {
                writer.writeEncodedLeafFloat(encodedName, (float) handle.get(source));
                return true;
            }
            case KIND_BOOLEAN -> {
                writer.writeEncodedLeafBoolean(encodedName, (boolean) handle.get(source));
                return true;
            }
            case KIND_LONG -> {
                writer.writeEncodedLeafLong(encodedName, (long) handle.get(source));
                return true;
            }
            case KIND_DOUBLE -> {
                writer.writeEncodedLeafDouble(encodedName, (double) handle.get(source));
                return true;
            }
            case KIND_SHORT -> {
                writer.writeEncodedLeafInt(encodedName, (short) handle.get(source));
                return true;
            }
            case KIND_BYTE -> {
                writer.writeEncodedLeafInt(encodedName, (byte) handle.get(source));
                return true;
            }
            case KIND_STRING -> {
                final String str = (String) handle.get(source);
                if (str != null) {
                    writer.writeEncodedLeafString(encodedName, str);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

}
