package github.kasuminova.flare2d.bridge.opengl.queue;

/**
 * 同实现的相邻命令合并执行；runHead 重置累积状态，runTail 结束当前合并批并提交真实 GL 调用。
 */
public interface MergedBatchCommand extends GlCommand {

    void executeMerged(boolean runHead, boolean runTail);

    @Override
    default void execute() {
        executeMerged(true, true);
    }

}
