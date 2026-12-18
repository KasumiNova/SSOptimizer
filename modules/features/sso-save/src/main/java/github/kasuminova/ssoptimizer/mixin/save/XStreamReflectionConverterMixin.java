package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConversionException;
import com.thoughtworks.xstream.converters.MarshallingContext;
import com.thoughtworks.xstream.converters.SingleValueConverter;
import com.thoughtworks.xstream.converters.UnmarshallingContext;
import com.thoughtworks.xstream.converters.reflection.AbstractReflectionConverter;
import com.thoughtworks.xstream.converters.reflection.ObjectAccessException;
import com.thoughtworks.xstream.converters.reflection.PureJavaReflectionProvider;
import com.thoughtworks.xstream.converters.reflection.ReflectionProvider;
import com.thoughtworks.xstream.core.ReferencingMarshallingContext;
import com.thoughtworks.xstream.core.util.ArrayIterator;
import com.thoughtworks.xstream.core.util.Fields;
import com.thoughtworks.xstream.core.util.HierarchicalStreams;
import com.thoughtworks.xstream.core.util.MemberDictionary;
import com.thoughtworks.xstream.core.util.Primitives;
import com.thoughtworks.xstream.io.ExtendedHierarchicalStreamWriterHelper;
import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.mapper.CannotResolveClassException;
import com.thoughtworks.xstream.mapper.Mapper;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlReader;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlWriter;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceMarshallerAccess;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceUnmarshallerAccess;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamClassUnmarshalPlan;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamImplicitState;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamMarshalPlan;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamUnmarshalPlan;
import github.kasuminova.ssoptimizer.common.save.xstream.XmlUtf8NameCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(targets = "com.thoughtworks.xstream.converters.reflection.AbstractReflectionConverter")
public abstract class XStreamReflectionConverterMixin {
    @Final
    @Shadow
    protected Mapper mapper;

    @Final
    @Shadow
    protected ReflectionProvider reflectionProvider;

    @Unique
    private final ConcurrentHashMap<Class<?>, XStreamClassUnmarshalPlan>
            ssoptimizer$unmarshalPlans = new ConcurrentHashMap<>();

    @Unique
    private PureJavaReflectionProvider ssoptimizer$pureJavaReflectionProvider;

    @Unique
    private final ConcurrentHashMap<Class<?>, XStreamMarshalPlan>
            ssoptimizer$marshalPlans = new ConcurrentHashMap<>();

    @Unique
    private final ConcurrentHashMap<Class<?>, String>
            ssoptimizer$serializedClassCache = new ConcurrentHashMap<>();

    @Shadow
    protected abstract boolean shouldUnmarshalField(Field field);

    @Shadow
    private Class<?> readDeclaringClass(final HierarchicalStreamReader reader) {
        throw new AssertionError("Shadow method was not transformed");
    }

    @Shadow
    private void handleUnknownField(final Class<?> classDefiningField, final String fieldName,
                                    final Class<?> resultType, final String originalNodeName) {
        throw new AssertionError("Shadow method was not transformed");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Overwrite(remap = false)
    public Object doUnmarshal(final Object result, final HierarchicalStreamReader reader,
                              final UnmarshallingContext context) {
        final Class<?> resultType = result.getClass();
        final XStreamClassUnmarshalPlan classPlan = ssoptimizer$plansFor(resultType);
        long seenMask = 0L;
        BitSet extraSeen = null;

        final int attrCount = reader.getAttributeCount();
        for (int i = 0; i < attrCount; i++) {
            final String attrAlias = reader.getAttributeName(i);
            XStreamClassUnmarshalPlan.AttrPlan attrPlan = classPlan.getAttrPlan(attrAlias);
            if (attrPlan == null) {
                attrPlan = classPlan.putAttrPlanIfAbsent(attrAlias, ssoptimizer$resolveAttrPlan(resultType, attrAlias, classPlan));
            }
            if (attrPlan.isSkip()) {
                continue;
            }
            final String rawAttrVal = reader.getAttribute(i);
            final int slot = attrPlan.fieldSlot;
            if (attrPlan.standardFastAttr && attrPlan.valueKind != XStreamMarshalPlan.KIND_STRING
                    && ssoptimizer$isSimpleDecimalOrBool(attrPlan.valueKind, rawAttrVal)) {
                if (slot < 64) {
                    final long bit = 1L << slot;
                    if ((seenMask & bit) != 0L) {
                        throw new AbstractReflectionConverter.DuplicateFieldException(attrPlan.attrName);
                    }
                    seenMask |= bit;
                } else {
                    if (extraSeen == null) {
                        extraSeen = new BitSet(slot + 16);
                    }
                    if (extraSeen.get(slot)) {
                        throw new AbstractReflectionConverter.DuplicateFieldException(attrPlan.attrName);
                    }
                    extraSeen.set(slot);
                }
                ssoptimizer$writeFastPrimitiveAttr(attrPlan, result, rawAttrVal);
                continue;
            }
            final Object value = attrPlan.converter.fromString(rawAttrVal);
            if (value != null && !attrPlan.targetBoxedType.isAssignableFrom(value.getClass())) {
                final ConversionException exception = new ConversionException("Cannot convert type");
                exception.add("source-type", value.getClass().getName());
                exception.add("target-type", attrPlan.targetBoxedType.getName());
                throw exception;
            }
            if (slot < 64) {
                final long bit = 1L << slot;
                if ((seenMask & bit) != 0L) {
                    throw new AbstractReflectionConverter.DuplicateFieldException(attrPlan.attrName);
                }
                seenMask |= bit;
            } else {
                if (extraSeen == null) {
                    extraSeen = new BitSet(slot + 16);
                }
                if (extraSeen.get(slot)) {
                    throw new AbstractReflectionConverter.DuplicateFieldException(attrPlan.attrName);
                }
                extraSeen.set(slot);
            }
            if (attrPlan.writableVarHandle != null) {
                attrPlan.writableVarHandle.set(result, value);
            } else {
                reflectionProvider.writeField(result, attrPlan.attrName, value, attrPlan.field.getDeclaringClass());
            }
        }

        final FastUtf8XmlReader fastReader = reader instanceof FastUtf8XmlReader fr ? fr : null;
        final FastReferenceUnmarshallerAccess fastCtx =
                context instanceof FastReferenceUnmarshallerAccess fc ? fc : null;
        final int converterVersion = fastCtx != null ? fastCtx.ssoptimizer$converterVersion() : 0;

        Map<XStreamImplicitState.Location, Collection<Object>> implicitCollectionsForCurrentObject = null;
        while (reader.hasMoreChildren()) {
            reader.moveDown();
            final String originalNodeName = reader.getNodeName();
            final Class<?> explicitDeclaringClass = readDeclaringClass(reader);
            final Class<?> fieldDeclaringClass =
                    explicitDeclaringClass == null ? resultType : explicitDeclaringClass;

            Object value;
            Class<?> type = null;
            Field field = null;
            java.lang.invoke.VarHandle writableHandle = null;
            int fieldSlot = -1;
            String fieldName;
            String implicitFieldName = null;

            if (explicitDeclaringClass == null) {
                XStreamUnmarshalPlan plan = classPlan.getElemPlan(originalNodeName);
                if (plan == null) {
                    plan = classPlan.putElemPlanIfAbsent(originalNodeName,
                            ssoptimizer$resolvePlan(resultType, originalNodeName, classPlan));
                }
                fieldName = plan.fieldName;
                switch (plan.kind) {
                    case FIELD: {
                        field = plan.field;
                        writableHandle = plan.writableVarHandle;
                        fieldSlot = plan.fieldSlot;
                        final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                        if (classAttribute == null && fastReader != null && fastCtx != null
                                && plan.isEligibleForFastLeaf()
                                && plan.valueKind != XStreamMarshalPlan.KIND_STRING
                                && ssoptimizer$tryReadFastPrimitiveLeaf(plan, result, fastReader, fastCtx, converterVersion)) {
                            if (fieldSlot < 64) {
                                final long bit = 1L << fieldSlot;
                                if ((seenMask & bit) != 0L) {
                                    throw new AbstractReflectionConverter.DuplicateFieldException(fieldName);
                                }
                                seenMask |= bit;
                            } else {
                                if (extraSeen == null) {
                                    extraSeen = new BitSet(fieldSlot + 16);
                                }
                                if (extraSeen.get(fieldSlot)) {
                                    throw new AbstractReflectionConverter.DuplicateFieldException(fieldName);
                                }
                                extraSeen.set(fieldSlot);
                            }
                            reader.moveUp();
                            continue;
                        }
                        type = classAttribute != null ? mapper.realClass(classAttribute) : plan.defaultType;
                        if (plan.localConverter == null && classAttribute == null && fastCtx != null) {
                            final int cachedVersion = plan.cachedConverterVersion;
                            Converter conv = plan.cachedDefaultConverter;
                            if (cachedVersion != converterVersion || conv == null) {
                                conv = fastCtx.ssoptimizer$converterLookup().lookupConverterForType(type);
                                plan.cachedDefaultConverter = conv;
                                plan.cachedConverterVersion = converterVersion;
                            }
                            value = fastCtx.ssoptimizer$convertKnown(result, type, conv);
                        } else {
                            value = context.convertAnother(result, type, plan.localConverter);
                        }
                        final Class<?> definedType = field.getType();
                        if (!definedType.isPrimitive()) {
                            type = definedType;
                        }
                        break;
                    }
                    case UNCHECKED: {
                        value = null;
                        break;
                    }
                    case ITEM: {
                        final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                        type = classAttribute != null ? mapper.realClass(classAttribute) : plan.itemType;
                        value = context.convertAnother(result, type);
                        break;
                    }
                    case UNKNOWN: {
                        type = plan.nodeClass;
                        implicitFieldName = plan.nodeImplicitFieldName;
                        if (type == null || implicitFieldName == null) {
                            handleUnknownField(null, plan.fieldName, resultType, originalNodeName);
                            type = null;
                        }
                        if (type == null) {
                            value = null;
                        } else if (Map.Entry.class.equals(type)) {
                            reader.moveDown();
                            final Object key =
                                    context.convertAnother(result, HierarchicalStreams.readClassType(reader, mapper));
                            reader.moveUp();
                            reader.moveDown();
                            final Object v =
                                    context.convertAnother(result, HierarchicalStreams.readClassType(reader, mapper));
                            reader.moveUp();
                            value = Collections.singletonMap(key, v).entrySet().iterator().next();
                        } else {
                            value = context.convertAnother(result, type);
                        }
                        break;
                    }
                    case IMPLICIT: {
                        implicitFieldName = plan.implicitMapping.getFieldName();
                        type = plan.implicitMapping.getItemType();
                        if (type == null) {
                            final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                            type = mapper.realClass(classAttribute != null ? classAttribute : originalNodeName);
                        }
                        value = context.convertAnother(result, type);
                        break;
                    }
                    default:
                        throw new IllegalStateException("Unknown unmarshal plan kind: " + plan.kind);
                }
            } else {
                fieldName = mapper.realMember(fieldDeclaringClass, originalNodeName);
                final Mapper.ImplicitCollectionMapping implicitCollectionMapping =
                        mapper.getImplicitCollectionDefForFieldName(fieldDeclaringClass, fieldName);
                if (implicitCollectionMapping == null) {
                    field = reflectionProvider.getFieldOrNull(fieldDeclaringClass, fieldName);
                    if (field == null) {
                        final Class<?> itemType = mapper.getItemTypeForItemFieldName(fieldDeclaringClass, fieldName);
                        if (itemType != null) {
                            final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                            type = classAttribute != null ? mapper.realClass(classAttribute) : itemType;
                        } else {
                            try {
                                type = mapper.realClass(originalNodeName);
                                implicitFieldName = mapper.getFieldNameForItemTypeAndName(
                                        fieldDeclaringClass, type, originalNodeName);
                            } catch (final CannotResolveClassException ignored) {
                            }
                            if (type == null || implicitFieldName == null) {
                                handleUnknownField(explicitDeclaringClass, fieldName,
                                        fieldDeclaringClass, originalNodeName);
                                type = null;
                            }
                        }
                        if (type == null) {
                            value = null;
                        } else if (Map.Entry.class.equals(type)) {
                            reader.moveDown();
                            final Object key =
                                    context.convertAnother(result, HierarchicalStreams.readClassType(reader, mapper));
                            reader.moveUp();
                            reader.moveDown();
                            final Object v =
                                    context.convertAnother(result, HierarchicalStreams.readClassType(reader, mapper));
                            reader.moveUp();
                            value = Collections.singletonMap(key, v).entrySet().iterator().next();
                        } else {
                            value = context.convertAnother(result, type);
                        }
                    } else {
                        if (shouldUnmarshalField(field)
                                && mapper.shouldSerializeMember(field.getDeclaringClass(), fieldName)) {
                            fieldSlot = classPlan.slotForField(field);
                            final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                            type = classAttribute != null
                                    ? mapper.realClass(classAttribute)
                                    : mapper.defaultImplementationOf(field.getType());
                            value = context.convertAnother(result, type,
                                    mapper.getLocalConverter(field.getDeclaringClass(), field.getName()));
                            final Class<?> definedType = field.getType();
                            if (!definedType.isPrimitive()) {
                                type = definedType;
                            }
                        } else {
                            field = null;
                            value = null;
                        }
                    }
                } else {
                    implicitFieldName = implicitCollectionMapping.getFieldName();
                    type = implicitCollectionMapping.getItemType();
                    if (type == null) {
                        final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                        type = mapper.realClass(classAttribute != null ? classAttribute : originalNodeName);
                    }
                    value = context.convertAnother(result, type);
                }
            }

            if (value != null && !type.isAssignableFrom(value.getClass())) {
                throw new ConversionException(
                        "Cannot convert type " + value.getClass().getName() + " to type " + type.getName());
            }
            if (field != null) {
                if (writableHandle != null) {
                    writableHandle.set(result, value);
                } else {
                    reflectionProvider.writeField(result, fieldName, value, field.getDeclaringClass());
                }
                if (fieldSlot < 64) {
                    final long bit = 1L << fieldSlot;
                    if ((seenMask & bit) != 0L) {
                        throw new AbstractReflectionConverter.DuplicateFieldException(fieldName);
                    }
                    seenMask |= bit;
                } else {
                    if (extraSeen == null) {
                        extraSeen = new BitSet(fieldSlot + 16);
                    }
                    if (extraSeen.get(fieldSlot)) {
                        throw new AbstractReflectionConverter.DuplicateFieldException(fieldName);
                    }
                    extraSeen.set(fieldSlot);
                }
            } else if (type != null) {
                if (implicitFieldName == null) {
                    implicitFieldName = mapper.getFieldNameForItemTypeAndName(fieldDeclaringClass,
                            value != null ? value.getClass() : Mapper.Null.class, originalNodeName);
                }
                if (implicitCollectionsForCurrentObject == null) {
                    implicitCollectionsForCurrentObject = new HashMap<>();
                }
                ssoptimizer$writeValueToImplicitCollection(value, implicitCollectionsForCurrentObject, result,
                        new XStreamImplicitState.Location(implicitFieldName, fieldDeclaringClass));
            }
            reader.moveUp();
        }

        if (implicitCollectionsForCurrentObject != null) {
            for (final Map.Entry<XStreamImplicitState.Location, Collection<Object>> entry
                    : implicitCollectionsForCurrentObject.entrySet()) {
                final Object collected = entry.getValue();
                if (!(collected instanceof XStreamImplicitState.ArrayCollector)) {
                    continue;
                }
                final Object array = ((XStreamImplicitState.ArrayCollector) collected).toPhysicalArray();
                final XStreamImplicitState.Location location = entry.getKey();
                final Field arrayField = reflectionProvider.getFieldOrNull(location.definedIn, location.fieldName);
                reflectionProvider.writeField(result, location.fieldName, array,
                        arrayField != null ? arrayField.getDeclaringClass() : null);
            }
        }
        return result;
    }

    @Unique
    private static boolean ssoptimizer$isSimpleDecimalOrBool(final byte valueKind, final String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        if (valueKind == XStreamMarshalPlan.KIND_FLOAT || valueKind == XStreamMarshalPlan.KIND_DOUBLE
                || valueKind == XStreamMarshalPlan.KIND_BOOLEAN) {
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

    @Unique
    private static void ssoptimizer$writeFastPrimitiveAttr(final XStreamClassUnmarshalPlan.AttrPlan attrPlan,
                                                           final Object result,
                                                           final String rawVal) {
        switch (attrPlan.valueKind) {
            case XStreamMarshalPlan.KIND_INT -> attrPlan.writableVarHandle.set(result, Integer.parseInt(rawVal));
            case XStreamMarshalPlan.KIND_FLOAT -> attrPlan.writableVarHandle.set(result, Float.parseFloat(rawVal));
            case XStreamMarshalPlan.KIND_BOOLEAN -> attrPlan.writableVarHandle.set(result, "true".equalsIgnoreCase(rawVal));
            case XStreamMarshalPlan.KIND_LONG -> attrPlan.writableVarHandle.set(result, Long.parseLong(rawVal));
            case XStreamMarshalPlan.KIND_DOUBLE -> attrPlan.writableVarHandle.set(result, Double.parseDouble(rawVal));
            case XStreamMarshalPlan.KIND_SHORT -> attrPlan.writableVarHandle.set(result, Short.parseShort(rawVal));
            case XStreamMarshalPlan.KIND_BYTE -> attrPlan.writableVarHandle.set(result, Byte.parseByte(rawVal));
            default -> throw new IllegalStateException("Unexpected primitive kind: " + attrPlan.valueKind);
        }
    }

    @Unique
    private static boolean ssoptimizer$tryReadFastPrimitiveLeaf(final XStreamUnmarshalPlan plan,
                                                                final Object result,
                                                                final FastUtf8XmlReader fastReader,
                                                                final FastReferenceUnmarshallerAccess fastCtx,
                                                                final int converterVersion) {
        final int cachedVersion = plan.cachedConverterVersion;
        byte state = plan.leafFastState;
        if (cachedVersion != converterVersion || state == XStreamMarshalPlan.LEAF_UNRESOLVED) {
            final Converter conv = fastCtx.ssoptimizer$converterLookup().lookupConverterForType(plan.boxedType);
            plan.cachedDefaultConverter = conv;
            state = !fastCtx.ssoptimizer$isReferenceable(plan.boxedType)
                    && XStreamMarshalPlan.isStandardSingleValueConverter(plan.valueKind, conv)
                    ? XStreamMarshalPlan.LEAF_FAST_STANDARD
                    : XStreamMarshalPlan.LEAF_GENERAL;
            plan.leafFastState = state;
            plan.cachedConverterVersion = converterVersion;
        }
        if (state != XStreamMarshalPlan.LEAF_FAST_STANDARD) {
            return false;
        }
        final String refAlias = fastCtx.ssoptimizer$refAttrAlias();
        if (refAlias != null && fastReader.getAttribute(refAlias) != null) {
            return false;
        }
        switch (plan.valueKind) {
            case XStreamMarshalPlan.KIND_INT -> {
                plan.writableVarHandle.set(result, fastReader.getValueAsInt());
                return true;
            }
            case XStreamMarshalPlan.KIND_FLOAT -> {
                plan.writableVarHandle.set(result, fastReader.getValueAsFloat());
                return true;
            }
            case XStreamMarshalPlan.KIND_BOOLEAN -> {
                plan.writableVarHandle.set(result, fastReader.getValueAsBoolean());
                return true;
            }
            case XStreamMarshalPlan.KIND_LONG -> {
                plan.writableVarHandle.set(result, fastReader.getValueAsLong());
                return true;
            }
            case XStreamMarshalPlan.KIND_DOUBLE -> {
                plan.writableVarHandle.set(result, fastReader.getValueAsDouble());
                return true;
            }
            case XStreamMarshalPlan.KIND_SHORT -> {
                final int v = fastReader.getValueAsInt();
                if (v < Short.MIN_VALUE || v > Short.MAX_VALUE) {
                    throw new NumberFormatException("Value out of range for short: " + v);
                }
                plan.writableVarHandle.set(result, (short) v);
                return true;
            }
            case XStreamMarshalPlan.KIND_BYTE -> {
                final int v = fastReader.getValueAsInt();
                if (v < Byte.MIN_VALUE || v > Byte.MAX_VALUE) {
                    throw new NumberFormatException("Value out of range for byte: " + v);
                }
                plan.writableVarHandle.set(result, (byte) v);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @Inject(method = "flushCache", at = @At("HEAD"), remap = false)
    private void ssoptimizer$clearUnmarshalPlansOnFlush(final CallbackInfo ci) {
        ssoptimizer$unmarshalPlans.clear();
        ssoptimizer$marshalPlans.clear();
        ssoptimizer$serializedClassCache.clear();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Overwrite(remap = false)
    protected void doMarshal(final Object source, final HierarchicalStreamWriter writer,
                             final MarshallingContext context) {
        final Class<?> sourceType = source.getClass();
        XStreamMarshalPlan plan = ssoptimizer$marshalPlans.get(sourceType);
        if (plan == null) {
            plan = ssoptimizer$buildMarshalPlan(sourceType, source);
            final XStreamMarshalPlan existing = ssoptimizer$marshalPlans.putIfAbsent(sourceType, plan);
            if (existing != null) {
                plan = existing;
            }
        }

        final FastUtf8XmlWriter fastWriter = writer instanceof FastUtf8XmlWriter fw ? fw : null;
        final FastReferenceMarshallerAccess fastCtx =
                context instanceof FastReferenceMarshallerAccess fc ? fc : null;

        final XStreamMarshalPlan.AttrEntry[] attrEntries = plan.attrEntries;
        if (attrEntries.length > 0) {
            if (plan.dupAttrFieldNames == null && fastWriter != null) {
                for (int i = 0; i < attrEntries.length; i++) {
                    ssoptimizer$writeFastAttr(attrEntries[i], source, fastWriter);
                }
            } else {
                final Set<String> writtenAttributes = plan.dupAttrFieldNames != null ? new HashSet<>() : null;
                for (int i = 0; i < attrEntries.length; i++) {
                    final XStreamMarshalPlan.AttrEntry entry = attrEntries[i];
                    final Object value = ssoptimizer$readFieldValue(entry.field, entry.varHandle, entry.isStatic, source);
                    if (value != null) {
                        if (writtenAttributes != null && writtenAttributes.contains(entry.fieldName)) {
                            final ConversionException exception = new ConversionException(
                                    "Cannot write field as attribute for object, attribute name already in use");
                            exception.add("field-name", entry.fieldName);
                            exception.add("object-type", sourceType.getName());
                            throw exception;
                        }
                        final String str = entry.converter.toString(value);
                        if (str != null) {
                            if (fastWriter != null) {
                                fastWriter.addEncodedAttribute(entry.encodedAttrPrefix, str);
                            } else {
                                writer.addAttribute(entry.attributeAlias, str);
                            }
                        }
                    }
                    if (writtenAttributes != null) {
                        writtenAttributes.add(entry.fieldName);
                    }
                }
            }
        }

        final XStreamMarshalPlan.ElemEntry[] elemEntries = plan.elemEntries;
        final int converterVersion = fastCtx != null ? fastCtx.ssoptimizer$converterVersion() : 0;
        for (int i = 0; i < elemEntries.length; i++) {
            final XStreamMarshalPlan.ElemEntry entry = elemEntries[i];
            if (fastWriter != null && fastCtx != null && entry.isEligibleForFastLeaf()) {
                if (ssoptimizer$tryWriteFastLeaf(entry, source, fastWriter, fastCtx, converterVersion)) {
                    continue;
                }
            }
            final Object value = ssoptimizer$readFieldValue(entry.field, entry.varHandle, entry.isStatic, source);
            if (value == null) {
                continue;
            }
            if (entry.implicitMapping != null) {
                ssoptimizer$marshalImplicitCollection(writer, fastWriter, context, fastCtx, plan, entry, value);
                continue;
            }
            ssoptimizer$writeFieldElement(writer, fastWriter, context, fastCtx, converterVersion, plan, entry,
                    entry.serializedMemberName, entry.encodedName, entry.type, value);
        }
    }

    @Unique
    private static Object ssoptimizer$readFieldValue(final Field field,
                                                     final java.lang.invoke.VarHandle varHandle,
                                                     final boolean isStatic,
                                                     final Object source) {
        if (varHandle == null) {
            return Fields.read(field, source);
        }
        return isStatic ? varHandle.get() : varHandle.get(source);
    }

    @Unique
    private static void ssoptimizer$writeFastAttr(final XStreamMarshalPlan.AttrEntry entry,
                                                  final Object source,
                                                  final FastUtf8XmlWriter fastWriter) {
        if (entry.standardFastAttr) {
            switch (entry.valueKind) {
                case XStreamMarshalPlan.KIND_INT -> {
                    fastWriter.addEncodedIntAttribute(entry.encodedAttrPrefix, (int) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_FLOAT -> {
                    fastWriter.addEncodedFloatAttribute(entry.encodedAttrPrefix, (float) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_BOOLEAN -> {
                    fastWriter.addEncodedBooleanAttribute(entry.encodedAttrPrefix, (boolean) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_LONG -> {
                    fastWriter.addEncodedLongAttribute(entry.encodedAttrPrefix, (long) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_DOUBLE -> {
                    fastWriter.addEncodedDoubleAttribute(entry.encodedAttrPrefix, (double) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_SHORT -> {
                    fastWriter.addEncodedIntAttribute(entry.encodedAttrPrefix, (short) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_BYTE -> {
                    fastWriter.addEncodedIntAttribute(entry.encodedAttrPrefix, (byte) entry.varHandle.get(source));
                    return;
                }
                case XStreamMarshalPlan.KIND_STRING -> {
                    final String str = (String) entry.varHandle.get(source);
                    if (str != null) {
                        fastWriter.addEncodedAttribute(entry.encodedAttrPrefix, str);
                    }
                    return;
                }
                default -> {
                }
            }
        }
        final Object value = ssoptimizer$readFieldValue(entry.field, entry.varHandle, entry.isStatic, source);
        if (value != null) {
            final String str = entry.converter.toString(value);
            if (str != null) {
                fastWriter.addEncodedAttribute(entry.encodedAttrPrefix, str);
            }
        }
    }

    @Unique
    private static boolean ssoptimizer$tryWriteFastLeaf(final XStreamMarshalPlan.ElemEntry entry,
                                                        final Object source,
                                                        final FastUtf8XmlWriter fastWriter,
                                                        final FastReferenceMarshallerAccess fastCtx,
                                                        final int converterVersion) {
        final int cachedVersion = entry.cachedConverterVersion;
        byte state = entry.leafFastState;
        if (cachedVersion != converterVersion || state == XStreamMarshalPlan.LEAF_UNRESOLVED) {
            final Converter conv = fastCtx.ssoptimizer$converterLookup().lookupConverterForType(entry.boxedType);
            entry.cachedDefaultConverter = conv;
            state = fastCtx.ssoptimizer$isImmutableValueType(entry.boxedType)
                    && XStreamMarshalPlan.isStandardSingleValueConverter(entry.valueKind, conv)
                    ? XStreamMarshalPlan.LEAF_FAST_STANDARD
                    : XStreamMarshalPlan.LEAF_GENERAL;
            entry.leafFastState = state;
            entry.cachedConverterVersion = converterVersion;
        }
        if (state != XStreamMarshalPlan.LEAF_FAST_STANDARD) {
            return false;
        }
        switch (entry.valueKind) {
            case XStreamMarshalPlan.KIND_INT -> {
                fastWriter.writeEncodedLeafInt(entry.encodedName, (int) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_FLOAT -> {
                fastWriter.writeEncodedLeafFloat(entry.encodedName, (float) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_BOOLEAN -> {
                fastWriter.writeEncodedLeafBoolean(entry.encodedName, (boolean) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_LONG -> {
                fastWriter.writeEncodedLeafLong(entry.encodedName, (long) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_DOUBLE -> {
                fastWriter.writeEncodedLeafDouble(entry.encodedName, (double) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_SHORT -> {
                fastWriter.writeEncodedLeafInt(entry.encodedName, (short) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_BYTE -> {
                fastWriter.writeEncodedLeafInt(entry.encodedName, (byte) entry.varHandle.get(source));
                return true;
            }
            case XStreamMarshalPlan.KIND_STRING -> {
                final String str = (String) entry.varHandle.get(source);
                if (str != null) {
                    fastWriter.writeEncodedLeafString(entry.encodedName, str);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    @Unique
    private void ssoptimizer$writeFieldElement(final HierarchicalStreamWriter writer,
                                               final FastUtf8XmlWriter fastWriter,
                                               final MarshallingContext context,
                                               final FastReferenceMarshallerAccess fastCtx,
                                               final int converterVersion,
                                               final XStreamMarshalPlan plan,
                                               final XStreamMarshalPlan.ElemEntry entry,
                                               final String nodeName,
                                               final XmlUtf8NameCache.EncodedXmlName encodedNodeName,
                                               final Class<?> fieldType,
                                               final Object value) {
        final Class<?> actualType = value != null ? value.getClass() : fieldType;
        if (fastWriter != null) {
            fastWriter.startEncodedNode(encodedNodeName != null ? encodedNodeName : XmlUtf8NameCache.encode(nodeName));
        } else {
            ExtendedHierarchicalStreamWriterHelper.startNode(writer, nodeName, actualType);
        }
        if (value != null) {
            final Class<?> defaultType;
            final String defaultTypeName;
            final boolean isDeclaredFieldType = fieldType == entry.type;
            if (isDeclaredFieldType) {
                defaultType = entry.defaultType;
                defaultTypeName = entry.defaultTypeSerializedName;
            } else {
                defaultType = mapper.defaultImplementationOf(fieldType);
                defaultTypeName = ssoptimizer$serializedClass(defaultType);
            }
            final boolean matchesDefaultType = actualType == defaultType;
            if (!matchesDefaultType) {
                final String serializedClassName = ssoptimizer$serializedClass(actualType);
                if (!serializedClassName.equals(defaultTypeName) && plan.classAttrName != null) {
                    if (fastWriter != null) {
                        fastWriter.addEncodedAttribute(plan.encodedClassAttrPrefix, serializedClassName);
                    } else {
                        writer.addAttribute(plan.classAttrName, serializedClassName);
                    }
                }
            }
            if (entry.definedInAttrValue != null && plan.definedInAttrName != null) {
                if (fastWriter != null) {
                    fastWriter.addEncodedAttribute(plan.encodedDefinedInAttrPrefix, entry.definedInAttrValue);
                } else {
                    writer.addAttribute(plan.definedInAttrName, entry.definedInAttrValue);
                }
            }
            if (entry.localConverter == null && isDeclaredFieldType && matchesDefaultType && fastCtx != null) {
                final int cachedVersion = entry.cachedConverterVersion;
                Converter cached = entry.cachedDefaultConverter;
                if (cachedVersion != converterVersion || cached == null) {
                    cached = fastCtx.ssoptimizer$converterLookup().lookupConverterForType(actualType);
                    entry.cachedDefaultConverter = cached;
                    entry.cachedConverterVersion = converterVersion;
                }
                fastCtx.ssoptimizer$convertKnown(value, cached);
            } else {
                context.convertAnother(value, entry.localConverter);
            }
        }
        writer.endNode();
    }

    @Unique
    private void ssoptimizer$writeImplicitItem(final HierarchicalStreamWriter writer,
                                               final FastUtf8XmlWriter fastWriter,
                                               final MarshallingContext context,
                                               final XStreamMarshalPlan plan, final Object item) {
        if (item == null) {
            if (fastWriter != null) {
                fastWriter.startEncodedNode(plan.encodedNullTypeName);
            } else {
                ExtendedHierarchicalStreamWriterHelper.startNode(writer, plan.nullTypeName, Mapper.Null.class);
            }
            writer.endNode();
        } else {
            final Class<?> itemClass = item.getClass();
            final String serialized = ssoptimizer$serializedClass(itemClass);
            if (fastWriter != null) {
                fastWriter.startEncodedNode(XmlUtf8NameCache.encode(serialized));
            } else {
                ExtendedHierarchicalStreamWriterHelper.startNode(writer, serialized, itemClass);
            }
            context.convertAnother(item);
            writer.endNode();
        }
    }

    @Unique
    private void ssoptimizer$marshalImplicitCollection(final HierarchicalStreamWriter writer,
                                                       final FastUtf8XmlWriter fastWriter,
                                                       final MarshallingContext context,
                                                       final FastReferenceMarshallerAccess fastCtx,
                                                       final XStreamMarshalPlan plan,
                                                       final XStreamMarshalPlan.ElemEntry entry,
                                                       final Object value) {
        final Mapper.ImplicitCollectionMapping mapping = entry.implicitMapping;
        if (context instanceof ReferencingMarshallingContext
                && value != Collections.EMPTY_LIST && value != Collections.EMPTY_SET
                && value != Collections.EMPTY_MAP) {
            ((ReferencingMarshallingContext) context).registerImplicit(value);
        }
        final boolean isCollection = value instanceof Collection;
        final boolean isMap = value instanceof Map;
        final boolean isEntry = isMap && mapping.getKeyFieldName() == null;
        final boolean isArray = value.getClass().isArray();
        final Iterator<?> iter = isArray ? new ArrayIterator(value)
                : isCollection ? ((Collection<?>) value).iterator()
                : isEntry ? ((Map<?, ?>) value).entrySet().iterator()
                : ((Map<?, ?>) value).values().iterator();
        final int converterVersion = fastCtx != null ? fastCtx.ssoptimizer$converterVersion() : 0;
        while (iter.hasNext()) {
            final Object obj = iter.next();
            final String itemName;
            final Class<?> itemType;
            if (obj == null) {
                itemType = Object.class;
                itemName = plan.nullTypeName;
            } else {
                if (isEntry) {
                    final String entryName = mapping.getItemFieldName() != null
                            ? mapping.getItemFieldName()
                            : ssoptimizer$serializedClass(Map.Entry.class);
                    final Map.Entry<?, ?> mapEntry = (Map.Entry<?, ?>) obj;
                    if (fastWriter != null) {
                        fastWriter.startEncodedNode(XmlUtf8NameCache.encode(entryName));
                    } else {
                        ExtendedHierarchicalStreamWriterHelper.startNode(writer, entryName, mapEntry.getClass());
                    }
                    ssoptimizer$writeImplicitItem(writer, fastWriter, context, plan, mapEntry.getKey());
                    ssoptimizer$writeImplicitItem(writer, fastWriter, context, plan, mapEntry.getValue());
                    writer.endNode();
                    continue;
                }
                if (mapping.getItemFieldName() != null) {
                    itemType = mapping.getItemType();
                    itemName = mapping.getItemFieldName();
                } else {
                    itemType = obj.getClass();
                    itemName = ssoptimizer$serializedClass(itemType);
                }
            }
            ssoptimizer$writeFieldElement(writer, fastWriter, context, fastCtx, converterVersion, plan, entry,
                    itemName, null, itemType, obj);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Unique
    private XStreamMarshalPlan ssoptimizer$buildMarshalPlan(final Class<?> sourceType,
                                                            final Object firstSource) {
        final List<XStreamMarshalPlan.AttrEntry> attrs = new ArrayList<>();
        final List<XStreamMarshalPlan.ElemEntry> elems = new ArrayList<>();
        final Map<String, Field> defaultFieldDefinition = new HashMap<>();
        final Map<String, int[]> attrNameCounts = new HashMap<>();
        reflectionProvider.visitSerializableFields(firstSource, new ReflectionProvider.Visitor() {
            @Override
            public void visit(final String fieldName, final Class type, final Class definedIn,
                              final Object value) {
                if (!mapper.shouldSerializeMember(definedIn, fieldName)) {
                    return;
                }
                if (!defaultFieldDefinition.containsKey(fieldName)) {
                    Class<?> lookupType = sourceType;
                    if (definedIn != sourceType && !mapper.shouldSerializeMember(lookupType, fieldName)) {
                        lookupType = definedIn;
                    }
                    defaultFieldDefinition.put(fieldName, reflectionProvider.getField(lookupType, fieldName));
                }
                final SingleValueConverter converter =
                        mapper.getConverterFromItemType(fieldName, type, definedIn);
                if (converter != null) {
                    attrs.add(new XStreamMarshalPlan.AttrEntry(fieldName,
                            mapper.aliasForAttribute(mapper.serializedMember(definedIn, fieldName)),
                            converter, reflectionProvider.getField(definedIn, fieldName)));
                    attrNameCounts.computeIfAbsent(fieldName, k -> new int[1])[0]++;
                } else {
                    final Field field = reflectionProvider.getField(definedIn, fieldName);
                    final Field defaultField = defaultFieldDefinition.get(fieldName);
                    final Class<?> defaultType = mapper.defaultImplementationOf(type);
                    elems.add(new XStreamMarshalPlan.ElemEntry(fieldName, type, definedIn, field,
                            defaultField,
                            mapper.getLocalConverter(definedIn, fieldName),
                            mapper.serializedMember(sourceType, fieldName),
                            defaultType, mapper.serializedClass(defaultType),
                            defaultField.getDeclaringClass() != definedIn
                                    ? mapper.serializedClass(definedIn) : null,
                            mapper.getImplicitCollectionDefForFieldName(
                                    defaultField.getDeclaringClass() == definedIn ? sourceType : definedIn,
                                    fieldName)));
                }
            }
        });
        final Map<String, Set<Mapper.ImplicitCollectionMapping>> seenMappings = new HashMap<>();
        for (final XStreamMarshalPlan.ElemEntry entry : elems) {
            if (entry.implicitMapping == null) {
                continue;
            }
            final Set<Mapper.ImplicitCollectionMapping> seen =
                    seenMappings.computeIfAbsent(entry.fieldName, k -> new HashSet<>());
            if (!seen.add(entry.implicitMapping)) {
                entry.implicitMapping = null;
            }
        }
        Set<String> dupAttrFieldNames = null;
        for (final Map.Entry<String, int[]> count : attrNameCounts.entrySet()) {
            if (count.getValue()[0] > 1) {
                if (dupAttrFieldNames == null) {
                    dupAttrFieldNames = new HashSet<>();
                }
                dupAttrFieldNames.add(count.getKey());
            }
        }
        return new XStreamMarshalPlan(attrs, elems,
                mapper.aliasForSystemAttribute("class"),
                mapper.aliasForSystemAttribute("defined-in"),
                mapper.serializedClass(null),
                dupAttrFieldNames);
    }

    @Unique
    private String ssoptimizer$serializedClass(final Class<?> type) {
        final String cached = ssoptimizer$serializedClassCache.get(type);
        if (cached != null) {
            return cached;
        }
        final String computed = mapper.serializedClass(type);
        final String existing = ssoptimizer$serializedClassCache.putIfAbsent(type, computed);
        return existing != null ? existing : computed;
    }


    @Unique
    private XStreamClassUnmarshalPlan ssoptimizer$plansFor(final Class<?> resultType) {
        final XStreamClassUnmarshalPlan existing = ssoptimizer$unmarshalPlans.get(resultType);
        if (existing != null) {
            return existing;
        }
        final XStreamClassUnmarshalPlan created = new XStreamClassUnmarshalPlan();
        final XStreamClassUnmarshalPlan race = ssoptimizer$unmarshalPlans.putIfAbsent(resultType, created);
        return race != null ? race : created;
    }

    @Unique
    private XStreamClassUnmarshalPlan.AttrPlan ssoptimizer$resolveAttrPlan(
            final Class<?> resultType,
            final String attrAlias,
            final XStreamClassUnmarshalPlan classPlan) {
        final String attrName = mapper.realMember(resultType, mapper.attributeForAlias(attrAlias));
        final Field field = reflectionProvider.getFieldOrNull(resultType, attrName);
        if (field == null || !shouldUnmarshalField(field)
                || !mapper.shouldSerializeMember(field.getDeclaringClass(), attrName)) {
            return XStreamClassUnmarshalPlan.AttrPlan.SKIP;
        }
        final SingleValueConverter converter =
                mapper.getConverterFromAttribute(field.getDeclaringClass(), attrName, field.getType());
        if (converter == null) {
            return XStreamClassUnmarshalPlan.AttrPlan.SKIP;
        }
        return XStreamClassUnmarshalPlan.AttrPlan.of(attrName, field, converter, classPlan.slotForField(field));
    }

    @Unique
    private XStreamUnmarshalPlan ssoptimizer$resolvePlan(final Class<?> resultType,
                                                         final String nodeName,
                                                         final XStreamClassUnmarshalPlan classPlan) {
        final String fieldName = mapper.realMember(resultType, nodeName);
        final Mapper.ImplicitCollectionMapping implicitMapping =
                mapper.getImplicitCollectionDefForFieldName(resultType, fieldName);
        if (implicitMapping != null) {
            return XStreamUnmarshalPlan.implicit(fieldName, implicitMapping);
        }
        Field field = reflectionProvider.getFieldOrNull(resultType, fieldName);
        if (field == null) {
            final Class<?> itemType = mapper.getItemTypeForItemFieldName(resultType, fieldName);
            if (itemType != null) {
                return XStreamUnmarshalPlan.item(fieldName, itemType);
            }
            Class<?> nodeClass = null;
            String nodeImplicitFieldName = null;
            try {
                nodeClass = mapper.realClass(nodeName);
                nodeImplicitFieldName =
                        mapper.getFieldNameForItemTypeAndName(resultType, nodeClass, nodeName);
            } catch (final CannotResolveClassException ignored) {
            }
            return XStreamUnmarshalPlan.unknown(fieldName, nodeClass, nodeImplicitFieldName);
        }
        while (field != null && !(shouldUnmarshalField(field)
                && mapper.shouldSerializeMember(field.getDeclaringClass(), fieldName))) {
            field = reflectionProvider.getFieldOrNull(field.getDeclaringClass().getSuperclass(), fieldName);
        }
        if (field == null) {
            return XStreamUnmarshalPlan.unchecked(fieldName);
        }
        return XStreamUnmarshalPlan.field(fieldName, field,
                classPlan.slotForField(field),
                mapper.defaultImplementationOf(field.getType()),
                mapper.getLocalConverter(field.getDeclaringClass(), fieldName));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Unique
    private void ssoptimizer$writeValueToImplicitCollection(
            final Object value, final Map<XStreamImplicitState.Location, Collection<Object>> implicitCollections,
            final Object result, final XStreamImplicitState.Location location) {
        Collection<Object> collection = implicitCollections.get(location);
        if (collection == null) {
            final Field field = reflectionProvider.getFieldOrNull(location.definedIn, location.fieldName);
            final Class<?> physicalFieldType =
                    field != null ? field.getType() : reflectionProvider.getFieldType(result, location.fieldName, null);
            if (physicalFieldType.isArray()) {
                collection = new XStreamImplicitState.ArrayCollector(physicalFieldType);
            } else {
                final Class<?> fieldType = mapper.defaultImplementationOf(physicalFieldType);
                if (!Collection.class.isAssignableFrom(fieldType) && !Map.class.isAssignableFrom(fieldType)) {
                    final ObjectAccessException oaex = new ObjectAccessException(
                            "Field is configured for an implicit Collection or Map, but is of an incompatible type");
                    oaex.add("field", result.getClass().getName() + "." + location.fieldName);
                    oaex.add("field-type", fieldType.getName());
                    throw oaex;
                }
                if (ssoptimizer$pureJavaReflectionProvider == null) {
                    ssoptimizer$pureJavaReflectionProvider = new PureJavaReflectionProvider();
                }
                final Object instance = ssoptimizer$pureJavaReflectionProvider.newInstance(fieldType);
                if (instance instanceof Collection) {
                    collection = (Collection<Object>) instance;
                } else {
                    final Mapper.ImplicitCollectionMapping implicitCollectionMapping =
                            mapper.getImplicitCollectionDefForFieldName(location.definedIn, location.fieldName);
                    collection = new XStreamImplicitState.MapCollector(reflectionProvider,
                            (Map) instance, implicitCollectionMapping.getKeyFieldName());
                }
                reflectionProvider.writeField(result, location.fieldName, instance,
                        field != null ? field.getDeclaringClass() : null);
            }
            implicitCollections.put(location, collection);
        }
        collection.add(value);
    }
}
