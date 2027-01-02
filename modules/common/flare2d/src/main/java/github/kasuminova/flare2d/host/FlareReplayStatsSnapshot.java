package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 单次渲染提交在 Flare2D 回放端结算的统计快照。
 * 计数器均在渲染线程无锁累加，并在提交终结时快照归零。
 */
@ExperimentalFlareApi
public record FlareReplayStatsSnapshot(
        int draws,
        int batches,
        int breakPipeline,
        int breakState,
        int breakTexture,
        int breakCapacity,
        int breakLegacy,
        long uploadedBytes,
        int wraps,
        int fencesCreated,
        long fenceWaitNs,
        int stateChanges
) {

    public static final FlareReplayStatsSnapshot EMPTY = new FlareReplayStatsSnapshot(0, 0, 0, 0, 0, 0, 0, 0L, 0, 0, 0L, 0);

    public boolean isEmpty() {
        return draws == 0
                && batches == 0
                && uploadedBytes == 0L
                && wraps == 0
                && fencesCreated == 0
                && fenceWaitNs == 0L
                && stateChanges == 0;
    }

    /**
     * 以紧凑键值串输出非零合批中断原因（如 {@code pipeline=3,texture=5,legacy=2}），无中断时返回空串。
     */
    public String formatBreaksByReason() {
        if (breakPipeline == 0 && breakState == 0 && breakTexture == 0 && breakCapacity == 0 && breakLegacy == 0) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(64);
        appendReason(sb, "pipeline", breakPipeline);
        appendReason(sb, "state", breakState);
        appendReason(sb, "texture", breakTexture);
        appendReason(sb, "capacity", breakCapacity);
        appendReason(sb, "legacy", breakLegacy);
        return sb.toString();
    }

    private static void appendReason(final StringBuilder sb, final String name, final int count) {
        if (count <= 0) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append(',');
        }
        sb.append(name).append('=').append(count);
    }

}
