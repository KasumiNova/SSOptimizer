package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConverterLookup;
import com.thoughtworks.xstream.core.AbstractReferenceMarshaller;
import com.thoughtworks.xstream.core.ReferencingMarshallingContext;
import com.thoughtworks.xstream.core.TreeMarshaller;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.io.path.Path;
import com.thoughtworks.xstream.mapper.Mapper;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlWriter;
import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ID_REFERENCES 模式下替代 ObjectIdDictionary 与 PathTracker 的高速序列化状态。
 * 使用强引用开放寻址表按前序节点编号追踪对象引用，并复用单个上下文对象避免逐对象分配。
 */
public final class FastReferenceByIdState implements ReferencingMarshallingContext, FastReferenceMarshallerAccess {

    private static final int DEFAULT_INITIAL_CAPACITY  = 1_024;
    private static final int MIN_TRACKED_CAPACITY      = 64;
    private static final int MAX_PREALLOCATED_CAPACITY = 2_097_152;

    private static final float LOAD_FACTOR = 0.65f;

    private static final int INITIAL_CONTEXT_STACK_DEPTH = 64;

    private static final long MISSING    = -1L;
    private static final Path EMPTY_PATH = new Path(".");

    private static final ConcurrentHashMap<Class<?>, Integer> EXPECTED_COUNT_BY_ROOT = new ConcurrentHashMap<>();

    private final TreeMarshaller  owner;
    private final ConverterLookup converterLookup;

    private final @Nullable ConverterLookupVersioned versionedLookup;

    private final Mapper mapper;

    private final HierarchicalStreamWriter writer;
    private final NodeIdAwareWriter        nodeIdWriter;

    private final @Nullable FastUtf8XmlWriter fastXmlWriter;

    private final @Nullable String  idAttrAlias;
    private final byte @Nullable [] encodedIdAttrPrefix;
    private final @Nullable String  refAttrAlias;
    private final byte @Nullable [] encodedRefAttrPrefix;

    private @Nullable Reference2LongOpenHashMap<Object> references;
    private @Nullable ReferenceOpenHashSet<Object>      implicitElements;

    private final Reference2BooleanOpenHashMap<Class<?>> immutableTypeCache;

    private int nextReferenceId;
    private int lastNodeId = -1;

    private int[] ctxRefIdStack  = new int[INITIAL_CONTEXT_STACK_DEPTH];
    private int[] ctxNodeIdStack = new int[INITIAL_CONTEXT_STACK_DEPTH];
    private int   ctxDepth;

    public FastReferenceByIdState(final TreeMarshaller owner,
                                  final ConverterLookup converterLookup,
                                  final Mapper mapper,
                                  final HierarchicalStreamWriter writer,
                                  final NodeIdAwareWriter nodeIdWriter,
                                  final int initialReferenceId) {
        this.owner = owner;
        this.converterLookup = converterLookup;
        this.versionedLookup = converterLookup instanceof ConverterLookupVersioned versioned ? versioned : null;
        this.mapper = mapper;
        this.writer = writer;
        this.fastXmlWriter = writer instanceof FastUtf8XmlWriter fast ? fast : null;
        this.nodeIdWriter = nodeIdWriter;
        this.nextReferenceId = initialReferenceId;

        this.idAttrAlias = mapper.aliasForSystemAttribute("id");
        this.encodedIdAttrPrefix = this.idAttrAlias != null ? XmlUtf8NameCache.encodeAttrPrefix(this.idAttrAlias) : null;
        this.refAttrAlias = mapper.aliasForSystemAttribute("reference");
        this.encodedRefAttrPrefix = this.refAttrAlias != null ? XmlUtf8NameCache.encodeAttrPrefix(this.refAttrAlias) : null;

        this.immutableTypeCache = new Reference2BooleanOpenHashMap<>(64, 0.5f);
    }

    public void prepareForRoot(final @Nullable Object root) {
        if (this.references != null) {
            return;
        }
        final int expected = root != null
                ? EXPECTED_COUNT_BY_ROOT.getOrDefault(root.getClass(), DEFAULT_INITIAL_CAPACITY)
                : DEFAULT_INITIAL_CAPACITY;
        this.references = new Reference2LongOpenHashMap<>(expected, LOAD_FACTOR);
        this.references.defaultReturnValue(MISSING);
    }

    private Reference2LongOpenHashMap<Object> ensureReferences() {
        Reference2LongOpenHashMap<Object> map = this.references;
        if (map == null) {
            map = new Reference2LongOpenHashMap<>(DEFAULT_INITIAL_CAPACITY, LOAD_FACTOR);
            map.defaultReturnValue(MISSING);
            this.references = map;
        }
        return map;
    }

    public void convert(final Object item, final Converter converter) {
        if (ssoptimizer$isImmutableValueType(item.getClass())) {
            converter.marshal(item, writer, this);
            return;
        }

        final Reference2LongOpenHashMap<Object> refMap = ensureReferences();
        final int currentNodeId = nodeIdWriter.ssoptimizer$currentNodeId();
        final long existing = refMap.getLong(item);
        if (existing != MISSING) {
            final int existingNodeId = (int) existing;
            if (existingNodeId != currentNodeId) {
                final int existingRefId = (int) (existing >>> 32);
                writeReferenceAttribute(existingRefId);
                return;
            }
        }

        final int newRefId = existing == MISSING ? nextReferenceId++ : (int) (existing >>> 32);
        // 在前序 DFS 节点编号下，当前仍处于打开状态的节点是 lastNode 的祖先或自身等价于 lastNodeId >= currentNodeId。
        if (lastNodeId < currentNodeId) {
            writeIdAttribute(newRefId);
            lastNodeId = currentNodeId;
            refMap.put(item, pack(newRefId, currentNodeId));
        }

        pushContextFrame(newRefId, currentNodeId);
        try {
            converter.marshal(item, writer, this);
        } finally {
            ctxDepth--;
        }
    }

    public void recordCompletionStats(final @Nullable Object root) {
        if (root == null || references == null) {
            return;
        }
        final int size = references.size();
        final int nextExpected = Math.max(MIN_TRACKED_CAPACITY,
                Math.min(MAX_PREALLOCATED_CAPACITY, size + (size >>> 3)));
        EXPECTED_COUNT_BY_ROOT.put(root.getClass(), nextExpected);
    }

    public int referenceCount() {
        return references == null ? 0 : references.size();
    }

    @Override
    public ConverterLookup ssoptimizer$converterLookup() {
        return converterLookup;
    }

    @Override
    public int ssoptimizer$converterVersion() {
        return versionedLookup != null ? versionedLookup.ssoptimizer$converterVersion() : 0;
    }

    @Override
    public boolean ssoptimizer$isImmutableValueType(final Class<?> type) {
        if (immutableTypeCache.containsKey(type)) {
            return immutableTypeCache.getBoolean(type);
        }
        final boolean immutable = mapper.isImmutableValueType(type);
        immutableTypeCache.put(type, immutable);
        return immutable;
    }

    @Override
    public void ssoptimizer$convertKnown(final Object item, final Converter converter) {
        convert(item, converter);
    }

    @Override
    public void convertAnother(final Object nextItem) {
        owner.convertAnother(nextItem);
    }

    @Override
    public void convertAnother(final Object nextItem, final Converter converter) {
        owner.convertAnother(nextItem, converter);
    }

    @Override
    public @Nullable Object get(final Object key) {
        return owner.get(key);
    }

    @Override
    public void put(final Object key, final @Nullable Object value) {
        owner.put(key, value);
    }

    @Override
    public Iterator keys() {
        return owner.keys();
    }

    @Override
    public Path currentPath() {
        return EMPTY_PATH;
    }

    @Override
    public Object lookupReference(final Object item) {
        final long packed = ensureReferences().getLong(item);
        if (packed == MISSING) {
            throw new NullPointerException("Reference not found for item: " + item);
        }
        return XStreamReferenceIdHelper.nextReferenceId((int) (packed >>> 32));
    }

    @Override
    public void replace(final Object original, final Object replacement) {
        if (ctxDepth == 0) {
            throw new IllegalStateException("replace() called outside active marshal frame");
        }
        final int frame = ctxDepth - 1;
        ensureReferences().put(replacement, pack(ctxRefIdStack[frame], ctxNodeIdStack[frame]));
    }

    @Override
    public void registerImplicit(final Object item) {
        if (implicitElements == null) {
            implicitElements = new ReferenceOpenHashSet<>(64, 0.65f);
        }
        if (!implicitElements.add(item)) {
            throw new AbstractReferenceMarshaller.ReferencedImplicitElementException(item, EMPTY_PATH);
        }
    }

    private void pushContextFrame(final int refId, final int nodeId) {
        if (ctxDepth == ctxRefIdStack.length) {
            final int nextCapacity = ctxRefIdStack.length * 2;
            ctxRefIdStack = Arrays.copyOf(ctxRefIdStack, nextCapacity);
            ctxNodeIdStack = Arrays.copyOf(ctxNodeIdStack, nextCapacity);
        }
        ctxRefIdStack[ctxDepth] = refId;
        ctxNodeIdStack[ctxDepth] = nodeId;
        ctxDepth++;
    }

    private void writeIdAttribute(final int refId) {
        if (fastXmlWriter != null) {
            if (encodedIdAttrPrefix != null) {
                fastXmlWriter.addEncodedIdAttribute(encodedIdAttrPrefix, refId);
            }
            return;
        }
        if (idAttrAlias != null) {
            writer.addAttribute(idAttrAlias, XStreamReferenceIdHelper.nextReferenceId(refId));
        }
    }

    private void writeReferenceAttribute(final int refId) {
        if (fastXmlWriter != null) {
            if (encodedRefAttrPrefix != null) {
                fastXmlWriter.addEncodedIdAttribute(encodedRefAttrPrefix, refId);
            }
            return;
        }
        if (refAttrAlias != null) {
            writer.addAttribute(refAttrAlias, XStreamReferenceIdHelper.nextReferenceId(refId));
        }
    }

    private static long pack(final int refId, final int nodeId) {
        return (((long) refId) << 32) | (nodeId & 0xFFFFFFFFL);
    }

}
