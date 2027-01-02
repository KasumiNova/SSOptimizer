package github.kasuminova.ssoptimizer.util.jvm;

/**
 * 进程级操作系统调度与亲和性元数据快照。
 *
 * @param affinityMask    进程 CPU 亲和性十六进制掩码（如 {@code 0xFFF}），不可获取时为空串
 * @param affinityCores   亲和性掩码允许调度的逻辑核数，不可获取时为 {@code -1}
 * @param processPriority 进程调度优先级（如 Windows {@code NORMAL}/{@code HIGH} 或 Linux {@code nice=0}），不可获取时为空串
 * @param ecoQos          Windows EcoQoS 电源节流状态（{@code ENABLED}/{@code DISABLED}/{@code DEFAULT}/{@code UNSUPPORTED}），非 Windows 或不可获取时为空串
 */
public record ProcessSchedulingInfo(
        String affinityMask,
        int affinityCores,
        String processPriority,
        String ecoQos
) {

    public static final ProcessSchedulingInfo EMPTY = new ProcessSchedulingInfo("", -1, "", "");

    public ProcessSchedulingInfo {
        affinityMask = affinityMask != null ? affinityMask : "";
        processPriority = processPriority != null ? processPriority : "";
        ecoQos = ecoQos != null ? ecoQos : "";
    }

}
