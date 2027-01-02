package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import com.fs.graphics.TextureManager;
import com.fs.starfarer.GameExitException;
import com.fs.starfarer.MusicManager;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.campaign.save.SaveGameData;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.launcher.LauncherSettings;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.starfarer.ui.FocusedComponentTracker;
import com.fs.starfarer.util.ScissorStack;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.RenderHealthSnapshot;
import github.kasuminova.ssoptimizer.common.frame.FramePacer;
import github.kasuminova.ssoptimizer.common.profiler.GameFlowPhase;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.mixin.core.CampaignGameManagerAccessor;
import github.kasuminova.ssoptimizer.mixin.core.ScissorStackAccessor;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.input.Mouse;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Stack;

/**
 * 协调崩溃报告导出、桌面交互确认弹窗与分场景状态恢复。
 */
public final class CrashRecoveryCoordinator {

    private static final Logger LOGGER = Logger.getLogger(CrashRecoveryCoordinator.class);

    private static final String TITLE_STATE_ID    = TitleScreenState.STATE_ID;
    private static final String CAMPAIGN_STATE_ID = "Campaign State";

    private static final String SESSION_BATTLE_RESULT    = "campaign battle result";
    private static final String SESSION_COMBAT_SIMULATOR = "run combat simulator";

    private static final DateTimeFormatter BACKUP_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    private static final CrashGuardPolicy POLICY = new CrashGuardPolicy();

    private static volatile @Nullable Runnable renderStateResetAction;
    private static volatile @Nullable Runnable releaseFullscreenAction;
    private static volatile @Nullable Runnable scissorStackResetAction;

    private static volatile @Nullable Throwable lastFatalThrowable;
    private static volatile @Nullable Throwable handledExitThrowable;

    private static volatile CrashReportExporter.@Nullable ExportResult handledExitExport;

    private static volatile boolean fatalExportDoneForThrowable;
    private static volatile boolean playerConfirmedExit;
    private static volatile boolean savingCrashBackup;

    private CrashRecoveryCoordinator() {
    }

    public static void configureRenderActions(final @Nullable Runnable renderStateReset,
                                              final @Nullable Runnable releaseFullscreen) {
        renderStateResetAction = renderStateReset;
        releaseFullscreenAction = releaseFullscreen;
    }

    public static void registerScissorStackResetAction(final @Nullable Runnable scissorStackReset) {
        scissorStackResetAction = scissorStackReset;
    }

    public static void recordFatalThrowable(final @Nullable Throwable throwable) {
        if (throwable != null && !(throwable instanceof GameExitException)) {
            lastFatalThrowable = throwable;
        }
    }

    public static void onCampaignFrameAdvanced() {
        POLICY.onStableCampaignFrame();
    }

    public static boolean isSavingCrashBackup() {
        return savingCrashBackup;
    }

    /**
     * 在 AppDriver 状态循环拦截未捕获异常。
     * 返回非空状态 ID 表示已安全恢复并切往目标状态；返回 null 表示不可恢复或玩家选择退出，调用方应原样重抛异常。
     */
    public static @Nullable String handleStateCrash(final AppDriver driver,
                                                    final @Nullable Map<?, ?> session,
                                                    final @Nullable AppState currentState,
                                                    final Throwable error) {
        if (error instanceof GameExitException) {
            return null;
        }
        recordFatalThrowable(error);

        final String stateClass = currentState != null ? currentState.getClass().getName() : "(unknown)";
        final CrashGuardPolicy.StateKind stateKind = resolveStateKind(currentState);
        final boolean protectionEnabled = readConfigBoolean(SsoConfigSchema.DIAGNOSTICS_CRASH_PROTECTION, true);
        final boolean renderAlive = isRenderThreadHealthyForRecovery();
        final CrashGuardPolicy.Classification classification = POLICY.classify(stateKind, error, protectionEnabled, renderAlive);

        LOGGER.error("[SSOptimizer-CrashGuard] 状态 " + stateClass + " 抛出未捕获异常（场景="
                + classification.scenario().name() + "）", error);

        resetFrameTelemetryAndLocks();

        if (!classification.recoverable() || !CrashDialogPresenter.isInteractiveDesktopAvailable()) {
            // 不可恢复崩溃在此先导出完整报告（此时现场状态尚未被 Display.destroy 销毁），
            // 随后由 CombatMain 清理窗口并在退出前弹出不可逆崩溃引导对话框。
            final CrashReportExporter.ExportResult exported = exportReportIfEnabled(
                    classification.scenario(),
                    stateClass,
                    classification.unrecoverableReason(),
                    error
            );
            handledExitThrowable = error;
            handledExitExport = exported;
            fatalExportDoneForThrowable = true;
            playerConfirmedExit = false;
            return null;
        }

        FreezeWatchdog.suspendMonitoring();
        try {
            // 必须先复位未闭合图元与 GL 栈，再退出全屏，防止 Display.setFullscreen 同步刷出损坏图元。
            resetRenderAndUiStateSafely();
            prepareDesktopForDialog();

            final CrashReportExporter.ExportResult exported = exportReportIfEnabled(
                    classification.scenario(),
                    stateClass,
                    "",
                    error
            );

            return switch (classification.scenario()) {
                case CAMPAIGN -> handleCampaignCrash(driver, session, currentState, error, exported);
                case CAMPAIGN_COMBAT -> handleCampaignCombatCrash(driver, session, currentState, error, exported);
                case CAMPAIGN_COMBAT_ABORT_FAILED -> handleCombatAbortFailed(driver, session, currentState, error, exported);
                case MISSION_COMBAT -> handleMissionCombatCrash(driver, session, currentState, error, exported);
                default -> {
                    handledExitThrowable = error;
                    handledExitExport = exported;
                    fatalExportDoneForThrowable = true;
                    playerConfirmedExit = false;
                    yield null;
                }
            };
        } catch (final Throwable recoveryFailure) {
            LOGGER.error("[SSOptimizer-CrashGuard] 执行崩溃保护流程时发生二次异常，将按不可恢复崩溃退出", recoveryFailure);
            handledExitThrowable = error;
            handledExitExport = null;
            fatalExportDoneForThrowable = false;
            playerConfirmedExit = false;
            return null;
        } finally {
            FreezeWatchdog.resumeMonitoring();
        }
    }

    /**
     * 在 CombatMain 最终弹出原版 Fatal 对话框的位置接管不可逆崩溃提示。
     */
    public static void handleFatalBeforeExit(final @Nullable String vanillaTitle,
                                             final @Nullable String vanillaMessage) {
        final Throwable error = lastFatalThrowable;
        if (error instanceof GameExitException) {
            return;
        }

        // 若该异常已由崩溃保护弹窗中玩家主动选择并二次确认「退出游戏」，直接退出不再重复弹窗。
        if (error != null && error == handledExitThrowable && playerConfirmedExit) {
            return;
        }

        FreezeWatchdog.suspendMonitoring();
        try {
            final CrashReportExporter.ExportResult exportResult;
            if (error != null && error == handledExitThrowable && fatalExportDoneForThrowable) {
                exportResult = handledExitExport;
            } else {
                final CrashScenario scenario = resolveFatalScenarioForExit(error);
                exportResult = exportReportIfEnabled(scenario, "", vanillaMessage, error);
            }

            if (!CrashDialogPresenter.isInteractiveDesktopAvailable()) {
                if (exportResult instanceof CrashReportExporter.ExportResult.Exported exported) {
                    LOGGER.error("[SSOptimizer-CrashGuard] 非交互模式跳过崩溃弹窗，崩溃报告位置: " + exported.reportFile());
                }
                return;
            }

            final String summary = CrashReportFormatter.formatShortError(error, vanillaMessage);
            final String stackPreview = error != null
                    ? CrashReportFormatter.formatStackTracePreview(error, 45)
                    : (vanillaMessage != null ? vanillaMessage : "");

            final CrashDialogPresenter.ActionOption exitOption = new CrashDialogPresenter.ActionOption(
                    CrashDialogPresenter.ActionId.EXIT_GAME,
                    "关闭并退出游戏",
                    "二次确认：退出游戏",
                    "请确认您已记下或打开崩溃报告所在目录。\n反馈问题时请优先发送该崩溃报告压缩包。\n\n确认立即退出游戏？"
            );

            CrashDialogPresenter.showAndConfirm(new CrashDialogPresenter.DialogRequest(
                    "SSOptimizer - 游戏发生不可逆崩溃",
                    "游戏遇到不可逆的严重错误，无法继续运行",
                    "SSOptimizer 已收集完整的游戏日志、运行环境、模组清单与设备信息并打包。\n"
                            + "向开发者或社区寻求帮助时，请优先提供下方路径中的崩溃报告压缩包，以便快速定位问题。",
                    summary,
                    stackPreview,
                    exportResult,
                    List.of(exitOption),
                    exitOption
            ), CrashDialogPresenter.ActionId.EXIT_GAME);
        } finally {
            handledExitThrowable = null;
            handledExitExport = null;
            fatalExportDoneForThrowable = false;
            playerConfirmedExit = false;
            lastFatalThrowable = null;
            FreezeWatchdog.resumeMonitoring();
        }
    }

    /**
     * 处理存档或读档失败：立即导出崩溃报告，并弹窗引导玩家定位崩溃报告位置（经二次确认后关闭）。
     */
    public static void handleSaveLoadFailure(final boolean isSave,
                                             final @Nullable String errorMessage,
                                             final @Nullable Throwable cause,
                                             final @Nullable String saveDir) {
        if (savingCrashBackup) {
            return;
        }
        final CrashScenario scenario = isSave ? CrashScenario.SAVE_FAILURE : CrashScenario.LOAD_FAILURE;
        final String extra = (saveDir != null && !saveDir.isBlank())
                ? "目标存档目录: " + saveDir + "\n" + (errorMessage != null ? errorMessage : "")
                : (errorMessage != null ? errorMessage : "");

        LOGGER.error("[SSOptimizer-CrashGuard] 检测到" + scenario.displayName() + ": " + extra, cause);

        FreezeWatchdog.suspendMonitoring();
        try {
            final CrashReportExporter.ExportResult exportResult = exportReportIfEnabled(scenario, CampaignGameManager.class.getName(), extra, cause);

            if (!CrashDialogPresenter.isInteractiveDesktopAvailable()) {
                return;
            }
            prepareDesktopForDialog();

            final String actionLabel = isSave ? "存档" : "读档";
            final CrashDialogPresenter.ActionOption confirm = new CrashDialogPresenter.ActionOption(
                    CrashDialogPresenter.ActionId.CONTINUE_AFTER_NOTICE,
                    "已知晓并返回游戏",
                    "二次确认：关闭提示",
                    "请确认您已定位崩溃报告文件位置（必要时可先点击「打开报告目录」）。\n\n确认关闭提示并返回游戏界面？"
            );

            CrashDialogPresenter.showAndConfirm(new CrashDialogPresenter.DialogRequest(
                    "SSOptimizer - " + actionLabel + "失败",
                    "游戏" + actionLabel + "失败，已导出崩溃报告",
                    "当前" + actionLabel + "操作未能完成，游戏进程已保持存活。\n"
                            + "SSOptimizer 已自动导出包含日志、模组与设备信息的崩溃报告，请优先使用该压缩包排查原因或寻求帮助。",
                    CrashReportFormatter.formatShortError(cause, errorMessage),
                    cause != null ? CrashReportFormatter.formatStackTracePreview(cause, 35) : extra,
                    exportResult,
                    List.of(confirm),
                    confirm
            ), CrashDialogPresenter.ActionId.CONTINUE_AFTER_NOTICE);
        } finally {
            FreezeWatchdog.resumeMonitoring();
        }
    }

    private static @Nullable String handleCampaignCrash(final AppDriver driver,
                                                        final @Nullable Map<?, ?> session,
                                                        final @Nullable AppState currentState,
                                                        final Throwable error,
                                                        final CrashReportExporter.@Nullable ExportResult exportResult) {
        final CrashDialogPresenter.ActionOption backupOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.SAVE_CRASH_BACKUP_AND_MENU,
                "尝试保存崩溃备份并返回主菜单",
                "二次确认：保存独立崩溃备份",
                "SSOptimizer 将尝试把当前生涯进度保存到一个全新的独立存档位（备注为「崩溃备份」），不会覆盖您的原有存档，随后返回主菜单。\n"
                        + "注意：崩溃后内存中的部分游戏数据可能已不完整，建议先确认备份是否可正常读取。\n\n确认尝试保存崩溃备份？"
        );
        final CrashDialogPresenter.ActionOption menuOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.RETURN_TO_MAIN_MENU,
                "不保存，直接返回主菜单",
                "二次确认：直接返回主菜单",
                "直接返回主菜单将丢弃自上次存档以来的未保存进度，但游戏进程不会退出。\n\n确认不保存并直接返回主菜单？"
        );
        final CrashDialogPresenter.ActionOption exitOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.EXIT_GAME,
                "退出游戏",
                "二次确认：退出游戏",
                "退出游戏将直接结束当前进程，未保存进度将丢失。\n\n确认立即退出游戏？"
        );

        final CrashDialogPresenter.ActionId choice = CrashDialogPresenter.showAndConfirm(
                new CrashDialogPresenter.DialogRequest(
                        "SSOptimizer 崩溃保护 - 生涯模式",
                        "生涯模式运行期间发生异常（已导出崩溃报告）",
                        "SSOptimizer 拦截了本次崩溃，当前游戏状态仍保留在内存中。\n"
                                + "您可以尝试将当前进度保存到独立的「崩溃备份」存档位后返回主菜单，也可以直接返回主菜单或退出游戏。",
                        CrashReportFormatter.formatShortError(error, ""),
                        CrashReportFormatter.formatStackTracePreview(error, 40),
                        exportResult,
                        List.of(backupOption, menuOption, exitOption),
                        menuOption
                ),
                CrashDialogPresenter.ActionId.EXIT_GAME
        );

        if (choice == CrashDialogPresenter.ActionId.EXIT_GAME) {
            markPlayerConfirmedExit(error);
            return null;
        }

        if (choice == CrashDialogPresenter.ActionId.SAVE_CRASH_BACKUP_AND_MENU
                && currentState instanceof CampaignState) {
            final BackupResult backupResult = trySaveCrashBackup();
            if (backupResult.success()) {
                CrashDialogPresenter.showConfirmedNotice(
                        "SSOptimizer - 崩溃备份保存成功",
                        "独立崩溃备份存档已保存",
                        "已将当前生涯进度保存至独立存档位（原存档未被修改）：\n"
                                + "存档备注：" + backupResult.description() + "\n"
                                + "存档目录：" + backupResult.saveDirName() + "\n\n"
                                + "接下来将返回主菜单，您可在读档界面选择该备份或原有存档。",
                        exportResult,
                        "确认已了解备份存档位置并返回主菜单？"
                );
            } else {
                CrashDialogPresenter.showConfirmedNotice(
                        "SSOptimizer - 崩溃备份保存失败",
                        "未能保存独立崩溃备份存档",
                        "尝试保存崩溃备份时失败：" + backupResult.errorMessage() + "\n"
                                + "您的原有存档未被修改。请结合崩溃报告排查原因。\n\n"
                                + "接下来将返回主菜单。",
                        exportResult,
                        "确认关闭提示并返回主菜单？"
                );
            }
        }

        POLICY.recordRecovery();
        POLICY.clearCombatAbortReturn();
        return resetToTitleScreen(driver, session, currentState);
    }

    private static @Nullable String handleCampaignCombatCrash(final AppDriver driver,
                                                              final @Nullable Map<?, ?> session,
                                                              final @Nullable AppState currentState,
                                                              final Throwable error,
                                                              final CrashReportExporter.@Nullable ExportResult exportResult) {
        final CrashDialogPresenter.ActionOption abortOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.ABORT_COMBAT_TO_CAMPAIGN,
                "强制中止战斗并返回生涯",
                "二次确认：强制中止战斗",
                "SSOptimizer 将尝试强制结束当前战斗并返回生涯界面（不会结算本次异常中断的战斗结果）。\n"
                        + "如果返回生涯界面时再次失败，系统将提示您强制回到主菜单。\n\n确认尝试强制中止战斗并返回生涯？"
        );
        final CrashDialogPresenter.ActionOption menuOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.RETURN_TO_MAIN_MENU,
                "直接返回主菜单",
                "二次确认：返回主菜单",
                "直接返回主菜单将丢弃自上次存档以来的未保存进度，但游戏进程不会退出。\n\n确认直接返回主菜单？"
        );
        final CrashDialogPresenter.ActionOption exitOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.EXIT_GAME,
                "退出游戏",
                "二次确认：退出游戏",
                "退出游戏将直接结束当前进程。\n\n确认立即退出游戏？"
        );

        final CrashDialogPresenter.ActionId choice = CrashDialogPresenter.showAndConfirm(
                new CrashDialogPresenter.DialogRequest(
                        "SSOptimizer 崩溃保护 - 生涯战斗场景",
                        "生涯战斗中发生异常（已导出崩溃报告）",
                        "SSOptimizer 拦截了本次战斗崩溃，您可以优先尝试强制中止战斗并返回生涯界面，以便立即保存进度或重新规划遭遇战；\n"
                                + "如果中止战斗返回生涯失败，系统会进一步引导您返回主菜单。",
                        CrashReportFormatter.formatShortError(error, ""),
                        CrashReportFormatter.formatStackTracePreview(error, 40),
                        exportResult,
                        List.of(abortOption, menuOption, exitOption),
                        menuOption
                ),
                CrashDialogPresenter.ActionId.EXIT_GAME
        );

        if (choice == CrashDialogPresenter.ActionId.EXIT_GAME) {
            markPlayerConfirmedExit(error);
            return null;
        }
        if (choice == CrashDialogPresenter.ActionId.ABORT_COMBAT_TO_CAMPAIGN) {
            POLICY.recordRecovery();
            return abortCombatToCampaign(driver, session, currentState);
        }

        POLICY.recordRecovery();
        POLICY.clearCombatAbortReturn();
        return resetToTitleScreen(driver, session, currentState);
    }

    private static @Nullable String handleCombatAbortFailed(final AppDriver driver,
                                                            final @Nullable Map<?, ?> session,
                                                            final @Nullable AppState currentState,
                                                            final Throwable error,
                                                            final CrashReportExporter.@Nullable ExportResult exportResult) {
        POLICY.clearCombatAbortReturn();
        final CrashDialogPresenter.ActionOption menuOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.RETURN_TO_MAIN_MENU,
                "强制返回主菜单",
                "二次确认：强制返回主菜单",
                "由于强制中止战斗后未能稳定恢复生涯状态，继续留在生涯中可能会持续报错。\n"
                        + "强制返回主菜单后，您可以重新读取之前的存档，无需重启游戏。\n\n确认强制返回主菜单？"
        );
        final CrashDialogPresenter.ActionOption exitOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.EXIT_GAME,
                "退出游戏",
                "二次确认：退出游戏",
                "退出游戏将直接结束当前进程。\n\n确认立即退出游戏？"
        );

        final CrashDialogPresenter.ActionId choice = CrashDialogPresenter.showAndConfirm(
                new CrashDialogPresenter.DialogRequest(
                        "SSOptimizer 崩溃保护 - 返回生涯失败",
                        "强制中止战斗后返回生涯界面失败（已导出崩溃报告）",
                        "回到生涯界面时再次发生异常，当前生涯上下文可能已被破坏。\n"
                                + "建议立即强制返回主菜单并重新读取存档，避免重新漫长启动游戏。",
                        CrashReportFormatter.formatShortError(error, ""),
                        CrashReportFormatter.formatStackTracePreview(error, 40),
                        exportResult,
                        List.of(menuOption, exitOption),
                        menuOption
                ),
                CrashDialogPresenter.ActionId.EXIT_GAME
        );

        if (choice == CrashDialogPresenter.ActionId.EXIT_GAME) {
            markPlayerConfirmedExit(error);
            return null;
        }

        POLICY.recordRecovery();
        return resetToTitleScreen(driver, session, currentState);
    }

    private static @Nullable String handleMissionCombatCrash(final AppDriver driver,
                                                             final @Nullable Map<?, ?> session,
                                                             final @Nullable AppState currentState,
                                                             final Throwable error,
                                                             final CrashReportExporter.@Nullable ExportResult exportResult) {
        final CrashDialogPresenter.ActionOption menuOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.RETURN_TO_MAIN_MENU,
                "返回主菜单",
                "二次确认：返回主菜单",
                "将中止当前战役任务或模拟战斗并返回主菜单，游戏进程不会退出。\n\n确认返回主菜单？"
        );
        final CrashDialogPresenter.ActionOption exitOption = new CrashDialogPresenter.ActionOption(
                CrashDialogPresenter.ActionId.EXIT_GAME,
                "退出游戏",
                "二次确认：退出游戏",
                "退出游戏将直接结束当前进程。\n\n确认立即退出游戏？"
        );

        final CrashDialogPresenter.ActionId choice = CrashDialogPresenter.showAndConfirm(
                new CrashDialogPresenter.DialogRequest(
                        "SSOptimizer 崩溃保护 - 战役战斗场景",
                        "战役战斗中发生异常（已导出崩溃报告）",
                        "SSOptimizer 拦截了本次战役任务或模拟战斗中的崩溃，并已导出完整崩溃报告。\n"
                                + "确认后将安全返回主菜单，无需重新启动游戏。",
                        CrashReportFormatter.formatShortError(error, ""),
                        CrashReportFormatter.formatStackTracePreview(error, 40),
                        exportResult,
                        List.of(menuOption, exitOption),
                        menuOption
                ),
                CrashDialogPresenter.ActionId.EXIT_GAME
        );

        if (choice == CrashDialogPresenter.ActionId.EXIT_GAME) {
            markPlayerConfirmedExit(error);
            return null;
        }

        POLICY.recordRecovery();
        POLICY.clearCombatAbortReturn();
        return resetToTitleScreen(driver, session, currentState);
    }

    private static String abortCombatToCampaign(final AppDriver driver,
                                                final @Nullable Map<?, ?> session,
                                                final @Nullable AppState currentState) {
        cleanupCombatResources(currentState);
        if (session != null) {
            // 不写入可能已损坏的战斗结算数据；若来自生涯模拟器，保留 run combat simulator 让 CampaignState.prepare 回到原界面。
            session.remove(SESSION_BATTLE_RESULT);
        }
        final AppState campaignState = driver.getState(CAMPAIGN_STATE_ID);
        if (campaignState instanceof CrashRecoveryHooks.ResettableBaseGameState resettable) {
            resettable.ssoptimizer$clearNextState();
        }
        POLICY.markCombatAbortReturnStarted();
        LOGGER.warn("[SSOptimizer-CrashGuard] 已强制中止战斗，正在尝试返回生涯界面");
        return CAMPAIGN_STATE_ID;
    }

    private static String resetToTitleScreen(final AppDriver driver,
                                             final @Nullable Map<?, ?> session,
                                             final @Nullable AppState currentState) {
        cleanupCombatResources(currentState);
        if (session != null) {
            session.remove(SESSION_BATTLE_RESULT);
            session.remove(SESSION_COMBAT_SIMULATOR);
        }
        final AppState campaignStateObj = driver.getState(CAMPAIGN_STATE_ID);
        if (campaignStateObj instanceof CampaignState campaignState) {
            try {
                campaignState.setDialogType(null);
                campaignState.setEncounterDialog(null);
            } catch (final Throwable t) {
                LOGGER.warn("[SSOptimizer-CrashGuard] 清理 CampaignState 对话框状态失败", t);
            }
            if (campaignStateObj instanceof CrashRecoveryHooks.ResettableBaseGameState resettable) {
                resettable.ssoptimizer$clearNextState();
            }
        }
        final AppState titleStateObj = driver.getState(TITLE_STATE_ID);
        if (titleStateObj instanceof CrashRecoveryHooks.ResettableBaseGameState resettable) {
            resettable.ssoptimizer$clearNextState();
        }
        resetRenderAndUiStateSafely();
        LOGGER.warn("[SSOptimizer-CrashGuard] 已清理异常状态，正在返回主菜单");
        return TITLE_STATE_ID;
    }

    private static void cleanupCombatResources(final @Nullable AppState currentState) {
        if (currentState instanceof CrashRecoveryHooks.ResettableCombatState resettable) {
            try {
                resettable.ssoptimizer$resetForCrashRecovery();
            } catch (final Throwable t) {
                LOGGER.warn("[SSOptimizer-CrashGuard] 重置 CombatState 字段失败", t);
            }
        }
        try {
            CombatEngine.destroyInstance();
        } catch (final Throwable t) {
            LOGGER.warn("[SSOptimizer-CrashGuard] 销毁 CombatEngine 实例失败", t);
        }
        try {
            MusicManager.stopAllLoops();
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 停止循环音效失败: " + t.getMessage());
        }
        resetRenderAndUiStateSafely();
    }

    private static BackupResult trySaveCrashBackup() {
        final CampaignEngine engine;
        try {
            engine = CampaignEngine.getInstance();
        } catch (final Throwable t) {
            LOGGER.error("[SSOptimizer-CrashGuard] 获取 CampaignEngine 失败，无法保存崩溃备份", t);
            return new BackupResult(false, "", "", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
        if (engine == null) {
            return new BackupResult(false, "", "", "当前没有活跃的生涯引擎实例");
        }

        final String oldSaveDir = engine.getSaveDirName();
        final String oldSaveDesc = engine.getSaveDesc();
        final SaveGameData oldSaveData = CampaignGameManager.getCurrentSaveGameData();
        final String oldContinueName = CampaignGameManagerAccessor.ssoptimizer$getContinueCampaignName();
        String oldContinueSetting = null;
        boolean hasContinueSetting = false;
        try {
            oldContinueSetting = LauncherSettings.getInstance().getString("continue");
            hasContinueSetting = true;
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 读取继续游戏存档配置失败: " + t.getMessage());
        }

        String characterName = "player";
        try {
            if (engine.getCharacterData() != null && engine.getCharacterData().getName() != null
                    && !engine.getCharacterData().getName().isBlank()) {
                characterName = engine.getCharacterData().getName();
            }
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 读取角色名称失败，使用默认名称: " + t.getMessage());
        }

        final String backupDir = CampaignGameManager.generateSaveName(characterName + "_crash");
        final String timeText = BACKUP_TIME_FORMAT.format(Instant.now().atZone(ZoneId.systemDefault()));
        final String suffix = (oldSaveDesc != null && !oldSaveDesc.isBlank()) ? (" " + oldSaveDesc.trim()) : "";
        final String backupDesc = "[崩溃备份 " + timeText + "]" + suffix;

        savingCrashBackup = true;
        try {
            resetRenderAndUiStateSafely();
            engine.setSaveDirName(backupDir);
            engine.setSaveDesc(backupDesc);
            // 传入 null 避免触发已崩溃的 CampaignState UI 消息栏。
            final String error = CampaignGameManager.saveGame(null, 0L, false);
            if (error != null) {
                LOGGER.error("[SSOptimizer-CrashGuard] 崩溃备份保存失败: " + error);
                return new BackupResult(false, backupDir, backupDesc, error);
            }
            LOGGER.info("[SSOptimizer-CrashGuard] 崩溃备份已保存至独立槽位: dir=" + backupDir + ", desc=" + backupDesc);
            return new BackupResult(true, backupDir, backupDesc, "");
        } catch (final Throwable t) {
            LOGGER.error("[SSOptimizer-CrashGuard] 崩溃备份保存抛出异常", t);
            return new BackupResult(false, backupDir, backupDesc, CrashReportFormatter.formatShortError(t, ""));
        } finally {
            savingCrashBackup = false;
            try {
                engine.setSaveDirName(oldSaveDir);
                engine.setSaveDesc(oldSaveDesc);
                CampaignGameManager.setCurrentSaveGameData(oldSaveData);
                CampaignGameManagerAccessor.ssoptimizer$setContinueCampaignName(oldContinueName);
                if (hasContinueSetting) {
                    LauncherSettings.getInstance().setString("continue", oldContinueSetting);
                }
            } catch (final Throwable restoreFailure) {
                LOGGER.warn("[SSOptimizer-CrashGuard] 恢复原存档槽位元数据失败", restoreFailure);
            }
        }
    }

    private static CrashGuardPolicy.StateKind resolveStateKind(final @Nullable AppState state) {
        if (state instanceof ResourceLoaderState) {
            return CrashGuardPolicy.StateKind.STARTUP;
        }
        if (state instanceof TitleScreenState) {
            return CrashGuardPolicy.StateKind.TITLE_SCREEN;
        }
        if (state instanceof CampaignState) {
            return CrashGuardPolicy.StateKind.CAMPAIGN;
        }
        if (state instanceof CombatState) {
            return isCampaignCombat()
                    ? CrashGuardPolicy.StateKind.CAMPAIGN_COMBAT
                    : CrashGuardPolicy.StateKind.MISSION_COMBAT;
        }
        return CrashGuardPolicy.StateKind.OTHER;
    }

    private static boolean isCampaignCombat() {
        try {
            final CombatEngine engine = CombatEngine.getInstance();
            if (engine != null) {
                return CAMPAIGN_STATE_ID.equals(engine.getStateToReturnTo())
                        || engine.isInCampaign()
                        || engine.isInCampaignSim();
            }
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 读取 CombatEngine 战斗来源失败: " + t.getMessage());
        }
        return false;
    }

    private static CrashScenario resolveFatalScenarioForExit(final @Nullable Throwable error) {
        final GameFlowPhase phase = GameFrameTelemetry.currentRootPhase();
        if (phase == GameFlowPhase.STARTUP) {
            return CrashScenario.FATAL_STARTUP;
        }
        if (phase == GameFlowPhase.TITLE_SCREEN) {
            return CrashScenario.FATAL_TITLE_SCREEN;
        }
        if (error != null && CrashGuardPolicy.isFatalVmError(error)) {
            return CrashScenario.FATAL_UNRECOVERABLE;
        }
        return CrashScenario.FATAL_UNRECOVERABLE;
    }

    private static boolean isRenderThreadHealthyForRecovery() {
        final RenderHealthSnapshot snapshot = FreezeWatchdog.captureRenderHealth();
        if (snapshot == null) {
            return true;
        }
        return snapshot.renderThreadAlive() && snapshot.running() && !snapshot.shutdownRequested();
    }

    private static CrashReportExporter.@Nullable ExportResult exportReportIfEnabled(final CrashScenario scenario,
                                                                                    final String stateClassName,
                                                                                    final @Nullable String extraSummary,
                                                                                    final @Nullable Throwable error) {
        if (!readConfigBoolean(SsoConfigSchema.DIAGNOSTICS_CRASH_REPORT_EXPORT, true)) {
            return null;
        }
        return CrashReportExporter.export(scenario, stateClassName, extraSummary, error, POLICY.recoveryCount());
    }

    private static void markPlayerConfirmedExit(final Throwable error) {
        handledExitThrowable = error;
        handledExitExport = null;
        fatalExportDoneForThrowable = true;
        playerConfirmedExit = true;
    }

    private static void prepareDesktopForDialog() {
        try {
            if (Mouse.isCreated() && Mouse.isGrabbed()) {
                Mouse.setGrabbed(false);
            }
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 释放鼠标捕获失败: " + t.getMessage());
        }
        if (!isRenderThreadHealthyForRecovery()) {
            return;
        }
        final Runnable releaseFullscreen = releaseFullscreenAction;
        if (releaseFullscreen != null) {
            try {
                releaseFullscreen.run();
            } catch (final Throwable t) {
                LOGGER.warn("[SSOptimizer-CrashGuard] 弹窗前退出全屏失败", t);
            }
        }
    }

    private static void resetFrameTelemetryAndLocks() {
        FramePacer.reset();
        GameFrameTelemetry.endFrame("CRASHED");
        GameFrameTelemetry.endActiveLoadStageIfAny();
        try {
            Global.LOADING_SAVE = false;
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 复位 Global.LOADING_SAVE 失败: " + t.getMessage());
        }
        try {
            TextureManager.setLazyLoadingEnabled(false);
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 复位 TextureManager 懒加载标志失败: " + t.getMessage());
        }
    }

    private static void resetRenderAndUiStateSafely() {
        try {
            FocusedComponentTracker.clearFocusedComponents();
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 清理 FocusedComponentTracker 失败: " + t.getMessage());
        }
        try {
            final Runnable resetScissor = scissorStackResetAction;
            if (resetScissor != null) {
                resetScissor.run();
            }
            final Stack<?> stack = ScissorStackAccessor.ssoptimizer$getRectStack();
            if (stack != null) {
                stack.clear();
            }
            ScissorStack.disableScissor();
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer-CrashGuard] 清理 ScissorStack 失败: " + t.getMessage());
        }
        final Runnable resetRender = renderStateResetAction;
        if (resetRender != null) {
            try {
                resetRender.run();
            } catch (final Throwable t) {
                LOGGER.warn("[SSOptimizer-CrashGuard] 复位渲染桥接状态失败", t);
            }
        }
    }

    private static boolean readConfigBoolean(final ConfigOption option,
                                             final boolean defaultValue) {
        try {
            return SsoConfig.getBoolean(option);
        } catch (final Throwable t) {
            LOGGER.warn("[SSOptimizer-CrashGuard] 读取配置项 " + option.key() + " 失败，使用默认值 " + defaultValue, t);
            return defaultValue;
        }
    }

    private record BackupResult(boolean success, String saveDirName, String description, String errorMessage) {
    }

}
