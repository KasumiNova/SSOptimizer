package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 并行命令编码逻辑槽位的状态枚举。
 *
 * <p>合法转移仅允许从 {@link #PENDING} 单向进入终态（{@link #READY}、{@link #EMPTY}、{@link #FAILED} 或 {@link #CANCELLED}）。
 */
@ExperimentalFlareApi
public enum SlotState {
    /**
     * 已预留槽位，等待工作线程完成纯编码。
     */
    PENDING,
    /**
     * 纯编码完成并产出非空命令段或批处理载荷，等待主线程按序发布。
     */
    READY,
    /**
     * 纯编码完成但无可见输出，发布阶段直接跳过。
     */
    EMPTY,
    /**
     * 纯编码阶段发生异常，附带首个根因异常供主线程回退或中止帧。
     */
    FAILED,
    /**
     * 批次提前取消或异常中止，该槽位不再执行。
     */
    CANCELLED
}
