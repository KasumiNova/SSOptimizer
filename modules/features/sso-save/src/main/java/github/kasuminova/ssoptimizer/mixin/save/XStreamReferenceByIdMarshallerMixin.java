package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConverterLookup;
import com.thoughtworks.xstream.converters.DataHolder;
import com.thoughtworks.xstream.core.AbstractReferenceMarshaller;
import com.thoughtworks.xstream.core.ReferenceByIdMarshaller;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.io.path.Path;
import com.thoughtworks.xstream.io.path.PathTrackingWriter;
import com.thoughtworks.xstream.mapper.Mapper;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceByIdState;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceMarshallerAccess;
import github.kasuminova.ssoptimizer.common.save.xstream.NodeIdAwareWriter;
import github.kasuminova.ssoptimizer.common.save.xstream.NodeIdTrackingWriter;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamReferenceIdHelper;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamReferenceMarshallerState;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamAbstractReferenceMarshallerAccessor;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamWriterWrapperAccessor;
import org.apache.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 继承直接父类以访问 TreeMarshaller 的 protected writer/converterLookup 与 getMapper()。
@Mixin(targets = "com.thoughtworks.xstream.core.ReferenceByIdMarshaller")
public abstract class XStreamReferenceByIdMarshallerMixin extends AbstractReferenceMarshaller
        implements FastReferenceMarshallerAccess {
    @Unique
    private static final Logger SSOPTIMIZER_LOGGER = Logger.getLogger(XStreamReferenceByIdMarshallerMixin.class);

    @Shadow(remap = false)
    private ReferenceByIdMarshaller.IDGenerator idGenerator;

    @Unique
    private FastReferenceByIdState ssoptimizer$fastState;

    @Unique
    private XStreamReferenceMarshallerState ssoptimizer$fallbackState;

    protected XStreamReferenceByIdMarshallerMixin(final HierarchicalStreamWriter writer,
                                                  final ConverterLookup converterLookup,
                                                  final Mapper mapper) {
        super(writer, converterLookup, mapper);
    }

    @Unique
    private XStreamReferenceMarshallerState ssoptimizer$ensureFallbackState() {
        XStreamReferenceMarshallerState state = this.ssoptimizer$fallbackState;
        if (state == null) {
            state = new XStreamReferenceMarshallerState();
            this.ssoptimizer$fallbackState = state;
        }
        return state;
    }

    @Inject(
            method = "<init>(Lcom/thoughtworks/xstream/io/HierarchicalStreamWriter;"
                    + "Lcom/thoughtworks/xstream/converters/ConverterLookup;"
                    + "Lcom/thoughtworks/xstream/mapper/Mapper;"
                    + "Lcom/thoughtworks/xstream/core/ReferenceByIdMarshaller$IDGenerator;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$initFastReferenceState(final HierarchicalStreamWriter inputWriter,
                                                    final ConverterLookup lookup,
                                                    final Mapper currentMapper,
                                                    final ReferenceByIdMarshaller.IDGenerator generator,
                                                    final CallbackInfo ci) {
        if (!XStreamReferenceIdHelper.supportsOptimizedIds(generator) || currentMapper == null) {
            return;
        }
        HierarchicalStreamWriter rawWriter = this.writer;
        if (rawWriter instanceof PathTrackingWriter && rawWriter instanceof XStreamWriterWrapperAccessor wrapper) {
            rawWriter = wrapper.ssoptimizer$getWrapped();
        }
        final NodeIdAwareWriter nodeIdWriter;
        if (rawWriter instanceof NodeIdAwareWriter aware) {
            nodeIdWriter = aware;
            this.writer = rawWriter;
        } else {
            final NodeIdTrackingWriter tracker = new NodeIdTrackingWriter(rawWriter);
            nodeIdWriter = tracker;
            this.writer = tracker;
        }
        final XStreamAbstractReferenceMarshallerAccessor parent =
                (XStreamAbstractReferenceMarshallerAccessor) (Object) this;
        parent.ssoptimizer$setReferences(null);
        parent.ssoptimizer$setImplicitElements(null);
        parent.ssoptimizer$setPathTracker(null);

        final int initialId = XStreamReferenceIdHelper.readSequenceCounter(generator);
        this.ssoptimizer$fastState = new FastReferenceByIdState(
                this, lookup, currentMapper, this.writer, nodeIdWriter, initialId);
    }

    @Override
    public void start(final Object item, final DataHolder dataHolder) {
        if (ssoptimizer$fastState != null) {
            ssoptimizer$fastState.prepareForRoot(item);
        }
        try {
            super.start(item, dataHolder);
        } finally {
            if (ssoptimizer$fastState != null) {
                ssoptimizer$fastState.recordCompletionStats(item);
            }
        }
    }

    @Override
    public void convert(final Object item, final Converter converter) {
        if (ssoptimizer$fastState != null) {
            ssoptimizer$fastState.convert(item, converter);
            return;
        }
        super.convert(item, converter);
    }

    @Override
    public ConverterLookup ssoptimizer$converterLookup() {
        return ssoptimizer$fastState != null ? ssoptimizer$fastState.ssoptimizer$converterLookup() : this.converterLookup;
    }

    @Override
    public int ssoptimizer$converterVersion() {
        return ssoptimizer$fastState != null ? ssoptimizer$fastState.ssoptimizer$converterVersion() : 0;
    }

    @Override
    public boolean ssoptimizer$isImmutableValueType(final Class<?> type) {
        return ssoptimizer$fastState != null
                ? ssoptimizer$fastState.ssoptimizer$isImmutableValueType(type)
                : getMapper().isImmutableValueType(type);
    }

    @Override
    public void ssoptimizer$convertKnown(final Object item, final Converter converter) {
        convert(item, converter);
    }

    @Overwrite(remap = false)
    protected Object createReferenceKey(final Path path,
                                        final Object item) {
        final ReferenceByIdMarshaller.IDGenerator generator = idGenerator;
        if (XStreamReferenceIdHelper.supportsOptimizedIds(generator)) {
            final XStreamReferenceMarshallerState state = ssoptimizer$ensureFallbackState();
            if (!state.optimizedSequenceInitialized) {
                state.nextReferenceId = ((XStreamSequenceGeneratorAccessor) generator).ssoptimizer$getCounter();
                state.optimizedSequenceInitialized = true;
            }
            return XStreamReferenceIdHelper.nextReferenceId(state.nextReferenceId++);
        }
        return generator.next(item);
    }

    @Overwrite(remap = false)
    protected String createReference(final Path path,
                                     final Object item) {
        return item instanceof String string ? string : item.toString();
    }

    @Overwrite(remap = false)
    protected void fireValidReference(final Object item) {
        final XStreamReferenceMarshallerState state = ssoptimizer$ensureFallbackState();
        if (!state.idAliasInitialized) {
            final Mapper currentMapper = getMapper();
            if (currentMapper == null) {
                throw ssoptimizer$referenceAttributeFailure("TreeMarshaller.mapper 为 null", item, null);
            }

            final String alias;
            try {
                alias = currentMapper.aliasForSystemAttribute("id");
            } catch (final RuntimeException e) {
                throw ssoptimizer$referenceAttributeFailure(
                        "Mapper 解析系统属性 id 失败, mapper=" + currentMapper.getClass().getName(), item, e);
            }
            if (alias == null) {
                throw ssoptimizer$referenceAttributeFailure(
                        "Mapper 未提供系统属性 id 的别名, mapper=" + currentMapper.getClass().getName(), item, null);
            }
            state.idAttributeAlias = alias;
            state.idAliasInitialized = true;
        }
        if (writer == null) {
            throw ssoptimizer$referenceAttributeFailure("TreeMarshaller.writer 为 null", item, null);
        }
        writer.addAttribute(state.idAttributeAlias, item.toString());
    }

    @Unique
    private IllegalStateException ssoptimizer$referenceAttributeFailure(final String reason,
                                                                        final Object item,
                                                                        final Throwable cause) {
        final String itemType = item == null ? "null" : item.getClass().getName();
        final IllegalStateException failure = new IllegalStateException(reason + ", itemType=" + itemType, cause);
        SSOPTIMIZER_LOGGER.error("[SSOptimizer] XStream 引用 ID 属性处理失败: " + failure.getMessage(), failure);
        return failure;
    }
}
