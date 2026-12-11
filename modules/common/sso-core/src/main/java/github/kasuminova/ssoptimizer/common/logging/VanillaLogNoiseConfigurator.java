package github.kasuminova.ssoptimizer.common.logging;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.LoggerConfig;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 配置原版加载日志的消息级聚合，并按 {@link SsoConfigSchema#LOG_VERBOSE} 调整 SSOptimizer 自身日志级别。
 * 游戏经 log4j-1.2-api 桥接到 log4j2 时会绕过 1.x Filter，因此聚合过滤器必须安装到 log4j2 root LoggerConfig。
 * 本配置须早于游戏资源加载执行。
 */
public final class VanillaLogNoiseConfigurator {
    private static final Logger LOGGER = Logger.getLogger(VanillaLogNoiseConfigurator.class);
    private static final AtomicBoolean CONFIG_LISTENER_REGISTERED = new AtomicBoolean(false);

    static final String[] NOISE_LOGGER_NAMES = {
            "com.fs.starfarer.loading.LoadingUtils",
            "com.fs.starfarer.loading.SpecStore",
            "com.fs.starfarer.loading.WeaponSpreadsheetLoader",
            "com.fs.starfarer.loading.WeaponSpecLoader",
            "com.fs.starfarer.loading.ShipHullSpreadsheetLoader",
            "com.fs.starfarer.loading.ShipHullSpecLoader",
            "com.fs.starfarer.loading.FighterWingSpreadsheetLoader",
            "com.fs.starfarer.loading.HullVariantSpecStore",
            "com.fs.starfarer.loading.ShipNameStore",
            "com.fs.starfarer.loading.scripts.ScriptStore",
            "com.fs.starfarer.loading.scripts.ScriptClassLoader",
            "com.fs.starfarer.campaign.rules.Rules",
            "com.fs.graphics.TextureLoader",
            "sound.Sound",
            "sound.Music",
            "com.fs.starfarer.launcher.ModManager",
            "com.fs.starfarer.api.impl.codex.CodexTextEntryLoader",
    };

    private static final java.util.Set<String> NOISE_LOGGERS = java.util.Set.of(NOISE_LOGGER_NAMES);

    static boolean isEngineLoadingLogger(final String name) {
        return name != null && NOISE_LOGGERS.contains(name);
    }

    private VanillaLogNoiseConfigurator() {
    }

    public static void configure() {
        registerLiveConfigListener();
        applySelfLogLevel();

        for (String loggerName : NOISE_LOGGER_NAMES) {
            Logger.getLogger(loggerName).setLevel(Level.INFO);
        }

        installAggregateFilter();
        LOGGER.debug("[SSOptimizer] Vanilla loading noise aggregation enabled across "
                + LoadingNoiseAggregator.NOISE_PATTERNS.size() + " message pattern(s) over "
                + NOISE_LOGGER_NAMES.length + " logger(s)");
    }

    private static void registerLiveConfigListener() {
        if (CONFIG_LISTENER_REGISTERED.compareAndSet(false, true)) {
            SsoConfig.addChangeListener(ignored -> applySelfLogLevel());
        }
    }

    private static void applySelfLogLevel() {
        final org.apache.logging.log4j.Level effective = SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE)
                ? org.apache.logging.log4j.Level.DEBUG
                : org.apache.logging.log4j.Level.INFO;
        Configurator.setLevel("github.kasuminova.ssoptimizer", effective);
        Configurator.setLevel("ssoptimizer.standalone", effective);
        Configurator.setLevel("ssoptimizer.mixin", effective);
    }

    private static void installAggregateFilter() {
        final LoggerContext context = (LoggerContext) LogManager.getContext(false);
        final LoggerConfig rootConfig = context.getConfiguration().getRootLogger();
        final Filter existing = rootConfig.getFilter();
        if (existing instanceof LoadingNoiseLog4j2Filter) {
            return;
        }
        rootConfig.addFilter(new LoadingNoiseLog4j2Filter());
        context.updateLoggers();
    }
}
