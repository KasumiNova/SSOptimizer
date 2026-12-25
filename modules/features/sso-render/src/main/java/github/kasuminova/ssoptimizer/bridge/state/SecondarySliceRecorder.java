package github.kasuminova.ssoptimizer.bridge.state;

import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.GlCommand;
import github.kasuminova.ssoptimizer.common.render.queue.ProbeSiteCommand;
import github.kasuminova.ssoptimizer.common.render.queue.RenderFrame;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * 单船或单段次级命令切片，在工作线程独占写入，汇合后由主线程按原顺序批量提交进主帧。
 */
public final class SecondarySliceRecorder {
    private static final Logger LOGGER = Logger.getLogger(SecondarySliceRecorder.class);

    private final ArrayList<GlCommand> commands = new ArrayList<>(16);
    private final RenderFrame dedupFrame = new RenderFrame();
    private boolean fallback;
    private String fallbackReason;

    public RenderFrame dedupFrame() {
        return dedupFrame;
    }

    public int submitAndGetSeq(final GlCommand command) {
        commands.add(command);
        return dedupFrame.nextSliceCommitSeq();
    }

    public List<GlCommand> commands() {
        return commands;
    }

    public boolean isFallback() {
        return fallback;
    }

    public String fallbackReason() {
        return fallbackReason;
    }

    public void markFallback(final String reason) {
        this.fallback = true;
        this.fallbackReason = reason;
    }

    public void reset() {
        discardRecordedCommands();
        fallback = false;
        fallbackReason = null;
    }

    /** 仅在命令所有权已成功移交 RenderQueue 后调用，清空列表引用但不释放命令资源。 */
    public void clearAfterSubmit() {
        commands.clear();
        fallback = false;
        fallbackReason = null;
    }

    /** 切片未提交或中止回退时，安全释放所有一次性命令持有的池化资源。 */
    public void discardRecordedCommands() {
        for (int i = 0; i < commands.size(); i++) {
            final GlCommand command = commands.get(i);
            if (ProbeSiteCommand.unwrap(command) instanceof DiscardableGlCommand owned) {
                try {
                    owned.discard();
                } catch (Throwable failure) {
                    LOGGER.error("[SSOptimizer] 释放中止次级切片中的 GL 命令资源失败", failure);
                }
            }
        }
        commands.clear();
    }
}
