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
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.thoughtworks.xstream.core.ReferenceByIdUnmarshaller")
public abstract class XStreamReferenceByIdUnmarshallerMixin extends AbstractReferenceUnmarshaller
        implements
            FastReferenceUnmarshallerAccess {

    @Unique
    private @Nullable FastReferenceByIdUnmarshallerState ssoptimizer$unmarshalState;

    protected XStreamReferenceByIdUnmarshallerMixin(final @Nullable Object root,
                                                    final HierarchicalStreamReader reader,
                                                    final ConverterLookup converterLookup,
                                                    final Mapper mapper) {
        super(root, reader, converterLookup, mapper);
    }

    @Unique
    private FastReferenceByIdUnmarshallerState ssoptimizer$requireState() {
        final FastReferenceByIdUnmarshallerState state = this.ssoptimizer$unmarshalState;
        if (state == null) {
            throw new IllegalStateException("FastReferenceByIdUnmarshallerState 尚未初始化");
        }
        return state;
    }

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void ssoptimizer$initFastUnmarshaller(final @Nullable Object root,
                                                  final HierarchicalStreamReader reader,
                                                  final ConverterLookup lookup,
                                                  final Mapper mapper,
                                                  final CallbackInfo ci) {
        this.ssoptimizer$unmarshalState = new FastReferenceByIdUnmarshallerState(lookup, mapper);

        final XStreamAbstractReferenceUnmarshallerAccessor parent = (XStreamAbstractReferenceUnmarshallerAccessor) (Object) this;
        parent.ssoptimizer$setValues(null);
        parent.ssoptimizer$setParentStack(null);
    }

    @Override
    public @Nullable Object start(final @Nullable DataHolder dataHolder) {
        final FastReferenceByIdUnmarshallerState state = ssoptimizer$requireState();
        final Class<?> rootType = getMapper().realClass(reader.getNodeName());
        state.prepareValuesForRoot(rootType);
        try {
            return super.start(dataHolder);
        } finally {
            state.recordCompletionStats(rootType);
        }
    }

    @Override
    protected @Nullable Object convert(final @Nullable Object parent, final Class type, final Converter converter) {
        final FastReferenceByIdUnmarshallerState state = ssoptimizer$requireState();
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
    private @Nullable Object ssoptimizer$convertTree(final @Nullable Object parent, final Class type, final Converter converter) {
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
        return ssoptimizer$requireState().converterLookup();
    }

    @Override
    public int ssoptimizer$converterVersion() {
        return ssoptimizer$requireState().converterVersion();
    }

    @Override
    public boolean ssoptimizer$isReferenceable(final Class<?> type) {
        return ssoptimizer$requireState().isReferenceable(type, getMapper());
    }

    @Override
    public @Nullable String ssoptimizer$refAttrAlias() {
        return ssoptimizer$requireState().refAttrAlias();
    }

    @Override
    public @Nullable Object ssoptimizer$convertKnown(final @Nullable Object parent, final Class<?> type, final Converter converter) {
        return convert(parent, type, converter);
    }

}
