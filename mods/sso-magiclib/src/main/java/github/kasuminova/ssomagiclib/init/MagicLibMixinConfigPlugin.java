package github.kasuminova.ssomagiclib.init;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.util.List;
import java.util.Set;

public final class MagicLibMixinConfigPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = Logger.getLogger(MagicLibMixinConfigPlugin.class);

    private static final String PAINTJOB_MANAGER_CLASS    = "org.magiclib.paintjobs.MagicPaintjobManager";
    private static final String PAINTJOB_MANAGER_MIXIN    = "github.kasuminova.ssomagiclib.mixin.MagicPaintjobManagerMixin";
    private static final String PAINTJOB_MANAGER_KT_MIXIN = "github.kasuminova.ssomagiclib.mixin.MagicPaintjobManagerKtMixin";

    private static final String LIST_DESC = "Ljava/util/List;";
    private static final String SET_DESC  = "Ljava/util/Set;";

    private volatile @Nullable Boolean legacyListBackedPaintjobs;

    @Override
    public void onLoad(final String mixinPackage) {
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(final String targetClassName, final String mixinClassName) {
        if (PAINTJOB_MANAGER_MIXIN.equals(mixinClassName) || PAINTJOB_MANAGER_KT_MIXIN.equals(mixinClassName)) {
            return hasLegacyListBackedPaintjobs();
        }
        return true;
    }

    @Override
    public void acceptTargets(final Set<String> myTargets, final Set<String> otherTargets) {
    }

    @Override
    public @Nullable List<String> getMixins() {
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

    private boolean hasLegacyListBackedPaintjobs() {
        Boolean cached = legacyListBackedPaintjobs;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = legacyListBackedPaintjobs;
            if (cached != null) {
                return cached;
            }
            try {
                final ClassNode node = MixinService.getService()
                        .getBytecodeProvider()
                        .getClassNode(PAINTJOB_MANAGER_CLASS, false);
                final boolean legacy = hasLegacyListFields(node);
                legacyListBackedPaintjobs = legacy;
                if (!legacy) {
                    LOGGER.info("[SSO-MagicLib] 目标 MagicPaintjobManager 已改用非 List 存储结构（MagicLib 1.6+），跳过旧版涂装加速 Mixin");
                }
                return legacy;
            } catch (final Exception e) {
                LOGGER.warn("[SSO-MagicLib] 检查 MagicPaintjobManager 字段结构失败，跳过旧版涂装加速 Mixin", e);
                legacyListBackedPaintjobs = Boolean.FALSE;
                return false;
            }
        }
    }

    static boolean hasLegacyListFields(final @Nullable ClassNode node) {
        if (node == null || node.fields == null) {
            return false;
        }
        boolean hasListPaintjobs = false;
        boolean hasSetUnlocked = false;
        boolean hasListNotified = false;
        for (final FieldNode field : node.fields) {
            if ("paintjobsInner".equals(field.name) && LIST_DESC.equals(field.desc)) {
                hasListPaintjobs = true;
            } else if ("unlockedPaintjobsInner".equals(field.name) && SET_DESC.equals(field.desc)) {
                hasSetUnlocked = true;
            } else if ("completedPaintjobIdsThatUserHasBeenNotifiedFor".equals(field.name)
                    && LIST_DESC.equals(field.desc)) {
                hasListNotified = true;
            }
        }
        return hasListPaintjobs && hasSetUnlocked && hasListNotified;
    }

}
