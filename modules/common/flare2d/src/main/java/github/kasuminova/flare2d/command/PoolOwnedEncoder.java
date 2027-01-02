package github.kasuminova.flare2d.command;

import java.util.function.Consumer;

/**
 * 供 {@code CommandEncoderPool} 使用的编码器所有权协议，避免在池中使用并发哈希表记录借出集合。
 */
public interface PoolOwnedEncoder {

    boolean tryClaimPoolOwner(Object pool);

    boolean isOwnedByPool(Object pool);

    boolean releasePoolOwner(Object pool);

    Runnable getOrCreateReleaseCallback(Object pool, Consumer<CommandEncoder> onReturn);

    /**
     * 释放当前持有的堆内数据页并归还其容量统计（编码器壳、条目数组与所有权保持不变）。
     * 供资源池在超出数据页保留预算时回收大页、继续复用编码器壳。
     */
    void trimDataPage();

}
