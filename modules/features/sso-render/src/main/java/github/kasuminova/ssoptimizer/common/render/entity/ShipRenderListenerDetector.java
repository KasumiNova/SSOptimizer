package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ListenerRegistryAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ObjectRepositoryAccessor;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * 检测 0.985+ 新增的全局 {@code ShipRenderListener} 是否在当前战斗注册。
 * 通过 Mixin Accessor 无反射遍历 {@link ObjectRepository} 的监听器类型表，
 * 首次命中后缓存该类型引用，随后直接走 O(1) 的 {@code hasListenerOfClass} 查询。
 */
public final class ShipRenderListenerDetector {

    private static final String SHIP_RENDER_LISTENER_NAME = "com.fs.starfarer.api.combat.listeners.ShipRenderListener";

    private static volatile @Nullable Class<?> cachedListenerClass;

    private ShipRenderListenerDetector() {
    }

    public static boolean hasActiveGlobalListener(final @Nullable CombatEngine engine) {
        if (engine == null) {
            return false;
        }
        final CombatListenerManagerAPI manager = engine.getListenerManager();
        if (manager == null) {
            return false;
        }
        final Class<?> cached = cachedListenerClass;
        if (cached != null) {
            return manager.hasListenerOfClass(cached);
        }
        if (!(manager instanceof ListenerRegistryAccessor regAcc)) {
            return false;
        }
        final ObjectRepository repo = regAcc.ssoptimizer$getRepository();
        if (repo == null || repo.isEmpty()) {
            return false;
        }
        final Map<?, ?> lists = ((ObjectRepositoryAccessor) repo).ssoptimizer$getLists();
        if (lists == null || lists.isEmpty()) {
            return false;
        }
        for (final Map.Entry<?, ?> entry : lists.entrySet()) {
            if (entry.getKey() instanceof Class<?> keyClass
                    && SHIP_RENDER_LISTENER_NAME.equals(keyClass.getName())) {
                cachedListenerClass = keyClass;
                return entry.getValue() instanceof List<?> list && !list.isEmpty();
            }
        }
        return false;
    }

}
