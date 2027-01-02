package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.SingleValueConverter;
import com.thoughtworks.xstream.mapper.Mapper;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;

/**
 * 随 XStream flushCache 整体失效。
 */
public final class XStreamMarshalPlan {

    public static final class AttrEntry {

        public final String  fieldName;
        public final String  attributeAlias;
        public final byte[]  encodedAttrPrefix;
        public final Field   field;
        public final boolean isStatic;
        public final byte    valueKind;
        public final boolean standardFastAttr;

        public final @Nullable VarHandle varHandle;

        public final SingleValueConverter converter;

        public AttrEntry(final String fieldName, final String attributeAlias,
                         final SingleValueConverter converter, final Field field) {
            this.fieldName = fieldName;
            this.attributeAlias = attributeAlias;
            this.encodedAttrPrefix = XmlUtf8NameCache.encodeAttrPrefix(attributeAlias);
            this.converter = converter;
            this.field = field;
            this.varHandle = XStreamFieldAccessHelper.resolveVarHandleOrNull(field);
            this.isStatic = Modifier.isStatic(field.getModifiers());
            this.valueKind = PrimitiveFieldCodec.classify(field.getType());
            this.standardFastAttr = this.varHandle != null
                    && !this.isStatic
                    && PrimitiveFieldCodec.isStandardSingleValueConverter(this.valueKind, converter);
        }

    }

    public static final class ElemEntry {

        public final String   fieldName;
        public final Class<?> type;
        public final Class<?> boxedType;
        public final Class<?> definedIn;
        public final Field    field;
        public final boolean  isStatic;
        public final byte     valueKind;
        public final Field    defaultField;
        public final String   serializedMemberName;

        public final @Nullable VarHandle varHandle;
        public final @Nullable Converter localConverter;

        public final XmlUtf8NameCache.EncodedXmlName encodedName;

        public final Class<?> defaultType;

        public final @Nullable String defaultTypeSerializedName;
        public final @Nullable String definedInAttrValue;

        public Mapper.@Nullable ImplicitCollectionMapping implicitMapping;

        public volatile @Nullable Converter cachedDefaultConverter;

        public volatile int  cachedConverterVersion = Integer.MIN_VALUE;
        public volatile byte leafFastState          = PrimitiveFieldCodec.LEAF_UNRESOLVED;

        public ElemEntry(final String fieldName, final Class<?> type, final Class<?> definedIn,
                         final Field field, final Field defaultField, final @Nullable Converter localConverter,
                         final String serializedMemberName, final Class<?> defaultType,
                         final @Nullable String defaultTypeSerializedName, final @Nullable String definedInAttrValue,
                         final Mapper.@Nullable ImplicitCollectionMapping implicitMapping) {
            this.fieldName = fieldName;
            this.type = type;
            this.boxedType = PrimitiveFieldCodec.boxIfPrimitive(type);
            this.definedIn = definedIn;
            this.field = field;
            this.varHandle = XStreamFieldAccessHelper.resolveVarHandleOrNull(field);
            this.isStatic = Modifier.isStatic(field.getModifiers());
            this.valueKind = PrimitiveFieldCodec.classify(field.getType());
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
                    && valueKind != PrimitiveFieldCodec.KIND_OBJECT
                    && localConverter == null
                    && implicitMapping == null
                    && definedInAttrValue == null
                    && defaultType == boxedType;
        }

    }

    public final AttrEntry[] attrEntries;
    public final ElemEntry[] elemEntries;

    public final @Nullable String  classAttrName;
    public final byte @Nullable [] encodedClassAttrPrefix;
    public final @Nullable String  definedInAttrName;
    public final byte @Nullable [] encodedDefinedInAttrPrefix;
    public final @Nullable String  nullTypeName;

    public final XmlUtf8NameCache.@Nullable EncodedXmlName encodedNullTypeName;

    public final @Nullable Set<String> dupAttrFieldNames;

    public XStreamMarshalPlan(final List<AttrEntry> attrEntries, final List<ElemEntry> elemEntries,
                              final @Nullable String classAttrName, final @Nullable String definedInAttrName,
                              final @Nullable String nullTypeName, final @Nullable Set<String> dupAttrFieldNames) {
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

}
