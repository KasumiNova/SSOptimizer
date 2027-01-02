package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.mapper.Mapper;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 随 XStream flushCache 整体失效。
 */
public final class XStreamUnmarshalPlan {

    public enum Kind {
        FIELD,
        UNCHECKED,
        ITEM,
        UNKNOWN,
        IMPLICIT
    }

    public final Kind   kind;
    public final String fieldName;
    public final byte   valueKind;
    public final int    fieldSlot;

    public final @Nullable Field     field;
    public final @Nullable VarHandle writableVarHandle;
    public final @Nullable Class<?>  boxedType;
    public final @Nullable Class<?>  defaultType;
    public final @Nullable Converter localConverter;
    public final @Nullable Class<?>  itemType;
    public final @Nullable Class<?>  nodeClass;
    public final @Nullable String    nodeImplicitFieldName;

    public final Mapper.@Nullable ImplicitCollectionMapping implicitMapping;

    public volatile @Nullable Converter cachedDefaultConverter;

    public volatile int  cachedConverterVersion = Integer.MIN_VALUE;
    public volatile byte leafFastState          = PrimitiveFieldCodec.LEAF_UNRESOLVED;

    private XStreamUnmarshalPlan(final Kind kind,
                                 final String fieldName,
                                 final @Nullable Field field,
                                 final int fieldSlot,
                                 final @Nullable Class<?> defaultType,
                                 final @Nullable Converter localConverter,
                                 final @Nullable Class<?> itemType,
                                 final @Nullable Class<?> nodeClass,
                                 final @Nullable String nodeImplicitFieldName,
                                 final Mapper.@Nullable ImplicitCollectionMapping implicitMapping) {
        this.kind = kind;
        this.fieldName = fieldName;
        this.field = field;
        this.fieldSlot = fieldSlot;
        this.defaultType = defaultType;
        this.localConverter = localConverter;
        this.itemType = itemType;
        this.nodeClass = nodeClass;
        this.nodeImplicitFieldName = nodeImplicitFieldName;
        this.implicitMapping = implicitMapping;
        if (field != null) {
            final int mods = field.getModifiers();
            this.writableVarHandle = (!Modifier.isFinal(mods) && !Modifier.isStatic(mods))
                    ? XStreamFieldAccessHelper.resolveVarHandleOrNull(field)
                    : null;
            this.valueKind = PrimitiveFieldCodec.classify(field.getType());
            this.boxedType = PrimitiveFieldCodec.boxIfPrimitive(field.getType());
        } else {
            this.writableVarHandle = null;
            this.valueKind = PrimitiveFieldCodec.KIND_OBJECT;
            this.boxedType = null;
        }
    }

    public boolean isEligibleForFastLeaf() {
        return writableVarHandle != null
                && valueKind != PrimitiveFieldCodec.KIND_OBJECT
                && localConverter == null
                && defaultType == boxedType;
    }

    public static XStreamUnmarshalPlan field(final String fieldName, final Field field,
                                             final int fieldSlot,
                                             final Class<?> defaultType, final @Nullable Converter localConverter) {
        return new XStreamUnmarshalPlan(Kind.FIELD, fieldName, field, fieldSlot, defaultType, localConverter,
                null, null, null, null);
    }

    public static XStreamUnmarshalPlan unchecked(final String fieldName) {
        return new XStreamUnmarshalPlan(Kind.UNCHECKED, fieldName, null, -1, null, null, null, null, null, null);
    }

    public static XStreamUnmarshalPlan item(final String fieldName, final Class<?> itemType) {
        return new XStreamUnmarshalPlan(Kind.ITEM, fieldName, null, -1, null, null, itemType, null, null, null);
    }

    public static XStreamUnmarshalPlan unknown(final String fieldName, final @Nullable Class<?> nodeClass,
                                               final @Nullable String nodeImplicitFieldName) {
        return new XStreamUnmarshalPlan(Kind.UNKNOWN, fieldName, null, -1, null, null, null,
                nodeClass, nodeImplicitFieldName, null);
    }

    public static XStreamUnmarshalPlan implicit(final String fieldName,
                                                final Mapper.ImplicitCollectionMapping implicitMapping) {
        return new XStreamUnmarshalPlan(Kind.IMPLICIT, fieldName, null, -1, null, null, null, null, null,
                implicitMapping);
    }

}
