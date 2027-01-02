package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.jspecify.annotations.Nullable;

/**
 * 由 {@link CommandEncoder#seal()} 封口产出的只读命令段。
 *
 * <p>线程模型约束：封口后内容不可变，可安全交接至渲染线程由回放会话按序消费；
 * 在渲染线程完成消费前，对应的编码器不得调用 {@link CommandEncoder#reset()} 复用其数据页。
 */
@ExperimentalFlareApi
public interface CommandSegment {

    /**
     * 返回当前命令段是否不含任何录制条目。
     */
    boolean isEmpty();

    /**
     * 返回当前命令段中的条目总数。
     */
    int entryCount();

    /**
     * 返回当前命令段是否包含经 {@link CommandEncoder#recordLegacy(Runnable)} 录制的兼容域动作。
     */
    default boolean containsLegacyActions() {
        return false;
    }

    /**
     * 返回当前命令段是否包含经 {@link CommandEncoder#recordExternal} 或 {@link CommandEncoder#appendSegment} 录制的复合切片条目。
     */
    default boolean hasExternalEntries() {
        return false;
    }

    /**
     * 读取复合命令段在指定下标处的外部载荷或子命令段；若当前条目是普通现代命令则返回 {@code null}。
     */
    default @Nullable Object externalEntryAt(int index) {
        return null;
    }

    /**
     * 在提交前原地替换指定下标处的外部载荷（用于诊断探针包装）；仅允许对 {@link CommandEncoder#recordExternal} 条目调用。
     */
    default void replaceExternalEntryAt(int index, Object replacement) {
        throw new UnsupportedOperationException("当前 CommandSegment 不支持替换外部条目");
    }

    /**
     * 按严格录制顺序向指定接收器回放全部条目。
     */
    void replay(CommandSink sink);

    /**
     * 通知命令段正常消费完毕并归还其独占的数据页或池化编码器，不再对已执行的外部条目调用丢弃回调。
     * 实现必须保证幂等且线程安全。
     */
    default void releaseConsumed() {
        release();
    }

    /**
     * 从 {@code startIndex} 起释放尚未执行的外部载荷与子命令段，并归还编码器资源；实现必须幂等且线程安全。
     */
    default void discardFrom(int startIndex, @Nullable Throwable primaryFailure) {
        release();
    }

    /**
     * 通知命令段已被消费完毕或被丢弃，归还其独占的 CPU 数据页或外部池化资源。
     * 若命令段包含尚未消费的外部载荷或子命令段，同时安全释放它们。
     * 实现必须保证幂等且线程安全：多次调用仅首次生效，严禁双重释放。
     */
    default void release() {
    }

}
