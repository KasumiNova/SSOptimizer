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
}
