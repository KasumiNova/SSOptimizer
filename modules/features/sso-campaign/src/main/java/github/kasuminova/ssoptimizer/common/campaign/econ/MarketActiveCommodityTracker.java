package github.kasuminova.ssoptimizer.common.campaign.econ;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 追踪市场中需要推进临时修正或刷新事件修正的活跃商品集合。
 * 读档或新建市场首次推进时全量绑定并登记，后续仅迭代活跃项，待全部临时修正清空后自动移出。
 */
public final class MarketActiveCommodityTracker<C> {

    private final LinkedHashSet<C> active = new LinkedHashSet<>(4);

    private boolean initialized;
    private int     boundSize = -1;

    private @Nullable Object boundFirst;
    private @Nullable Object boundLast;

    public boolean isInitializedFor(final List<? extends @Nullable C> commodities) {
        if (!initialized) {
            return false;
        }
        final int size = commodities.size();
        if (boundSize != size) {
            return false;
        }
        if (size == 0) {
            return boundFirst == null && boundLast == null;
        }
        return commodities.get(0) == boundFirst && commodities.get(size - 1) == boundLast;
    }

    public void reset() {
        active.clear();
        initialized = false;
        boundSize = -1;
        boundFirst = null;
        boundLast = null;
    }

    public void initialize(final List<? extends @Nullable C> allCommodities,
                           final Consumer<? super C> binder,
                           final Predicate<? super C> initiallyActive) {
        active.clear();
        initialized = true;
        final int size = allCommodities.size();
        boundSize = size;
        boundFirst = size > 0 ? allCommodities.get(0) : null;
        boundLast = size > 0 ? allCommodities.get(size - 1) : null;
        for (int i = 0; i < size; i++) {
            final C commodity = allCommodities.get(i);
            if (commodity == null) {
                continue;
            }
            binder.accept(commodity);
            if (initiallyActive.test(commodity)) {
                active.add(commodity);
            }
        }
    }

    public void markActive(final @Nullable C commodity) {
        if (commodity != null) {
            active.add(commodity);
        }
    }

    public boolean isEmpty() {
        return active.isEmpty();
    }

    public int activeCount() {
        return active.size();
    }

    /**
     * 快照并推进当前全部活跃项；若推进后不再保留临时修正则移出活跃集合。
     * 推进回调内部新标记活跃的条目会在下一次推进时自然保留。
     */
    public void advanceActive(final Consumer<? super C> advancer,
                              final Predicate<? super C> stillNeedsAdvance) {
        if (active.isEmpty()) {
            return;
        }
        final List<C> snapshot = new ArrayList<>(active);
        for (final C commodity : snapshot) {
            advancer.accept(commodity);
            if (!stillNeedsAdvance.test(commodity)) {
                active.remove(commodity);
            }
        }
    }

}
