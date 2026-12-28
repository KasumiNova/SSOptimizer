package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 周期性汇总的 Flare2D 回放诊断快照：包含断批转移对 Top 榜单与按管线统计的绘制和字节流量。
 */
@ExperimentalFlareApi
public record FlareReplayDiagnosticsSnapshot(
        String topPipelineBreaks,
        String topStateBreaks,
        String topTextureBreaks,
        String topLegacyBreaks,
        String topPipelineWork
) {
    public static final FlareReplayDiagnosticsSnapshot EMPTY =
            new FlareReplayDiagnosticsSnapshot("", "", "", "", "");

    public boolean isEmpty() {
        return topPipelineBreaks.isEmpty()
                && topStateBreaks.isEmpty()
                && topTextureBreaks.isEmpty()
                && topLegacyBreaks.isEmpty()
                && topPipelineWork.isEmpty();
    }
}
