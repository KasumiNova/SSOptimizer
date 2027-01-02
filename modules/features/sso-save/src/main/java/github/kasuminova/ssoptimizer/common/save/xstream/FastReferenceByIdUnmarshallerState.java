package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.ConverterLookup;
import com.thoughtworks.xstream.mapper.Mapper;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

public final class FastReferenceByIdUnmarshallerState {

    public static final Object NULL_SENTINEL    = new Object();
    private static final int   DEFAULT_CAPACITY = 1_024;

    private static final ConcurrentHashMap<Class<?>, Integer> EXPECTED_BY_ROOT = new ConcurrentHashMap<>();

    private @Nullable FastIdLookupTable values;

    private @Nullable String[] parentStack;

    private int parentDepth;

    private final @Nullable String refAttrAlias;
    private final @Nullable String idAttrAlias;

    private final Reference2BooleanOpenHashMap<Class<?>> referenceableCache;

    private final ConverterLookup converterLookup;

    private final @Nullable ConverterLookupVersioned versionedLookup;

    public FastReferenceByIdUnmarshallerState(final ConverterLookup lookup, final Mapper mapper) {
        this.refAttrAlias = mapper.aliasForSystemAttribute("reference");
        this.idAttrAlias = mapper.aliasForSystemAttribute("id");
        this.parentStack = new @Nullable String[32];
        this.referenceableCache = new Reference2BooleanOpenHashMap<>(64, 0.5f);
        this.converterLookup = lookup;
        this.versionedLookup = lookup instanceof ConverterLookupVersioned versioned ? versioned : null;
    }

    public void prepareValuesForRoot(final Class<?> rootType) {
        final int expected = EXPECTED_BY_ROOT.getOrDefault(rootType, DEFAULT_CAPACITY);
        this.values = new FastIdLookupTable(expected);
    }

    public void recordCompletionStats(final Class<?> rootType) {
        if (this.values != null) {
            final int count = this.values.size();
            if (count >= 64) {
                EXPECTED_BY_ROOT.put(rootType, count + (count >>> 3));
            }
        }
    }

    public FastIdLookupTable ensureValues() {
        FastIdLookupTable table = this.values;
        if (table == null) {
            table = new FastIdLookupTable(DEFAULT_CAPACITY);
            this.values = table;
        }
        return table;
    }

    public void recordParentIfAbsent(final FastIdLookupTable valuesTable, final @Nullable Object parent) {
        if (this.parentDepth > 0) {
            final String parentRefKey = this.parentStack[this.parentDepth - 1];
            if (parentRefKey != null && !valuesTable.containsKey(parentRefKey)) {
                valuesTable.put(parentRefKey, parent != null ? parent : NULL_SENTINEL);
            }
        }
    }

    public void pushParentRef(final @Nullable String currentReferenceKey) {
        if (this.parentDepth == this.parentStack.length) {
            this.parentStack = Arrays.copyOf(this.parentStack, this.parentStack.length * 2);
        }
        this.parentStack[this.parentDepth++] = currentReferenceKey;
    }

    public void popParentRef() {
        this.parentStack[--this.parentDepth] = null;
    }

    public boolean isReferenceable(final Class<?> type, final Mapper mapper) {
        if (this.referenceableCache.containsKey(type)) {
            return this.referenceableCache.getBoolean(type);
        }
        final boolean ref = mapper.isReferenceable(type);
        this.referenceableCache.put(type, ref);
        return ref;
    }

    public ConverterLookup converterLookup() {
        return this.converterLookup;
    }

    public int converterVersion() {
        return this.versionedLookup != null ? this.versionedLookup.ssoptimizer$converterVersion() : 0;
    }

    public @Nullable String refAttrAlias() {
        return this.refAttrAlias;
    }

    public @Nullable String idAttrAlias() {
        return this.idAttrAlias;
    }

}
