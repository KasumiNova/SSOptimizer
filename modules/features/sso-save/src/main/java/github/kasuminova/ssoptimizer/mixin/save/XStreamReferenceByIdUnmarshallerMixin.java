package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.converters.ConversionException;
import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConverterLookup;
import com.thoughtworks.xstream.converters.DataHolder;
import com.thoughtworks.xstream.core.AbstractReferenceUnmarshaller;
import com.thoughtworks.xstream.core.util.FastStack;
import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.mapper.Mapper;
import com.thoughtworks.xstream.security.AbstractSecurityException;
import github.kasuminova.ssoptimizer.common.save.xstream.FastIdLookupTable;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceByIdUnmarshallerState;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceUnmarshallerAccess;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamAbstractReferenceUnmarshallerAccessor;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamTreeUnmarshallerAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.thoughtworks.xstream.core.ReferenceByIdUnmarshaller")
public abstract class XStreamReferenceByIdUnmarshallerMixin extends AbstractReferenceUnmarshaller
        implements FastReferenceUnmarshallerAccess {
    @Unique
    private FastReferenceByIdUnmarshallerState ssoptimizer$unmarshalState;

    protected XStreamReferenceByIdUnmarshallerMixin(final Object root,
                                                    final HierarchicalStreamReader reader,
                                                    final ConverterLookup converterLookup,
                                                    final Mapper mapper) {
        super(root, reader, converterLookup, mapper);
    }

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void ssoptimizer$initFastUnmarshaller(final Object root,
                                                  final HierarchicalStreamReader reader,
                                                  final ConverterLookup lookup,
                                                  final Mapper mapper,
                                                  final CallbackInfo ci) {
        this.ssoptimizer$unmarshalState = new FastReferenceByIdUnmarshallerState(lookup, mapper);

        final XStreamAbstractReferenceUnmarshallerAccessor parent =
                (XStreamAbstractReferenceUnmarshallerAccessor) (Object) this;
        parent.ssoptimizer$setValues(null);
        parent.ssoptimizer$setParentStack(null);
    }

    @Override
    public Object start(final DataHolder dataHolder) {
        final Class<?> rootType = getMapper().realClass(reader.getNodeName());
        this.ssoptimizer$unmarshalState.prepareValuesForRoot(rootType);
        try {
            return super.start(dataHolder);
        } finally {
            this.ssoptimizer$unmarshalState.recordCompletionStats(rootType);
        }
    }

    @Override
    protected Object convert(final Object parent, final Class type, final Converter converter) {
        final FastReferenceByIdUnmarshallerState state = this.ssoptimizer$unmarshalState;
        final FastIdLookupTable valuesTable = state.ensureValues();
        state.recordParentIfAbsent(valuesTable, parent);

        final String refAlias = state.refAttrAlias();
        final String reference = refAlias == null ? null : reader.getAttribute(refAlias);
        final boolean isReferenceable = state.isReferenceable(type, getMapper());
        if (reference != null) {
            final Object cache = isReferenceable ? valuesTable.get(reference) : null;
            if (cache == null) {
                final ConversionException ex = new ConversionException("Invalid reference");
                ex.add("reference", reference);
                ex.add("referenced-type", type.getName());
                ex.add("referenceable", Boolean.toString(isReferenceable));
                throw ex;
            }
            return cache == FastReferenceByIdUnmarshallerState.NULL_SENTINEL ? null : cache;
        }
        if (!isReferenceable) {
            return ssoptimizer$convertTree(parent, type, converter);
        }

        final String idAlias = state.idAttrAlias();
        final String currentReferenceKey = idAlias == null ? null : reader.getAttribute(idAlias);
        state.pushParentRef(currentReferenceKey);
        Object localResult = null;
        try {
            localResult = ssoptimizer$convertTree(parent, type, converter);
            return localResult;
        } finally {
            if (currentReferenceKey != null) {
                valuesTable.put(currentReferenceKey,
                        localResult == null ? FastReferenceByIdUnmarshallerState.NULL_SENTINEL : localResult);
            }
            state.popParentRef();
        }
    }

    @Unique
    private Object ssoptimizer$convertTree(final Object parent, final Class type, final Converter converter) {
        final XStreamTreeUnmarshallerAccessor tree = (XStreamTreeUnmarshallerAccessor) (Object) this;
        final FastStack types = tree.ssoptimizer$getTypes();
        types.push(type);
        try {
            return converter.unmarshal(reader, this);
        } catch (final ConversionException ex) {
            tree.ssoptimizer$addInformationTo(ex, type, converter, parent);
            throw ex;
        } catch (final AbstractSecurityException ex) {
            throw ex;
        } catch (final RuntimeException ex) {
            final ConversionException conversionException = new ConversionException(ex);
            tree.ssoptimizer$addInformationTo(conversionException, type, converter, parent);
            throw conversionException;
        } finally {
            types.popSilently();
        }
    }

    @Override
    public ConverterLookup ssoptimizer$converterLookup() {
        return this.ssoptimizer$unmarshalState.converterLookup();
    }

    @Override
    public int ssoptimizer$converterVersion() {
        return this.ssoptimizer$unmarshalState.converterVersion();
    }

    @Override
    public boolean ssoptimizer$isReferenceable(final Class<?> type) {
        return this.ssoptimizer$unmarshalState.isReferenceable(type, getMapper());
    }

    @Override
    public String ssoptimizer$refAttrAlias() {
        return this.ssoptimizer$unmarshalState.refAttrAlias();
    }

    @Override
    public Object ssoptimizer$convertKnown(final Object parent, final Class<?> type, final Converter converter) {
        return convert(parent, type, converter);
    }
}
