package github.kasuminova.ssoptimizer;

import com.fs.starfarer.api.BaseModPlugin;
import github.kasuminova.ssoptimizer.common.automation.AutomationReporter;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureConversionCache;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.ImageIoConfigurator;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.LazyTextureManager;
import org.apache.log4j.Logger;

public class SSOptimizerModPlugin extends BaseModPlugin {
    private static final Logger LOGGER = Logger.getLogger(SSOptimizerModPlugin.class);

    @Override
    public void onApplicationLoad() throws Exception {
        ImageIoConfigurator.configure();
        TextureConversionCache.warmupMemoryCache();
        LazyTextureManager.installCompositionReportHookIfConfigured();
        AutomationReporter.logProfileIfEnabled();
        LOGGER.debug("[SSOptimizer] Loaded on Java " + Runtime.version());
    }
}