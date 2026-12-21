package ssoptimizer.standalone.host;

import java.util.List;

/**
 * 供 {@code ModManager} Mixin 实现的最小接口，用于读取当前已启用的模组列表。
 */
public interface EnabledModListSource {
    List<?> ssoptimizer$getEnabledMods();
}
