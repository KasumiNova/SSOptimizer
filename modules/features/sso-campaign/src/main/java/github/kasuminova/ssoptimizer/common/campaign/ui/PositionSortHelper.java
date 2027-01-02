package github.kasuminova.ssoptimizer.common.campaign.ui;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * 按兄弟锚点做稳定拓扑排序。
 * 非兄弟锚点与循环依赖保持原版异常；输入已有序时跳过列表重建。
 */
public final class PositionSortHelper {

    static final int SMALL_SET_THRESHOLD = 16;

    private PositionSortHelper() {
    }

    public static <T> void sortByAnchor(final List<T> items, final Function<T, @Nullable T> anchorOf) {
        final int count = items.size();
        if (count == 0) {
            return;
        }
        if (count == 1) {
            final T only = items.get(0);
            final T anchor = anchorOf.apply(only);
            if (anchor != null) {
                if (Objects.equals(anchor, only)) {
                    throw new RuntimeException("Circular dependency of sibling positions detected");
                }
                throw new RuntimeException("May only anchor on siblings");
            }
            return;
        }

        @SuppressWarnings("unchecked") final T[] snapshot = (T[]) items.toArray();
        final int[] anchorIndex = new int[count];
        boolean alreadySorted = true;
        boolean hasDuplicate = false;

        if (count < SMALL_SET_THRESHOLD) {
            for (int i = 0; i < count; i++) {
                final T item = snapshot[i];
                if (!hasDuplicate) {
                    for (int j = 0; j < i; j++) {
                        if (Objects.equals(snapshot[j], item)) {
                            hasDuplicate = true;
                            break;
                        }
                    }
                }
                final T anchor = anchorOf.apply(item);
                if (anchor == null) {
                    anchorIndex[i] = -1;
                } else {
                    int found = -1;
                    for (int j = 0; j < count; j++) {
                        if (Objects.equals(snapshot[j], anchor)) {
                            found = j;
                            break;
                        }
                    }
                    if (found < 0) {
                        throw new RuntimeException("May only anchor on siblings");
                    }
                    anchorIndex[i] = found;
                    if (found >= i) {
                        alreadySorted = false;
                    }
                }
            }
        } else {
            final HashMap<T, Integer> indexMap = new HashMap<>(count * 2);
            for (int i = 0; i < count; i++) {
                if (indexMap.putIfAbsent(snapshot[i], i) != null) {
                    hasDuplicate = true;
                }
            }
            for (int i = 0; i < count; i++) {
                final T anchor = anchorOf.apply(snapshot[i]);
                if (anchor == null) {
                    anchorIndex[i] = -1;
                } else {
                    final Integer found = indexMap.get(anchor);
                    if (found == null) {
                        throw new RuntimeException("May only anchor on siblings");
                    }
                    anchorIndex[i] = found;
                    if (found >= i) {
                        alreadySorted = false;
                    }
                }
            }
        }

        if (hasDuplicate) {
            throw new RuntimeException("Circular dependency of sibling positions detected");
        }
        if (alreadySorted) {
            return;
        }

        final boolean[] placed = new boolean[count];
        final List<T> sorted = new ArrayList<>(count);
        while (sorted.size() < count) {
            boolean progressed = false;
            for (int i = 0; i < count; i++) {
                if (placed[i]) {
                    continue;
                }
                final int dep = anchorIndex[i];
                if (dep < 0 || placed[dep]) {
                    placed[i] = true;
                    sorted.add(snapshot[i]);
                    progressed = true;
                }
            }
            if (!progressed) {
                throw new RuntimeException("Circular dependency of sibling positions detected");
            }
        }

        items.clear();
        items.addAll(sorted);
    }

}
