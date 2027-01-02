package github.kasuminova.ssoptimizer.common.combat.ai;

import org.apache.log4j.Logger;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于运行时行为探测对第三方 {@code ShipAIPlugin} 分类：
 * 初始在主线程探测，确认仅委托原版核心 AI 且外层无全局引擎写入时晋升为并行包装器；
 * 触发全局引擎写入、连续达到上限仍未进入原版 AI 或并行执行抛异常时永久固定为串行。
 */
public final class ModAiParallelClassifier {

    static final int MAX_PROBES_WITHOUT_DELEGATION = 3;

    private static final Logger LOGGER = Logger.getLogger(ModAiParallelClassifier.class);

    private static final ModAiParallelClassifier SHARED = new ModAiParallelClassifier();

    public enum State {
        PROBING,
        WRAPPER_PARALLEL,
        SERIAL_ONLY
    }

    private final ClassValue<ClassSlot> slots = new ClassValue<>() {

        @Override
        protected ClassSlot computeValue(final Class<?> type) {
            return new ClassSlot();
        }

    };

    public static ModAiParallelClassifier shared() {
        return SHARED;
    }

    public State classify(final Class<?> aiClass) {
        if (aiClass == null) {
            return State.SERIAL_ONLY;
        }
        return slots.get(aiClass).state;
    }

    public State finishProbe(final Class<?> aiClass,
                             final boolean delegatedToVanilla,
                             final boolean unsafeMutation) {
        if (aiClass == null) {
            return State.SERIAL_ONLY;
        }
        final ClassSlot slot = slots.get(aiClass);
        synchronized (slot) {
            if (slot.state != State.PROBING) {
                return slot.state;
            }
            if (unsafeMutation) {
                slot.state = State.SERIAL_ONLY;
                return State.SERIAL_ONLY;
            }
            if (delegatedToVanilla) {
                slot.state = State.WRAPPER_PARALLEL;
                return State.WRAPPER_PARALLEL;
            }
            slot.probesWithoutDelegation++;
            if (slot.probesWithoutDelegation >= MAX_PROBES_WITHOUT_DELEGATION) {
                slot.state = State.SERIAL_ONLY;
                return State.SERIAL_ONLY;
            }
            return State.PROBING;
        }
    }

    public void demoteToSerial(final Class<?> aiClass, final Throwable cause) {
        if (aiClass == null) {
            return;
        }
        final ClassSlot slot = slots.get(aiClass);
        final State previous;
        synchronized (slot) {
            previous = slot.state;
            slot.state = State.SERIAL_ONLY;
        }
        if (previous == State.WRAPPER_PARALLEL && slot.demoteLogged.compareAndSet(false, true)) {
            LOGGER.warn("[SSOptimizer] 模组舰船 AI 包装器并行执行异常，已永久降级为主线程串行执行: "
                    + aiClass.getName(), cause);
        }
    }

    private static final class ClassSlot {

        private volatile State      state        = State.PROBING;
        private final AtomicBoolean demoteLogged = new AtomicBoolean();

        private int probesWithoutDelegation;

    }

}
