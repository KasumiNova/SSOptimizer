package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.SingleValueConverter;
import com.thoughtworks.xstream.converters.basic.BooleanConverter;
import com.thoughtworks.xstream.converters.basic.ByteConverter;
import com.thoughtworks.xstream.converters.basic.DoubleConverter;
import com.thoughtworks.xstream.converters.basic.FloatConverter;
import com.thoughtworks.xstream.converters.basic.IntConverter;
import com.thoughtworks.xstream.converters.basic.LongConverter;
import com.thoughtworks.xstream.converters.basic.ShortConverter;
import com.thoughtworks.xstream.converters.basic.StringConverter;
import com.thoughtworks.xstream.mapper.Mapper;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamSingleValueConverterWrapperAccessor;

import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;

/** 序列化计划随 XStream flushCache 整体失效。 */
public final class XStreamMarshalPlan {
    public static final byte KIND_OBJECT = 0;
    public static final byte KIND_INT = 1;
    public static final byte KIND_LONG = 2;
    public static final byte KIND_FLOAT = 3;
    public static final byte KIND_DOUBLE = 4;
    public static final byte KIND_BOOLEAN = 5;
    public static final byte KIND_SHORT = 6;
    public static final byte KIND_BYTE = 7;
    public static final byte KIND_STRING = 8;

    public static final byte LEAF_UNRESOLVED = 0;
    public static final byte LEAF_FAST_STANDARD = 1;
    public static final byte LEAF_GENERAL = 2;

    public static final class AttrEntry {
        public final String fieldName;
        public final String attributeAlias;
        public final byte[] encodedAttrPrefix;
        public final SingleValueConverter converter;
        public final Field field;
        public final VarHandle varHandle;
        public final boolean isStatic;
        public final byte valueKind;
        public final boolean standardFastAttr;

        public AttrEntry(final String fieldName, final String attributeAlias,
                         final SingleValueConverter converter, final Field field) {
            this.fieldName = fieldName;
            this.attributeAlias = attributeAlias;
            this.encodedAttrPrefix = XmlUtf8NameCache.encodeAttrPrefix(attributeAlias);
            this.converter = converter;
            this.field = field;
            this.varHandle = XStreamFieldAccessHelper.resolveVarHandleOrNull(field);
            this.isStatic = Modifier.isStatic(field.getModifiers());
            this.valueKind = classifyFieldType(field.getType());
            this.standardFastAttr = this.varHandle != null
                    && !this.isStatic
                    && isStandardSingleValueConverter(this.valueKind, converter);
        }
    }

    public static final class ElemEntry {
        public final String fieldName;
        public final Class<?> type;
        public final Class<?> boxedType;
        public final Class<?> definedIn;
        public final Field field;
        public final VarHandle varHandle;
        public final boolean isStatic;
        public final byte valueKind;
        public final Field defaultField;
        public final Converter localConverter;
        public final String serializedMemberName;
        public final XmlUtf8NameCache.EncodedXmlName encodedName;
        public final Class<?> defaultType;
        public final String defaultTypeSerializedName;
        public final String definedInAttrValue;
        public Mapper.ImplicitCollectionMapping implicitMapping;

        public volatile Converter cachedDefaultConverter;
        public volatile int cachedConverterVersion = Integer.MIN_VALUE;
        public volatile byte leafFastState = LEAF_UNRESOLVED;

        public ElemEntry(final String fieldName, final Class<?> type, final Class<?> definedIn,
                         final Field field, final Field defaultField, final Converter localConverter,
                         final String serializedMemberName, final Class<?> defaultType,
                         final String defaultTypeSerializedName, final String definedInAttrValue,
                         final Mapper.ImplicitCollectionMapping implicitMapping) {
            this.fieldName = fieldName;
            this.type = type;
            this.boxedType = boxIfPrimitive(type);
            this.definedIn = definedIn;
            this.field = field;
            this.varHandle = XStreamFieldAccessHelper.resolveVarHandleOrNull(field);
            this.isStatic = Modifier.isStatic(field.getModifiers());
            this.valueKind = classifyFieldType(field.getType());
            this.defaultField = defaultField;
            this.localConverter = localConverter;
            this.serializedMemberName = serializedMemberName;
            this.encodedName = XmlUtf8NameCache.encode(serializedMemberName);
            this.defaultType = defaultType;
            this.defaultTypeSerializedName = defaultTypeSerializedName;
            this.definedInAttrValue = definedInAttrValue;
            this.implicitMapping = implicitMapping;
        }

        public boolean isEligibleForFastLeaf() {
            return varHandle != null
                    && !isStatic
                    && valueKind != KIND_OBJECT
                    && localConverter == null
                    && implicitMapping == null
                    && definedInAttrValue == null
                    && defaultType == boxedType;
        }
    }

    public final AttrEntry[] attrEntries;
    public final ElemEntry[] elemEntries;
    public final String classAttrName;
    public final byte[] encodedClassAttrPrefix;
    public final String definedInAttrName;
    public final byte[] encodedDefinedInAttrPrefix;
    public final String nullTypeName;
    public final XmlUtf8NameCache.EncodedXmlName encodedNullTypeName;
    public final Set<String> dupAttrFieldNames;

    public XStreamMarshalPlan(final List<AttrEntry> attrEntries, final List<ElemEntry> elemEntries,
                              final String classAttrName, final String definedInAttrName,
                              final String nullTypeName, final Set<String> dupAttrFieldNames) {
        this.attrEntries = attrEntries.toArray(new AttrEntry[0]);
        this.elemEntries = elemEntries.toArray(new ElemEntry[0]);
        this.classAttrName = classAttrName;
        this.encodedClassAttrPrefix = classAttrName != null ? XmlUtf8NameCache.encodeAttrPrefix(classAttrName) : null;
        this.definedInAttrName = definedInAttrName;
        this.encodedDefinedInAttrPrefix = definedInAttrName != null ? XmlUtf8NameCache.encodeAttrPrefix(definedInAttrName) : null;
        this.nullTypeName = nullTypeName;
        this.encodedNullTypeName = nullTypeName != null ? XmlUtf8NameCache.encode(nullTypeName) : null;
        this.dupAttrFieldNames = dupAttrFieldNames;
    }

    public static byte classifyFieldType(final Class<?> fieldType) {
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
        if (type == int.class) return Integer.class;
        if (type == float.class) return Float.class;
        if (type == boolean.class) return Boolean.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return type;
    }

    public static boolean isStandardSingleValueConverter(final byte valueKind, final Object converter) {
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
}
