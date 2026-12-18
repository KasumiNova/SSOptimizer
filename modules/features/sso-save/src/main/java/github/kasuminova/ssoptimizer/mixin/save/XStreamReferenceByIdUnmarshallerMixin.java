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
import github.kasuminova.ssoptimizer.common.save.xstream.ConverterLookupVersioned;
import github.kasuminova.ssoptimizer.common.save.xstream.FastIdLookupTable;
import github.kasuminova.ssoptimizer.common.save.xstream.FastReferenceUnmarshallerAccess;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamAbstractReferenceUnmarshallerAccessor;
import github.kasuminova.ssoptimizer.mixin.save.accessor.XStreamTreeUnmarshallerAccessor;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(targets = "com.thoughtworks.xstream.core.ReferenceByIdUnmarshaller")
public abstract class XStreamReferenceByIdUnmarshallerMixin extends AbstractReferenceUnmarshaller
        implements FastReferenceUnmarshallerAccess {
    @Unique
    private static final Object SSOPTIMIZER_NULL_SENTINEL = new Object();

    @Unique
    private static final int SSOPTIMIZER_DEFAULT_CAPACITY = 1_024;

    @Unique
    private static final ConcurrentHashMap<Class<?>, Integer> SSOPTIMIZER_EXPECTED_BY_ROOT = new ConcurrentHashMap<>();

    @Unique
    private FastIdLookupTable ssoptimizer$values;

    @Unique
    private String[] ssoptimizer$parentStack;

    @Unique
    private int ssoptimizer$parentDepth;

    @Unique
    private String ssoptimizer$refAttrAlias;

    @Unique
    private String ssoptimizer$idAttrAlias;

    @Unique
    private Reference2BooleanOpenHashMap<Class<?>> ssoptimizer$referenceableCache;

    @Unique
    private ConverterLookup ssoptimizer$converterLookup;

    @Unique
    private ConverterLookupVersioned ssoptimizer$versionedLookup;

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
        this.ssoptimizer$refAttrAlias = mapper.aliasForSystemAttribute("reference");
        this.ssoptimizer$idAttrAlias = mapper.aliasForSystemAttribute("id");
        this.ssoptimizer$parentStack = new String[32];
        this.ssoptimizer$referenceableCache = new Reference2BooleanOpenHashMap<>(64, 0.5f);
        this.ssoptimizer$converterLookup = lookup;
        this.ssoptimizer$versionedLookup = lookup instanceof ConverterLookupVersioned versioned ? versioned : null;

        final XStreamAbstractReferenceUnmarshallerAccessor parent =
                (XStreamAbstractReferenceUnmarshallerAccessor) (Object) this;
        parent.ssoptimizer$setValues(null);
        parent.ssoptimizer$setParentStack(null);
    }

    @Override
    public Object start(final DataHolder dataHolder) {
        final Class<?> rootType = getMapper().realClass(reader.getNodeName());
        final int expected = SSOPTIMIZER_EXPECTED_BY_ROOT.getOrDefault(rootType, SSOPTIMIZER_DEFAULT_CAPACITY);
        this.ssoptimizer$values = new FastIdLookupTable(expected);
        try {
            return super.start(dataHolder);
        } finally {
            if (this.ssoptimizer$values != null) {
                final int count = this.ssoptimizer$values.size();
                if (count >= 64) {
                    SSOPTIMIZER_EXPECTED_BY_ROOT.put(rootType, count + (count >>> 3));
                }
            }
        }
    }

    @Override
    protected Object convert(final Object parent, final Class type, final Converter converter) {
        FastIdLookupTable valuesTable = this.ssoptimizer$values;
        if (valuesTable == null) {
            valuesTable = new FastIdLookupTable(SSOPTIMIZER_DEFAULT_CAPACITY);
            this.ssoptimizer$values = valuesTable;
        }

        if (ssoptimizer$parentDepth > 0) {
            final String parentRefKey = ssoptimizer$parentStack[ssoptimizer$parentDepth - 1];
            if (parentRefKey != null && !valuesTable.containsKey(parentRefKey)) {
                valuesTable.put(parentRefKey, parent != null ? parent : SSOPTIMIZER_NULL_SENTINEL);
            }
        }

        final String reference = ssoptimizer$refAttrAlias == null ? null : reader.getAttribute(ssoptimizer$refAttrAlias);
        final boolean isReferenceable = ssoptimizer$isReferenceable(type);
        if (reference != null) {
            final Object cache = isReferenceable ? valuesTable.get(reference) : null;
            if (cache == null) {
                final ConversionException ex = new ConversionException("Invalid reference");
                ex.add("reference", reference);
                ex.add("referenced-type", type.getName());
                ex.add("referenceable", Boolean.toString(isReferenceable));
                throw ex;
            }
            return cache == SSOPTIMIZER_NULL_SENTINEL ? null : cache;
        }
        if (!isReferenceable) {
            return ssoptimizer$convertTree(parent, type, converter);
        }

        final String currentReferenceKey = ssoptimizer$idAttrAlias == null
                ? null
                : reader.getAttribute(ssoptimizer$idAttrAlias);
        if (ssoptimizer$parentDepth == ssoptimizer$parentStack.length) {
            ssoptimizer$parentStack = Arrays.copyOf(ssoptimizer$parentStack, ssoptimizer$parentStack.length * 2);
        }
        ssoptimizer$parentStack[ssoptimizer$parentDepth++] = currentReferenceKey;
        Object localResult = null;
        try {
            localResult = ssoptimizer$convertTree(parent, type, converter);
            return localResult;
        } finally {
            if (currentReferenceKey != null) {
                valuesTable.put(currentReferenceKey,
                        localResult == null ? SSOPTIMIZER_NULL_SENTINEL : localResult);
            }
            ssoptimizer$parentStack[--ssoptimizer$parentDepth] = null;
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
        return this.ssoptimizer$converterLookup;
    }

    @Override
    public int ssoptimizer$converterVersion() {
        return ssoptimizer$versionedLookup != null ? ssoptimizer$versionedLookup.ssoptimizer$converterVersion() : 0;
    }

    @Override
    public boolean ssoptimizer$isReferenceable(final Class<?> type) {
        if (ssoptimizer$referenceableCache.containsKey(type)) {
            return ssoptimizer$referenceableCache.getBoolean(type);
        }
        final boolean ref = getMapper().isReferenceable(type);
        ssoptimizer$referenceableCache.put(type, ref);
        return ref;
    }

    @Override
    public String ssoptimizer$refAttrAlias() {
        return ssoptimizer$refAttrAlias;
    }

    @Override
    public Object ssoptimizer$convertKnown(final Object parent, final Class<?> type, final Converter converter) {
        return convert(parent, type, converter);
    }
}
