package github.kasuminova.ssoptimizer.common.combat.ai;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 统一管理模组脚本与模组舰船 AI 的互斥锁、进入原版核心 AI 时的临时释锁以及主线程行为探测窗口。
 * 全局锁序固定为 {@code modScriptLock -> modShipAiLock}：进入原版核心 AI 前按逆序完全释放两把锁，
 * 退出原版核心 AI 时按正序恢复原有重入次数；在模组系统脚本嵌套执行期间禁止释锁。
 */
final class ModAiLockGate {

    private static final int TOKEN_PROBE       = Integer.MIN_VALUE;
    private static final int HOLD_COUNT_MASK   = 0x7FFF;
    private static final int SCRIPT_HOLD_SHIFT = 15;

    private final ModAiParallelClassifier classifier;

    private final ReentrantLock modScriptLock = new ReentrantLock();
    private final ReentrantLock modShipAiLock = new ReentrantLock();

    private final ThreadLocal<ThreadState> threadState = ThreadLocal.withInitial(ThreadState::new);

    private final AtomicInteger activeWrapperParallelCount = new AtomicInteger();

    private volatile boolean probeWindowActive;

    ModAiLockGate(final ModAiParallelClassifier classifier) {
        this.classifier = classifier;
    }

    ReentrantLock modScriptLock() {
        return modScriptLock;
    }

    ReentrantLock modShipAiLock() {
        return modShipAiLock;
    }

    ModAiParallelClassifier classifier() {
        return classifier;
    }

    ModAiParallelClassifier.State classify(final Class<?> aiClass) {
        return classifier.classify(aiClass);
    }

    boolean isProbing(final Class<?> aiClass) {
        return classifier.classify(aiClass) == ModAiParallelClassifier.State.PROBING;
    }

    boolean isWrapperParallel(final Class<?> aiClass) {
        return classifier.classify(aiClass) == ModAiParallelClassifier.State.WRAPPER_PARALLEL;
    }

    void demoteToSerial(final Class<?> aiClass, final Throwable cause) {
        classifier.demoteToSerial(aiClass, cause);
    }

    void lockShipAi() {
        modShipAiLock.lock();
    }

    void unlockShipAi() {
        modShipAiLock.unlock();
    }

    void enterModScriptGuard() {
        modScriptLock.lock();
        threadState.get().scriptGuardDepth++;
    }

    void exitModScriptGuard() {
        try {
            threadState.get().scriptGuardDepth--;
        } finally {
            modScriptLock.unlock();
        }
    }

    void enterModShipAiAdvance(final boolean allowPassThrough) {
        modScriptLock.lock();
        try {
            modShipAiLock.lock();
        } catch (final Throwable t) {
            modScriptLock.unlock();
            throw t;
        }
        if (allowPassThrough) {
            activeWrapperParallelCount.incrementAndGet();
            threadState.get().wrapperParallelDepth++;
        }
    }

    void exitModShipAiAdvance(final boolean allowPassThrough) {
        try {
            if (allowPassThrough) {
                try {
                    threadState.get().wrapperParallelDepth--;
                } finally {
                    activeWrapperParallelCount.decrementAndGet();
                }
            }
        } finally {
            try {
                modShipAiLock.unlock();
            } finally {
                modScriptLock.unlock();
            }
        }
    }

    boolean isProbingOutsideVanillaAi() {
        if (!probeWindowActive) {
            return false;
        }
        final ThreadState state = threadState.get();
        return state.probeActive && state.vanillaAiDepth == 0;
    }

    void markProbeUnsafe() {
        if (!probeWindowActive) {
            return;
        }
        final ThreadState state = threadState.get();
        if (state.probeActive && state.vanillaAiDepth == 0) {
            state.probeUnsafeMutation = true;
        }
    }

    void runWithProbe(final Class<?> aiClass, final Runnable action) {
        final ThreadState state = threadState.get();
        final boolean prevProbeActive = state.probeActive;
        final boolean prevDelegated = state.probeDelegatedToVanilla;
        final boolean prevUnsafe = state.probeUnsafeMutation;
        final int prevVanillaDepth = state.vanillaAiDepth;
        final boolean prevWindow = this.probeWindowActive;

        state.probeActive = true;
        state.probeDelegatedToVanilla = false;
        state.probeUnsafeMutation = false;
        state.vanillaAiDepth = 0;
        this.probeWindowActive = true;

        boolean completedNormally = false;
        boolean delegated = false;
        boolean unsafe = false;
        try {
            action.run();
            delegated = state.probeDelegatedToVanilla;
            unsafe = state.probeUnsafeMutation;
            completedNormally = true;
        } finally {
            final boolean observedUnsafe = state.probeUnsafeMutation;
            this.probeWindowActive = prevWindow;
            state.probeActive = prevProbeActive;
            state.probeDelegatedToVanilla = prevDelegated;
            state.probeUnsafeMutation = prevUnsafe;
            state.vanillaAiDepth = prevVanillaDepth;
            if (completedNormally) {
                classifier.finishProbe(aiClass, delegated, unsafe);
            } else if (observedUnsafe) {
                classifier.finishProbe(aiClass, false, true);
            }
        }
    }

    int onVanillaAiEnter() {
        if (!probeWindowActive && activeWrapperParallelCount.get() == 0) {
            return 0;
        }
        final ThreadState state = threadState.get();
        if (state.probeActive) {
            state.probeDelegatedToVanilla = true;
            state.vanillaAiDepth++;
            return TOKEN_PROBE;
        }
        if (state.wrapperParallelDepth <= 0 || state.scriptGuardDepth > 0) {
            return 0;
        }
        final int shipAiHolds = modShipAiLock.getHoldCount();
        final int scriptHolds = modScriptLock.getHoldCount();
        if (shipAiHolds == 0 && scriptHolds == 0) {
            return 0;
        }
        if (shipAiHolds > HOLD_COUNT_MASK || scriptHolds > HOLD_COUNT_MASK) {
            return 0;
        }
        for (int i = 0; i < shipAiHolds; i++) {
            modShipAiLock.unlock();
        }
        for (int i = 0; i < scriptHolds; i++) {
            modScriptLock.unlock();
        }
        return (scriptHolds << SCRIPT_HOLD_SHIFT) | shipAiHolds;
    }

    void onVanillaAiExit(final int token) {
        if (token == 0) {
            return;
        }
        if ((token & TOKEN_PROBE) != 0) {
            threadState.get().vanillaAiDepth--;
            return;
        }
        final int shipAiHolds = token & HOLD_COUNT_MASK;
        final int scriptHolds = (token >>> SCRIPT_HOLD_SHIFT) & HOLD_COUNT_MASK;
        for (int i = 0; i < scriptHolds; i++) {
            modScriptLock.lock();
        }
        for (int i = 0; i < shipAiHolds; i++) {
            modShipAiLock.lock();
        }
    }

    private static final class ThreadState {

        int     scriptGuardDepth;
        int     wrapperParallelDepth;
        boolean probeActive;
        boolean probeDelegatedToVanilla;
        boolean probeUnsafeMutation;
        int     vanillaAiDepth;

    }

}
