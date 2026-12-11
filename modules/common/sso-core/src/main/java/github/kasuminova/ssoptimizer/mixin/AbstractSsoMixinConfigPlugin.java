package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.render.runtime.RenderThreadMode;
import org.apache.log4j.Logger;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 各功能模块 Mixin 配置插件的公共基类。
 * 统一处理 {@code ssoptimizer.disable.<key>} 禁用开关，以及渲染线程分离模式下的 bridge/direct 变体选择。
 */
public abstract class AbstractSsoMixinConfigPlugin implements IMixinConfigPlugin {
    protected static final String MIXIN_PACKAGE_PREFIX = "github.kasuminova.ssoptimizer.mixin.";
    protected static final String DISABLE_PROPERTY_PREFIX = "ssoptimizer.disable.";

    protected final Logger logger = Logger.getLogger(getClass());

    private final Map<String, String> disableKeys;
    private final Set<String> bridgeOnlyMixins;
    private final Set<String> directOnlyMixins;

    protected AbstractSsoMixinConfigPlugin() {
        this(Map.of(), Set.of(), Set.of());
    }

    protected AbstractSsoMixinConfigPlugin(final Map<String, String> disableKeys) {
        this(disableKeys, Set.of(), Set.of());
    }

    protected AbstractSsoMixinConfigPlugin(final Map<String, String> disableKeys,
                                           final Set<String> bridgeOnlyMixins,
                                           final Set<String> directOnlyMixins) {
        this.disableKeys = normalizeDisableKeys(disableKeys);
        this.bridgeOnlyMixins = normalizeMixinSet(bridgeOnlyMixins);
        this.directOnlyMixins = normalizeMixinSet(directOnlyMixins);
    }

    private static Map<String, String> normalizeDisableKeys(final Map<String, String> rawKeys) {
        if (rawKeys == null || rawKeys.isEmpty()) {
            return Map.of();
        }
        final Map<String, String> normalized = new HashMap<>(rawKeys.size() * 2);
        for (final Map.Entry<String, String> entry : rawKeys.entrySet()) {
            final String fullName = normalizeMixinName(entry.getKey());
            final String disableKey = entry.getValue();
            if (disableKey == null || disableKey.isBlank()) {
                throw new IllegalArgumentException("Mixin 禁用开关名不能为空: " + fullName);
            }
            if (normalized.put(fullName, disableKey) != null) {
                throw new IllegalArgumentException("重复注册的 Mixin 禁用开关: " + fullName);
            }
        }
        return Collections.unmodifiableMap(normalized);
    }

    private static Set<String> normalizeMixinSet(final Set<String> rawNames) {
        if (rawNames == null || rawNames.isEmpty()) {
            return Set.of();
        }
        final Set<String> normalized = new HashSet<>(rawNames.size() * 2);
        for (final String name : rawNames) {
            normalized.add(normalizeMixinName(name));
        }
        return Collections.unmodifiableSet(normalized);
    }

    private static String normalizeMixinName(final String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Mixin 类名不能为空");
        }
        if (name.startsWith(MIXIN_PACKAGE_PREFIX)) {
            return name;
        }
        if (name.startsWith(".")) {
            return MIXIN_PACKAGE_PREFIX + name.substring(1);
        }
        return MIXIN_PACKAGE_PREFIX + name;
    }

    @Override
    public void onLoad(final String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public final boolean shouldApplyMixin(final String targetClassName, final String mixinClassName) {
        final String disableKey = disableKeys.get(mixinClassName);
        if (disableKey != null && Boolean.getBoolean(DISABLE_PROPERTY_PREFIX + disableKey)) {
            logger.debug("[SSOptimizer] Mixin DISABLED via -D" + DISABLE_PROPERTY_PREFIX + disableKey
                    + "=true: " + mixinClassName);
            return false;
        }
        if (bridgeOnlyMixins.contains(mixinClassName) && !RenderThreadMode.isEnabled()) {
            logger.debug("[SSOptimizer] 渲染线程分离模式已关闭，禁用依赖 bridge 的 Mixin: " + mixinClassName);
            return false;
        }
        if (directOnlyMixins.contains(mixinClassName) && RenderThreadMode.isEnabled()) {
            logger.debug("[SSOptimizer] 渲染线程分离模式已开启，禁用直连模式的 Mixin: " + mixinClassName);
            return false;
        }
        return shouldApplyModuleMixin(targetClassName, mixinClassName);
    }

    /**
     * 供模块子类扩展特有的 Mixin 启用条件。
     * 在通用禁用开关与渲染线程 bridge/direct 过滤通过后调用。
     */
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(final Set<String> myTargets, final Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(final String targetClassName,
                         final ClassNode targetClass,
                         final String mixinClassName,
                         final IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(final String targetClassName,
                          final ClassNode targetClass,
                          final String mixinClassName,
                          final IMixinInfo mixinInfo) {
    }
}
