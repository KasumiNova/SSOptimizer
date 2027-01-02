package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import java.awt.AWTError;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

public final class CrashDialogPresenter {

    private static final Logger LOGGER = Logger.getLogger(CrashDialogPresenter.class);

    private CrashDialogPresenter() {
    }

    public enum ActionId {
        SAVE_CRASH_BACKUP_AND_MENU,
        ABORT_COMBAT_TO_CAMPAIGN,
        RETURN_TO_MAIN_MENU,
        CONTINUE_AFTER_NOTICE,
        EXIT_GAME
    }

    public record ActionOption(
            ActionId id,
            String buttonLabel,
            String confirmTitle,
            String confirmBody
    ) {
    }

    public record DialogRequest(
            String windowTitle,
            String heading,
            String description,
            @Nullable String errorSummary,
            @Nullable String stackPreview,
            CrashReportExporter.@Nullable ExportResult exportResult,
            List<ActionOption> options,
            @Nullable ActionOption windowCloseOption
    ) {
    }

    public static boolean isInteractiveDesktopAvailable() {
        if (GraphicsEnvironment.isHeadless()) {
            return false;
        }
        return !Boolean.getBoolean("ssoptimizer.crash.noDialog")
                && !Boolean.getBoolean("ssoptimizer.launcher.noDialog")
                && !Boolean.getBoolean("ssoptimizer.automation.enabled")
                && !Boolean.getBoolean("ssoptimizer.benchmark.enabled");
    }

    public static ActionId showAndConfirm(final DialogRequest request, final ActionId fallbackWhenNonInteractive) {
        if (!isInteractiveDesktopAvailable()) {
            return fallbackWhenNonInteractive;
        }
        final AtomicReference<ActionId> selected = new AtomicReference<>(fallbackWhenNonInteractive);
        final Runnable task = () -> selected.set(showModalDialogOnEdt(request, fallbackWhenNonInteractive));
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                task.run();
            } else {
                SwingUtilities.invokeAndWait(task);
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("[SSOptimizer] 等待崩溃对话框关闭时被中断", e);
        } catch (final InvocationTargetException e) {
            LOGGER.warn("[SSOptimizer] 显示崩溃对话框失败", e.getCause());
        } catch (final RuntimeException | LinkageError | AWTError e) {
            LOGGER.warn("[SSOptimizer] 显示崩溃对话框失败", e);
        }
        return selected.get();
    }

    public static void showConfirmedNotice(final String windowTitle,
                                           final String heading,
                                           final String body,
                                           final CrashReportExporter.@Nullable ExportResult exportResult,
                                           final String confirmText) {
        final ActionOption confirm = new ActionOption(
                ActionId.CONTINUE_AFTER_NOTICE,
                "确认",
                "二次确认",
                confirmText
        );
        showAndConfirm(new DialogRequest(
                windowTitle,
                heading,
                body,
                "",
                "",
                exportResult,
                List.of(confirm),
                confirm
        ), ActionId.CONTINUE_AFTER_NOTICE);
    }

    private static ActionId showModalDialogOnEdt(final DialogRequest request,
                                                 final ActionId fallbackWhenNonInteractive) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (final Exception e) {
            LOGGER.debug("[SSOptimizer] 设置系统对话框外观失败，继续使用默认外观: " + e.getMessage());
        }

        final AtomicReference<ActionId> result = new AtomicReference<>(fallbackWhenNonInteractive);
        final JDialog dialog = new JDialog((Frame) null, request.windowTitle(), Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        dialog.setAlwaysOnTop(true);

        final JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        final JPanel headerPanel = new JPanel();
        headerPanel.setLayout(new BoxLayout(headerPanel, BoxLayout.Y_AXIS));

        final JLabel titleLabel = new JLabel(request.heading());
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD, 16.0f));
        titleLabel.setForeground(new Color(175, 35, 35));
        titleLabel.setAlignmentX(JPanel.LEFT_ALIGNMENT);
        headerPanel.add(titleLabel);
        headerPanel.add(Box.createVerticalStrut(6));

        final JTextArea descArea = new JTextArea(request.description());
        descArea.setEditable(false);
        descArea.setLineWrap(true);
        descArea.setWrapStyleWord(true);
        descArea.setOpaque(false);
        descArea.setFont(UIManager.getFont("Label.font"));
        descArea.setAlignmentX(JPanel.LEFT_ALIGNMENT);
        headerPanel.add(descArea);

        root.add(headerPanel, BorderLayout.NORTH);

        final JPanel centerPanel = new JPanel(new BorderLayout(8, 10));
        centerPanel.add(buildReportLocationPanel(dialog, request.exportResult()), BorderLayout.NORTH);

        final String errorSummary = request.errorSummary();
        final String stackPreview = request.stackPreview();
        if ((errorSummary != null && !errorSummary.isBlank())
                || (stackPreview != null && !stackPreview.isBlank())) {
            final StringBuilder detail = new StringBuilder(1024);
            if (errorSummary != null && !errorSummary.isBlank()) {
                detail.append("错误摘要：").append(errorSummary).append('\n');
            }
            if (stackPreview != null && !stackPreview.isBlank()) {
                if (detail.length() > 0) {
                    detail.append('\n');
                }
                detail.append(stackPreview);
            }
            final JTextArea detailArea = new JTextArea(detail.toString());
            detailArea.setEditable(false);
            detailArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            detailArea.setCaretPosition(0);
            final JScrollPane scroll = new JScrollPane(detailArea);
            scroll.setPreferredSize(new Dimension(680, 220));
            scroll.setBorder(BorderFactory.createTitledBorder("异常详情（供排查参考）"));
            centerPanel.add(scroll, BorderLayout.CENTER);
        }

        root.add(centerPanel, BorderLayout.CENTER);

        final JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        for (final ActionOption option : request.options()) {
            final JButton btn = new JButton(option.buttonLabel());
            btn.addActionListener(ev -> {
                if (confirmAction(dialog, option, request.exportResult())) {
                    result.set(option.id());
                    dialog.dispose();
                }
            });
            buttonRow.add(btn);
        }
        root.add(buttonRow, BorderLayout.SOUTH);

        dialog.addWindowListener(new WindowAdapter() {

            @Override
            public void windowClosing(final WindowEvent e) {
                final ActionOption closeOpt = request.windowCloseOption();
                if (closeOpt != null && confirmAction(dialog, closeOpt, request.exportResult())) {
                    result.set(closeOpt.id());
                    dialog.dispose();
                }
            }

        });

        dialog.setContentPane(root);
        dialog.pack();
        dialog.setMinimumSize(new Dimension(700, 320));
        dialog.setLocationRelativeTo(null);
        dialog.toFront();
        dialog.setVisible(true);
        return result.get();
    }

    private static JPanel buildReportLocationPanel(final JDialog owner,
                                                   final CrashReportExporter.@Nullable ExportResult exportResult) {
        final JPanel panel = new JPanel(new BorderLayout(8, 6));
        panel.setBorder(BorderFactory.createTitledBorder("崩溃报告位置（求助时请优先提供此文件）"));

        if (exportResult instanceof CrashReportExporter.ExportResult.Exported exported) {
            final Path reportFile = exported.reportFile();
            final Path reportsDir = exported.reportsDir();
            final JTextField pathField = new JTextField(reportFile.toString());
            pathField.setEditable(false);
            pathField.setCaretPosition(0);
            panel.add(pathField, BorderLayout.CENTER);

            final JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            final JButton openBtn = new JButton("打开报告目录");
            openBtn.addActionListener(ev -> openReportLocation(owner, reportFile, reportsDir));
            final JButton copyBtn = new JButton("复制路径");
            copyBtn.addActionListener(ev -> {
                copyToClipboard(reportFile.toString());
                copyBtn.setText("已复制路径");
            });
            actions.add(openBtn);
            actions.add(copyBtn);
            panel.add(actions, BorderLayout.EAST);

            final String hint = exported.archiveFormat()
                    ? "该压缩包已整理完整日志、运行环境、模组清单与设备信息，反馈问题时请优先发送此压缩包。"
                    : "压缩包写入受限，已改为导出纯文本崩溃报告；反馈问题时请一并发送该文件与 logs/starsector.log。";
            final JLabel hintLabel = new JLabel(hint);
            panel.add(hintLabel, BorderLayout.SOUTH);
        } else if (exportResult instanceof CrashReportExporter.ExportResult.Failed failed) {
            final JLabel failedLabel = new JLabel("崩溃报告导出失败（原因：" + failed.reason()
                    + "），请前往游戏目录 logs/starsector.log 查看日志。");
            panel.add(failedLabel, BorderLayout.CENTER);
        } else {
            final JLabel disabledLabel = new JLabel("崩溃报告自动导出已关闭，请前往游戏目录 logs/starsector.log 查看日志。");
            panel.add(disabledLabel, BorderLayout.CENTER);
        }
        return panel;
    }

    private static boolean confirmAction(final JDialog owner,
                                         final ActionOption option,
                                         final CrashReportExporter.@Nullable ExportResult exportResult) {
        final StringBuilder msg = new StringBuilder(256);
        msg.append(option.confirmBody());
        if (exportResult instanceof CrashReportExporter.ExportResult.Exported exported) {
            msg.append("\n\n崩溃报告位置：\n").append(exported.reportFile());
        }
        final Object[] buttons = {"确认执行", "返回上一步"};
        final int choice = JOptionPane.showOptionDialog(
                owner,
                msg.toString(),
                option.confirmTitle(),
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE,
                null,
                buttons,
                buttons[0]
        );
        return choice == JOptionPane.YES_OPTION;
    }

    private static void openReportLocation(final JDialog owner,
                                           final @Nullable Path reportFile,
                                           final @Nullable Path reportsDir) {
        final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("win") && reportFile != null && Files.exists(reportFile)) {
                new ProcessBuilder("explorer.exe", "/select," + reportFile.toAbsolutePath()).start();
                return;
            }
            if (os.contains("mac") && reportFile != null && Files.exists(reportFile)) {
                new ProcessBuilder("open", "-R", reportFile.toAbsolutePath().toString()).start();
                return;
            }
            final Path targetDir = reportsDir != null && Files.isDirectory(reportsDir)
                    ? reportsDir
                    : (reportFile != null ? reportFile.getParent() : null);
            if (targetDir == null) {
                return;
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(targetDir.toFile());
                return;
            }
            if (os.contains("linux")) {
                new ProcessBuilder("xdg-open", targetDir.toAbsolutePath().toString()).start();
                return;
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 自动打开崩溃报告目录失败: " + reportsDir, e);
        }
        JOptionPane.showMessageDialog(
                owner,
                "未能自动打开文件管理器，请手动前往以下路径查找崩溃报告：\n"
                        + (reportFile != null ? reportFile : reportsDir),
                "提示",
                JOptionPane.INFORMATION_MESSAGE
        );
    }

    private static void copyToClipboard(final String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
        } catch (final RuntimeException | AWTError e) {
            LOGGER.warn("[SSOptimizer] 复制崩溃报告路径到剪贴板失败", e);
        }
    }

}
