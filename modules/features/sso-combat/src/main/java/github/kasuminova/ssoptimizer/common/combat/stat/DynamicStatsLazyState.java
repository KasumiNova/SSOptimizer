package github.kasuminova.ssoptimizer.common.combat.stat;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;

public final class DynamicStatsLazyState {

    // SpongeMixin 禁止 NEW 重定向返回 null，构造阶段借此静态占位并在返回前清零。
    public static final HashMap<?, ?> SKIP_SENTINEL = new HashMap<>(0);

    public volatile @Nullable ConcurrentHashMap<String, MutableStat> concurrentStats;
    public volatile @Nullable ConcurrentHashMap<String, StatBonus>   concurrentMods;

    public volatile boolean statsReady;
    public volatile boolean modsReady;

    public DynamicStatsLazyState(final boolean initialReady) {
        this.statsReady = initialReady;
        this.modsReady = initialReady;
    }

}
