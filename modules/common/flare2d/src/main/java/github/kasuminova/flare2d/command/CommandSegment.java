package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 由 {@link CommandEncoder#seal()} 封口产出的只读命令段。
 *
 * <p>线程模型约束：封口后内容不可变，可安全交接至渲染线程由回放会话按序消费；
 * 在渲染线程完成消费前，对应的编码器不得调用 {@link CommandEncoder#reset()} 复用其数据页。
 */
@ExperimentalFlareApi
public interface CommandSegment {

    /** 返回当前命令段是否不含任何录制条目。 */
    boolean isEmpty();

    /** 返回当前命令段中的条目总数。 */
    int entryCount();

    /** 按严格录制顺序向指定接收器回放全部条目。 */
    void replay(CommandSink sink);
}
