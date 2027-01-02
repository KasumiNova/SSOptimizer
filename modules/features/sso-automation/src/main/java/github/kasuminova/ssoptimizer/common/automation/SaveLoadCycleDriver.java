package github.kasuminova.ssoptimizer.common.automation;

import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import github.kasuminova.ssoptimizer.api.automation.SavePhaseTelemetry;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import github.kasuminova.ssoptimizer.util.text.JsonCommentStripper;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

public final class SaveLoadCycleDriver {

    private static final Logger LOGGER = Logger.getLogger(SaveLoadCycleDriver.class);

    public static final String SCENARIO = "save_load_cycle";

    public static final String SAVE_DIR_PROPERTY = "ssoptimizer.automation.saveload.saveDir";

    public static final String SETTLE_FRAMES_PROPERTY = "ssoptimizer.automation.saveload.settleFrames";

    public static final String SAVE_AFTER_LOAD_PROPERTY = "ssoptimizer.automation.saveload.saveAfterLoad";

    public static final String TELEMETRY_FILE = "saveload-telemetry.json";

    private static final int DEFAULT_SETTLE_FRAMES = 30;

    private static volatile int     settledFrames;
    private static volatile boolean attempted;

    private SaveLoadCycleDriver() {
    }

    public static void tryAdvance(final @Nullable Map<String, Object> session) {
        final AutomationConfig config = AutomationConfig.fromSystemProperties();
        if (!config.enabled() || !SCENARIO.equals(config.scenario()) || attempted) {
            return;
        }

        if (session == null || session.get("campaign state in session") == null) {
            return;
        }

        final int settleFrames = Integer.parseInt(
                System.getProperty(SETTLE_FRAMES_PROPERTY, String.valueOf(DEFAULT_SETTLE_FRAMES)));
        if (settledFrames++ < settleFrames) {
            return;
        }

        attempted = true;
        final String saveDirProp = System.getProperty(SAVE_DIR_PROPERTY, "").trim();
        if (saveDirProp.isEmpty()) {
            throw new IllegalStateException("save_load_cycle 需要 -D" + SAVE_DIR_PROPERTY + "=<存档目录名或绝对路径>");
        }

        final Path saveDir = resolveSaveDir(saveDirProp);
        LOGGER.info("[SSO-SaveLoad] loading save: " + saveDir);

        final Object campaignState = session.get("campaign state in session");
        try {
            // 与 TitleScreenState 读档确认分支一致：先重置 CampaignEngine 单例
            CampaignEngine.resetInstance();
            final long start = System.nanoTime();
            final String error = CampaignGameManager.loadGame(
                    saveDir.toAbsolutePath().toString(),
                    (CampaignState) campaignState,
                    (CampaignState) campaignState);
            final double loadMs = (System.nanoTime() - start) / 1e6;

            if (error != null) {
                writeTelemetry(config, saveDir, loadMs, -1, false, error, null);
                LOGGER.error("[SSO-SaveLoad] load failed: " + error);
                SsoProfiler.onExitGame();
                System.exit(1);
                return;
            }

            LOGGER.info(String.format(Locale.ROOT, "[SSO-SaveLoad] load OK: %.0f ms (unmarshal %d ms)",
                    loadMs, ServiceRegistry.require(SavePhaseTelemetry.class).lastUnmarshalMs()));

            double saveMs = -1;
            String saveError = null;
            if (Boolean.parseBoolean(System.getProperty(SAVE_AFTER_LOAD_PROPERTY, "true"))) {
                LOGGER.info("[SSO-SaveLoad] saving game...");
                final long saveStart = System.nanoTime();
                saveError = CampaignGameManager.saveGame(
                        (CampaignEngine.CampaignUI) campaignState, 0L, false);
                saveMs = (System.nanoTime() - saveStart) / 1e6;
                if (saveError != null) {
                    LOGGER.error("[SSO-SaveLoad] save failed: " + saveError);
                } else {
                    LOGGER.info(String.format(Locale.ROOT, "[SSO-SaveLoad] save OK: %.0f ms", saveMs));
                }
            }

            writeTelemetry(config, saveDir, loadMs, saveMs, saveError == null, null, saveError);
            SsoProfiler.onExitGame();
            System.exit(saveError == null ? 0 : 3);
        } catch (final Throwable t) {
            LOGGER.error("[SSO-SaveLoad] load crashed", t);
            writeTelemetry(config, saveDir, -1, -1, false, t.toString(), null);
            SsoProfiler.onExitGame();
            System.exit(2);
        }
    }

    private static Path resolveSaveDir(final String saveDirProp) {
        final Path direct = Path.of(saveDirProp);
        if (direct.isAbsolute()) {
            return direct.normalize();
        }
        final Path workingDir = Path.of(System.getProperty("user.dir", "."));
        final String savesPathProp = System.getProperty("com.fs.starfarer.settings.paths.saves");
        if (savesPathProp != null && !savesPathProp.isBlank()) {
            final Path configuredSaves = Path.of(savesPathProp.trim());
            final Path savesDir = configuredSaves.isAbsolute()
                    ? configuredSaves
                    : workingDir.resolve(configuredSaves);
            return savesDir.resolve(saveDirProp).normalize();
        }
        return workingDir.resolve("saves").resolve(saveDirProp).normalize();
    }

    private static void writeTelemetry(final AutomationConfig config,
                                       final Path saveDir,
                                       final double loadMs,
                                       final double saveMs,
                                       final boolean success,
                                       final @Nullable String error,
                                       final @Nullable String saveError) {
        final String json = "{\n"
                + "  \"scenario\": \"" + SCENARIO + "\",\n"
                + "  \"saveDir\": \"" + JsonCommentStripper.escapeJsonString(saveDir.toString()) + "\",\n"
                + "  \"success\": " + success + ",\n"
                + "  \"loadMs\": " + String.format(Locale.ROOT, "%.1f", loadMs) + ",\n"
                + "  \"unmarshalMs\": " + ServiceRegistry.require(SavePhaseTelemetry.class).lastUnmarshalMs() + ",\n"
                + "  \"saveMs\": " + String.format(Locale.ROOT, "%.1f", saveMs) + ",\n"
                + "  \"saveError\": "
                + (saveError == null ? "null" : "\"" + JsonCommentStripper.escapeJsonString(saveError) + "\"") + ",\n"
                + "  \"error\": " + (error == null ? "null" : "\"" + JsonCommentStripper.escapeJsonString(error) + "\"")
                + "\n"
                + "}\n";
        try {
            AtomicFileWriter.write(config.outputDir().resolve(TELEMETRY_FILE), json, false);
        } catch (final IOException e) {
            throw new UncheckedIOException("写入读档遥测失败", e);
        }
    }

    public static void resetForTests() {
        settledFrames = 0;
        attempted = false;
    }

}
