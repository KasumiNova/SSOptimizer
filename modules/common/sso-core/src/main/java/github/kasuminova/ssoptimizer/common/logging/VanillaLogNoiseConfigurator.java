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
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 配置原版加载日志的消息级聚合，并同步 {@link SsoConfigSchema#LOG_VERBOSE} 与 {@link SsoConfigSchema#LOG_LOADING_DETAIL}。
 * 游戏经 log4j-1.2-api 桥接到 log4j2 时会绕过 1.x Filter，因此聚合过滤器必须安装到 log4j2 root LoggerConfig。
 * 本配置须早于游戏资源加载执行。
 */
public final class VanillaLogNoiseConfigurator {

    private static final Logger LOGGER = Logger.getLogger(VanillaLogNoiseConfigurator.class);

    private static final AtomicBoolean CONFIG_LISTENER_REGISTERED = new AtomicBoolean(false);

    private static volatile @Nullable LoadingNoiseLog4j2Filter installedFilter;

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

    private static final Set<String> NOISE_LOGGERS = Set.of(NOISE_LOGGER_NAMES);

    static boolean isEngineLoadingLogger(final @Nullable String name) {
        return name != null && NOISE_LOGGERS.contains(name);
    }

    private VanillaLogNoiseConfigurator() {
    }

    public static void configure() {
        registerLiveConfigListener();
        applyLoggingConfig();

        for (final String loggerName : NOISE_LOGGER_NAMES) {
            Logger.getLogger(loggerName).setLevel(Level.INFO);
        }

        installAggregateFilter();
        applyFilterConfig();
        LOGGER.debug("[SSOptimizer] Vanilla loading noise aggregation enabled across "
                + LoadingNoiseAggregator.NOISE_PATTERNS.size() + " message pattern(s) over "
                + NOISE_LOGGER_NAMES.length + " logger(s)");
    }

    public static List<String> drainCurrentThreadSuppressedLogs() {
        final LoadingNoiseLog4j2Filter filter = installedFilter;
        return filter == null ? List.of() : filter.drainCurrentThreadSuppressedLogs();
    }

    public static void appendCurrentThreadSuppressedLogs(final @Nullable List<String> entries) {
        final LoadingNoiseLog4j2Filter filter = installedFilter;
        if (filter != null && entries != null && !entries.isEmpty()) {
            filter.appendCurrentThreadSuppressedLogs(entries);
        }
    }

    public static void clearCurrentThreadSuppressedLogs() {
        final LoadingNoiseLog4j2Filter filter = installedFilter;
        if (filter != null) {
            filter.clearCurrentThreadSuppressedLogs();
        }
    }

    private static void registerLiveConfigListener() {
        if (CONFIG_LISTENER_REGISTERED.compareAndSet(false, true)) {
            SsoConfig.addChangeListener(ignored -> {
                applyLoggingConfig();
                applyFilterConfig();
            });
        }
    }

    private static void applyLoggingConfig() {
        final org.apache.logging.log4j.Level effective = SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE)
                ? org.apache.logging.log4j.Level.DEBUG
                : org.apache.logging.log4j.Level.INFO;
        Configurator.setLevel("github.kasuminova.ssoptimizer", effective);
        Configurator.setLevel("ssoptimizer.standalone", effective);
        Configurator.setLevel("ssoptimizer.mixin", effective);
    }

    private static void applyFilterConfig() {
        final LoadingNoiseLog4j2Filter filter = installedFilter;
        if (filter != null) {
            filter.setBypassSuppression(SsoConfig.getBoolean(SsoConfigSchema.LOG_LOADING_DETAIL));
        }
    }

    private static void installAggregateFilter() {
        final LoggerContext context = (LoggerContext) LogManager.getContext(false);
        final LoggerConfig rootConfig = context.getConfiguration().getRootLogger();
        final Filter existing = rootConfig.getFilter();
        if (existing instanceof LoadingNoiseLog4j2Filter existingFilter) {
            installedFilter = existingFilter;
            return;
        }
        final LoadingNoiseLog4j2Filter filter = new LoadingNoiseLog4j2Filter();
        installedFilter = filter;
        rootConfig.addFilter(filter);
        context.updateLoggers();
    }

}
