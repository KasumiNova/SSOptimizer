package github.kasuminova.ssomagiclib.pipeline;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class PaintjobSpecIndex<T> {

    private final Map<String, T> byId = new HashMap<>();

    private long specVersion;
    private long indexedVersion  = -1L;
    private int  indexedListSize = -1;

    public void invalidate() {
        specVersion++;
    }

    boolean needsRebuild(int specListSize) {
        return indexedVersion != specVersion || indexedListSize != specListSize;
    }

    public @Nullable T findById(String id, List<? extends @Nullable T> specs, Function<T, String> idExtractor) {
        ensureIndexed(specs, idExtractor);
        return byId.get(id);
    }

    public List<T> resolveAll(Iterable<String> ids, List<? extends @Nullable T> specs, Function<T, String> idExtractor) {
        if (ids instanceof Collection<?> collection && collection.isEmpty()) {
            return new ArrayList<>();
        }
        ensureIndexed(specs, idExtractor);
        int initialCapacity = ids instanceof Collection<?> collection
                ? Math.min(collection.size(), byId.size())
                : 16;
        List<T> result = new ArrayList<>(initialCapacity);
        for (String id : ids) {
            T spec = byId.get(id);
            if (spec != null) {
                result.add(spec);
            }
        }
        return result;
    }

    private void ensureIndexed(List<? extends @Nullable T> specs, Function<T, String> idExtractor) {
        int size = specs.size();
        if (!needsRebuild(size)) {
            return;
        }
        byId.clear();
        for (int i = 0; i < size; i++) {
            T spec = specs.get(i);
            if (spec == null) {
                continue;
            }
            // 使用 putIfAbsent 保持与原版 firstOrNull 一致的首次出现优先顺序。
            byId.putIfAbsent(idExtractor.apply(spec), spec);
        }
        indexedVersion = specVersion;
        indexedListSize = size;
    }

}
