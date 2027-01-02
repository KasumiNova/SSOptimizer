package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.ai.AI;

import java.util.concurrent.locks.ReentrantLock;

public final class ModAiParallelBridge {

    private static final ModAiLockGate GATE = new ModAiLockGate(ModAiParallelClassifier.shared());

    private ModAiParallelBridge() {
    }

    public static ReentrantLock modScriptLock() {
        return GATE.modScriptLock();
    }

    public static ReentrantLock modShipAiLock() {
        return GATE.modShipAiLock();
    }

    public static ModAiParallelClassifier.State classify(final Class<?> aiClass) {
        return GATE.classify(aiClass);
    }

    public static boolean isProbing(final Class<?> aiClass) {
        return GATE.isProbing(aiClass);
    }

    public static boolean isWrapperParallel(final Class<?> aiClass) {
        return GATE.isWrapperParallel(aiClass);
    }

    public static void demoteToSerial(final Class<?> aiClass, final Throwable cause) {
        GATE.demoteToSerial(aiClass, cause);
    }

    public static void lockShipAi() {
        GATE.lockShipAi();
    }

    public static void unlockShipAi() {
        GATE.unlockShipAi();
    }

    public static void enterModScriptGuard() {
        GATE.enterModScriptGuard();
    }

    public static void exitModScriptGuard() {
        GATE.exitModScriptGuard();
    }

    public static void enterModShipAiAdvance(final boolean allowPassThrough) {
        GATE.enterModShipAiAdvance(allowPassThrough);
    }

    public static void exitModShipAiAdvance(final boolean allowPassThrough) {
        GATE.exitModShipAiAdvance(allowPassThrough);
    }

    public static boolean isProbingOutsideVanillaAi() {
        return GATE.isProbingOutsideVanillaAi();
    }

    public static void markProbeUnsafe() {
        GATE.markProbeUnsafe();
    }

    public static void runWithProbe(final Class<?> aiClass, final AI ai, final float amount) {
        GATE.runWithProbe(aiClass, () -> ai.advance(amount));
    }

    public static int onVanillaAiEnter() {
        return GATE.onVanillaAiEnter();
    }

    public static void onVanillaAiExit(final int token) {
        GATE.onVanillaAiExit(token);
    }

}
