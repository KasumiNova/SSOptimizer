package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.converters.ConversionException;
import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.MarshallingContext;
import com.thoughtworks.xstream.converters.SingleValueConverter;
import com.thoughtworks.xstream.converters.UnmarshallingContext;
import com.thoughtworks.xstream.converters.reflection.AbstractReflectionConverter;
import com.thoughtworks.xstream.converters.reflection.ObjectAccessException;
import com.thoughtworks.xstream.converters.reflection.ReflectionProvider;
import com.thoughtworks.xstream.core.ReferencingMarshallingContext;
import com.thoughtworks.xstream.core.util.ArrayIterator;
import com.thoughtworks.xstream.core.util.Fields;
import com.thoughtworks.xstream.core.util.HierarchicalStreams;
import com.thoughtworks.xstream.io.ExtendedHierarchicalStreamWriterHelper;
import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.mapper.CannotResolveClassException;
import com.thoughtworks.xstream.mapper.Mapper;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlReader;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlWriter;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceMarshallerAccess;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceUnmarshallerAccess;
import github.kasuminova.ssoptimizer.common.save.xstream.PrimitiveFieldCodec;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamClassUnmarshalPlan;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamImplicitState;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamMarshalPlan;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamReflectionConverterState;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamUnmarshalPlan;
import github.kasuminova.ssoptimizer.common.save.xstream.XmlUtf8NameCache;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.invoke.VarHandle;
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

@Mixin(targets = "com.thoughtworks.xstream.converters.reflection.AbstractReflectionConverter")
public abstract class XStreamReflectionConverterMixin {

    @Final
    @Shadow
    protected Mapper mapper;

    @Final
    @Shadow
    protected ReflectionProvider reflectionProvider;

    @Unique
    private final XStreamReflectionConverterState ssoptimizer$state = new XStreamReflectionConverterState();

    @Shadow
    protected abstract boolean shouldUnmarshalField(Field field);

    @Shadow
    private @Nullable Class<?> readDeclaringClass(final HierarchicalStreamReader reader) {
        throw new AssertionError("Shadow method was not transformed");
    }

    @Shadow
    private void handleUnknownField(final @Nullable Class<?> classDefiningField, final String fieldName,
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
            final Field attrField = attrPlan.field;
            final String attrName = attrPlan.attrName;
            final SingleValueConverter attrConverter = attrPlan.converter;
            final Class<?> targetBoxedType = attrPlan.targetBoxedType;
            if (attrField == null || attrName == null || attrConverter == null || targetBoxedType == null) {
                continue;
            }
            final String rawAttrVal = reader.getAttribute(i);
            final int slot = attrPlan.fieldSlot;
            final VarHandle attrHandle = attrPlan.writableVarHandle;
            if (attrPlan.standardFastAttr && attrHandle != null && attrPlan.valueKind != PrimitiveFieldCodec.KIND_STRING
                    && PrimitiveFieldCodec.isSimpleDecimalOrBool(attrPlan.valueKind, rawAttrVal)) {
                if (slot < 64) {
                    seenMask = ssoptimizer$markMaskSlot(seenMask, slot, attrName);
                } else {
                    extraSeen = ssoptimizer$markExtraSlot(extraSeen, slot, attrName);
                }
                PrimitiveFieldCodec.writeAttributeFromString(
                        attrPlan.valueKind, attrHandle, result, rawAttrVal);
                continue;
            }
            final Object value = attrConverter.fromString(rawAttrVal);
            if (value != null && !targetBoxedType.isAssignableFrom(value.getClass())) {
                final ConversionException exception = new ConversionException("Cannot convert type");
                exception.add("source-type", value.getClass().getName());
                exception.add("target-type", targetBoxedType.getName());
                throw exception;
            }
            if (slot < 64) {
                seenMask = ssoptimizer$markMaskSlot(seenMask, slot, attrName);
            } else {
                extraSeen = ssoptimizer$markExtraSlot(extraSeen, slot, attrName);
            }
            if (attrHandle != null) {
                attrHandle.set(result, value);
            } else {
                reflectionProvider.writeField(result, attrName, value, attrField.getDeclaringClass());
            }
        }

        final FastUtf8XmlReader fastReader = reader instanceof FastUtf8XmlReader fr ? fr : null;
        final FastReferenceUnmarshallerAccess fastCtx = context instanceof FastReferenceUnmarshallerAccess fc ? fc : null;
        final int converterVersion = fastCtx != null ? fastCtx.ssoptimizer$converterVersion() : 0;

        Map<XStreamImplicitState.Location, Collection<@Nullable Object>> implicitCollectionsForCurrentObject = null;
        while (reader.hasMoreChildren()) {
            reader.moveDown();
            final String originalNodeName = reader.getNodeName();
            final Class<?> explicitDeclaringClass = readDeclaringClass(reader);
            final Class<?> fieldDeclaringClass = explicitDeclaringClass == null ? resultType : explicitDeclaringClass;

            Object value;
            Class<?> type = null;
            Field field = null;
            VarHandle writableHandle = null;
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
                    case FIELD : {
                        field = plan.field;
                        if (field == null) {
                            throw new IllegalStateException("XStream FIELD 解组计划缺少 Field: " + plan.fieldName);
                        }
                        writableHandle = plan.writableVarHandle;
                        fieldSlot = plan.fieldSlot;
                        final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                        if (classAttribute == null && fastReader != null && fastCtx != null
                                && plan.isEligibleForFastLeaf()
                                && plan.valueKind != PrimitiveFieldCodec.KIND_STRING
                                && ssoptimizer$tryReadFastPrimitiveLeaf(plan, result, fastReader, fastCtx, converterVersion)) {
                            if (fieldSlot < 64) {
                                seenMask = ssoptimizer$markMaskSlot(seenMask, fieldSlot, fieldName);
                            } else {
                                extraSeen = ssoptimizer$markExtraSlot(extraSeen, fieldSlot, fieldName);
                            }
                            reader.moveUp();
                            continue;
                        }
                        type = classAttribute != null ? mapper.realClass(classAttribute) : plan.defaultType;
                        if (type == null) {
                            throw new IllegalStateException("XStream FIELD 解组计划缺少目标类型: " + plan.fieldName);
                        }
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
                    case UNCHECKED : {
                        value = null;
                        break;
                    }
                    case ITEM : {
                        final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                        type = classAttribute != null ? mapper.realClass(classAttribute) : plan.itemType;
                        value = context.convertAnother(result, type);
                        break;
                    }
                    case UNKNOWN : {
                        type = plan.nodeClass;
                        implicitFieldName = plan.nodeImplicitFieldName;
                        if (type == null || implicitFieldName == null) {
                            handleUnknownField(null, plan.fieldName, resultType, originalNodeName);
                            type = null;
                        }
                        if (type == null) {
                            value = null;
                        } else if (Map.Entry.class.equals(type)) {
                            value = ssoptimizer$readMapEntry(result, reader, context);
                        } else {
                            value = context.convertAnother(result, type);
                        }
                        break;
                    }
                    case IMPLICIT : {
                        final Mapper.ImplicitCollectionMapping mapping = plan.implicitMapping;
                        if (mapping == null) {
                            throw new IllegalStateException("XStream IMPLICIT 解组计划缺少隐式集合映射: " + plan.fieldName);
                        }
                        implicitFieldName = mapping.getFieldName();
                        type = mapping.getItemType();
                        if (type == null) {
                            final String classAttribute = HierarchicalStreams.readClassAttribute(reader, mapper);
                            type = mapper.realClass(classAttribute != null ? classAttribute : originalNodeName);
                        }
                        value = context.convertAnother(result, type);
                        break;
                    }
                    default :
                        throw new IllegalStateException("Unknown unmarshal plan kind: " + plan.kind);
                }
            } else {
                fieldName = mapper.realMember(fieldDeclaringClass, originalNodeName);
                final Mapper.ImplicitCollectionMapping implicitCollectionMapping = mapper.getImplicitCollectionDefForFieldName(fieldDeclaringClass,
                        fieldName);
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
                                type = null;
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
                            value = ssoptimizer$readMapEntry(result, reader, context);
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

            if (value != null && type != null && !type.isAssignableFrom(value.getClass())) {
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
                    seenMask = ssoptimizer$markMaskSlot(seenMask, fieldSlot, fieldName);
                } else {
                    extraSeen = ssoptimizer$markExtraSlot(extraSeen, fieldSlot, fieldName);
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
            for (final Map.Entry<XStreamImplicitState.Location, Collection<@Nullable Object>> entry : implicitCollectionsForCurrentObject
                    .entrySet()) {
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
    private static long ssoptimizer$markMaskSlot(final long seenMask, final int slot, final String fieldName) {
        final long bit = 1L << slot;
        if ((seenMask & bit) != 0L) {
            throw new AbstractReflectionConverter.DuplicateFieldException(fieldName);
        }
        return seenMask | bit;
    }

    @Unique
    private static BitSet ssoptimizer$markExtraSlot(@Nullable BitSet extraSeen, final int slot, final String fieldName) {
        if (extraSeen == null) {
            extraSeen = new BitSet(slot + 16);
        }
        if (extraSeen.get(slot)) {
            throw new AbstractReflectionConverter.DuplicateFieldException(fieldName);
        }
        extraSeen.set(slot);
        return extraSeen;
    }

    @Unique
    private Object ssoptimizer$readMapEntry(final Object result,
                                            final HierarchicalStreamReader reader,
                                            final UnmarshallingContext context) {
        reader.moveDown();
        final Object key = context.convertAnother(result, HierarchicalStreams.readClassType(reader, mapper));
        reader.moveUp();
        reader.moveDown();
        final Object v = context.convertAnother(result, HierarchicalStreams.readClassType(reader, mapper));
        reader.moveUp();
        return Collections.singletonMap(key, v).entrySet().iterator().next();
    }

    @Unique
    private static boolean ssoptimizer$tryReadFastPrimitiveLeaf(final XStreamUnmarshalPlan plan,
                                                                final Object result,
                                                                final FastUtf8XmlReader fastReader,
                                                                final FastReferenceUnmarshallerAccess fastCtx,
                                                                final int converterVersion) {
        final Class<?> boxedType = plan.boxedType;
        final VarHandle handle = plan.writableVarHandle;
        if (boxedType == null || handle == null) {
            return false;
        }
        final int cachedVersion = plan.cachedConverterVersion;
        byte state = plan.leafFastState;
        if (cachedVersion != converterVersion || state == PrimitiveFieldCodec.LEAF_UNRESOLVED) {
            final Converter conv = fastCtx.ssoptimizer$converterLookup().lookupConverterForType(boxedType);
            plan.cachedDefaultConverter = conv;
            state = !fastCtx.ssoptimizer$isReferenceable(boxedType)
                    && PrimitiveFieldCodec.isStandardSingleValueConverter(plan.valueKind, conv)
                            ? PrimitiveFieldCodec.LEAF_FAST_STANDARD
                            : PrimitiveFieldCodec.LEAF_GENERAL;
            plan.leafFastState = state;
            plan.cachedConverterVersion = converterVersion;
        }
        if (state != PrimitiveFieldCodec.LEAF_FAST_STANDARD) {
            return false;
        }
        final String refAlias = fastCtx.ssoptimizer$refAttrAlias();
        if (refAlias != null && fastReader.getAttribute(refAlias) != null) {
            return false;
        }
        return PrimitiveFieldCodec.readLeafIntoField(plan.valueKind, handle, result, fastReader);
    }

    @Inject(method = "flushCache", at = @At("HEAD"), remap = false)
    private void ssoptimizer$clearUnmarshalPlansOnFlush(final CallbackInfo ci) {
        this.ssoptimizer$state.clearCaches();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Overwrite(remap = false)
    protected void doMarshal(final Object source, final HierarchicalStreamWriter writer,
                             final MarshallingContext context) {
        final Class<?> sourceType = source.getClass();
        XStreamMarshalPlan plan = this.ssoptimizer$state.marshalPlans.get(sourceType);
        if (plan == null) {
            plan = ssoptimizer$buildMarshalPlan(sourceType, source);
            final XStreamMarshalPlan existing = this.ssoptimizer$state.marshalPlans.putIfAbsent(sourceType, plan);
            if (existing != null) {
                plan = existing;
            }
        }

        final FastUtf8XmlWriter fastWriter = writer instanceof FastUtf8XmlWriter fw ? fw : null;
        final FastReferenceMarshallerAccess fastCtx = context instanceof FastReferenceMarshallerAccess fc ? fc : null;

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
            final Mapper.ImplicitCollectionMapping implicitMapping = entry.implicitMapping;
            if (implicitMapping != null) {
                ssoptimizer$marshalImplicitCollection(writer, fastWriter, context, fastCtx, plan, entry, implicitMapping, value);
                continue;
            }
            ssoptimizer$writeFieldElement(writer, fastWriter, context, fastCtx, converterVersion, plan, entry,
                    entry.serializedMemberName, entry.encodedName, entry.type, value);
        }
    }

    @Unique
    private static @Nullable Object ssoptimizer$readFieldValue(final Field field,
                                                               final @Nullable VarHandle varHandle,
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
        final VarHandle handle = entry.varHandle;
        if (entry.standardFastAttr && handle != null && PrimitiveFieldCodec.writeAttribute(
                entry.valueKind, handle, source, entry.encodedAttrPrefix, fastWriter)) {
            return;
        }
        final Object value = ssoptimizer$readFieldValue(entry.field, handle, entry.isStatic, source);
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
        final VarHandle handle = entry.varHandle;
        if (handle == null) {
            return false;
        }
        final int cachedVersion = entry.cachedConverterVersion;
        byte state = entry.leafFastState;
        if (cachedVersion != converterVersion || state == PrimitiveFieldCodec.LEAF_UNRESOLVED) {
            final Converter conv = fastCtx.ssoptimizer$converterLookup().lookupConverterForType(entry.boxedType);
            entry.cachedDefaultConverter = conv;
            state = fastCtx.ssoptimizer$isImmutableValueType(entry.boxedType)
                    && PrimitiveFieldCodec.isStandardSingleValueConverter(entry.valueKind, conv)
                            ? PrimitiveFieldCodec.LEAF_FAST_STANDARD
                            : PrimitiveFieldCodec.LEAF_GENERAL;
            entry.leafFastState = state;
            entry.cachedConverterVersion = converterVersion;
        }
        if (state != PrimitiveFieldCodec.LEAF_FAST_STANDARD) {
            return false;
        }
        return PrimitiveFieldCodec.writeLeaf(
                entry.valueKind, handle, source, entry.encodedName, fastWriter);
    }

    @Unique
    private void ssoptimizer$writeFieldElement(final HierarchicalStreamWriter writer,
                                               final @Nullable FastUtf8XmlWriter fastWriter,
                                               final MarshallingContext context,
                                               final @Nullable FastReferenceMarshallerAccess fastCtx,
                                               final int converterVersion,
                                               final XStreamMarshalPlan plan,
                                               final XStreamMarshalPlan.ElemEntry entry,
                                               final @Nullable String nodeName,
                                               final XmlUtf8NameCache.@Nullable EncodedXmlName encodedNodeName,
                                               final @Nullable Class<?> fieldType,
                                               final @Nullable Object value) {
        final Class<?> startType = value != null ? value.getClass() : fieldType;
        if (fastWriter != null && encodedNodeName != null) {
            fastWriter.startEncodedNode(encodedNodeName);
        } else if (fastWriter != null && nodeName != null) {
            fastWriter.startEncodedNode(XmlUtf8NameCache.encode(nodeName));
        } else {
            ExtendedHierarchicalStreamWriterHelper.startNode(writer, nodeName, startType);
        }
        if (value != null) {
            final Class<?> actualType = value.getClass();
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
                    final byte[] encodedClassPrefix = plan.encodedClassAttrPrefix;
                    if (fastWriter != null && encodedClassPrefix != null) {
                        fastWriter.addEncodedAttribute(encodedClassPrefix, serializedClassName);
                    } else {
                        writer.addAttribute(plan.classAttrName, serializedClassName);
                    }
                }
            }
            if (entry.definedInAttrValue != null && plan.definedInAttrName != null) {
                final byte[] encodedDefinedInPrefix = plan.encodedDefinedInAttrPrefix;
                if (fastWriter != null && encodedDefinedInPrefix != null) {
                    fastWriter.addEncodedAttribute(encodedDefinedInPrefix, entry.definedInAttrValue);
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
                                               final @Nullable FastUtf8XmlWriter fastWriter,
                                               final MarshallingContext context,
                                               final XStreamMarshalPlan plan, final @Nullable Object item) {
        if (item == null) {
            final XmlUtf8NameCache.EncodedXmlName encodedNull = plan.encodedNullTypeName;
            if (fastWriter != null && encodedNull != null) {
                fastWriter.startEncodedNode(encodedNull);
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
                                                       final @Nullable FastUtf8XmlWriter fastWriter,
                                                       final MarshallingContext context,
                                                       final @Nullable FastReferenceMarshallerAccess fastCtx,
                                                       final XStreamMarshalPlan plan,
                                                       final XStreamMarshalPlan.ElemEntry entry,
                                                       final Mapper.ImplicitCollectionMapping mapping,
                                                       final Object value) {
        if (context instanceof ReferencingMarshallingContext
                && value != Collections.EMPTY_LIST && value != Collections.EMPTY_SET
                && value != Collections.EMPTY_MAP) {
            ((ReferencingMarshallingContext) context).registerImplicit(value);
        }
        final boolean isCollection = value instanceof Collection;
        final boolean isMap = value instanceof Map;
        final boolean isEntry = isMap && mapping.getKeyFieldName() == null;
        final boolean isArray = value.getClass().isArray();
        final Iterator<?> iter = isArray
                ? new ArrayIterator(value)
                : isCollection
                        ? ((Collection<?>) value).iterator()
                        : isEntry
                                ? ((Map<?, ?>) value).entrySet().iterator()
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
                Field defaultField = defaultFieldDefinition.get(fieldName);
                if (defaultField == null) {
                    Class<?> lookupType = sourceType;
                    if (definedIn != sourceType && !mapper.shouldSerializeMember(lookupType, fieldName)) {
                        lookupType = definedIn;
                    }
                    defaultField = reflectionProvider.getField(lookupType, fieldName);
                    defaultFieldDefinition.put(fieldName, defaultField);
                }
                final SingleValueConverter converter = mapper.getConverterFromItemType(fieldName, type, definedIn);
                if (converter != null) {
                    attrs.add(new XStreamMarshalPlan.AttrEntry(fieldName,
                            mapper.aliasForAttribute(mapper.serializedMember(definedIn, fieldName)),
                            converter, reflectionProvider.getField(definedIn, fieldName)));
                    attrNameCounts.computeIfAbsent(fieldName, k -> new int[1])[0]++;
                } else {
                    final Field field = reflectionProvider.getField(definedIn, fieldName);
                    final Class<?> defaultType = mapper.defaultImplementationOf(type);
                    elems.add(new XStreamMarshalPlan.ElemEntry(fieldName, type, definedIn, field,
                            defaultField,
                            mapper.getLocalConverter(definedIn, fieldName),
                            mapper.serializedMember(sourceType, fieldName),
                            defaultType, mapper.serializedClass(defaultType),
                            defaultField.getDeclaringClass() != definedIn
                                    ? mapper.serializedClass(definedIn)
                                    : null,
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
            final Set<Mapper.ImplicitCollectionMapping> seen = seenMappings.computeIfAbsent(entry.fieldName, k -> new HashSet<>());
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
        final String cached = this.ssoptimizer$state.serializedClassCache.get(type);
        if (cached != null) {
            return cached;
        }
        final String computed = mapper.serializedClass(type);
        final String existing = this.ssoptimizer$state.serializedClassCache.putIfAbsent(type, computed);
        return existing != null ? existing : computed;
    }

    @Unique
    private XStreamClassUnmarshalPlan ssoptimizer$plansFor(final Class<?> resultType) {
        final XStreamClassUnmarshalPlan existing = this.ssoptimizer$state.unmarshalPlans.get(resultType);
        if (existing != null) {
            return existing;
        }
        final XStreamClassUnmarshalPlan created = new XStreamClassUnmarshalPlan();
        final XStreamClassUnmarshalPlan race = this.ssoptimizer$state.unmarshalPlans.putIfAbsent(resultType, created);
        return race != null ? race : created;
    }

    @Unique
    private XStreamClassUnmarshalPlan.AttrPlan ssoptimizer$resolveAttrPlan(final Class<?> resultType,
                                                                           final String attrAlias,
                                                                           final XStreamClassUnmarshalPlan classPlan) {
        final String attrName = mapper.realMember(resultType, mapper.attributeForAlias(attrAlias));
        final Field field = reflectionProvider.getFieldOrNull(resultType, attrName);
        if (field == null || !shouldUnmarshalField(field)
                || !mapper.shouldSerializeMember(field.getDeclaringClass(), attrName)) {
            return XStreamClassUnmarshalPlan.AttrPlan.SKIP;
        }
        final SingleValueConverter converter = mapper.getConverterFromAttribute(field.getDeclaringClass(), attrName, field.getType());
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
        final Mapper.ImplicitCollectionMapping implicitMapping = mapper.getImplicitCollectionDefForFieldName(resultType, fieldName);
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
                nodeImplicitFieldName = mapper.getFieldNameForItemTypeAndName(resultType, nodeClass, nodeName);
            } catch (final CannotResolveClassException ignored) {
                nodeClass = null;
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
    private void ssoptimizer$writeValueToImplicitCollection(final @Nullable Object value,
                                                            final Map<XStreamImplicitState.Location, Collection<@Nullable Object>> implicitCollections,
                                                            final Object result, final XStreamImplicitState.Location location) {
        Collection<@Nullable Object> collection = implicitCollections.get(location);
        if (collection == null) {
            final Field field = reflectionProvider.getFieldOrNull(location.definedIn, location.fieldName);
            final Class<?> physicalFieldType = field != null ? field.getType() : reflectionProvider.getFieldType(result, location.fieldName, null);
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
                final Object instance = this.ssoptimizer$state.pureJavaReflectionProvider().newInstance(fieldType);
                if (instance instanceof Collection) {
                    collection = (Collection<@Nullable Object>) instance;
                } else {
                    final Mapper.ImplicitCollectionMapping implicitCollectionMapping = mapper.getImplicitCollectionDefForFieldName(location.definedIn,
                            location.fieldName);
                    collection = new XStreamImplicitState.MapCollector(reflectionProvider,
                            (Map) instance,
                            implicitCollectionMapping != null ? implicitCollectionMapping.getKeyFieldName() : null);
                }
                reflectionProvider.writeField(result, location.fieldName, instance,
                        field != null ? field.getDeclaringClass() : null);
            }
            implicitCollections.put(location, collection);
        }
        collection.add(value);
    }

}
