package github.kasuminova.stride;

/**
 * 单工作线程专用的自适应短自旋闸门。
 * 仅当上一轮确实执行了任务且当前不处于超时冷却期时，才允许本次空闲进入短自旋；
 * 一旦自旋超时进入休眠，进入多轮冷却以消除长间隔帧循环中的周期性无效自旋；
 * 一旦短自旋成功命中下一批次，立即清零冷却计数。
 */
final class StrideWorkerSpinGate {

    static final int TIMEOUT_COOLDOWN_ROUNDS = 4;

    private boolean executedWork;
    private int     cooldownRemaining;

    void recordWorkExecuted() {
        executedWork = true;
    }

    boolean consumeSpinAllowance() {
        final boolean worked = executedWork;
        executedWork = false;
        if (!worked) {
            return false;
        }
        if (cooldownRemaining > 0) {
            cooldownRemaining--;
            return false;
        }
        return true;
    }

    void recordSpinHit() {
        cooldownRemaining = 0;
    }

    void recordSpinTimedOut() {
        cooldownRemaining = TIMEOUT_COOLDOWN_ROUNDS;
    }

}
