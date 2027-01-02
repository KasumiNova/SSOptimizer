package github.kasuminova.ssoptimizer.common.combat.ai;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModAiParallelSupportTest {

    private static final class CleanWrapperStub {}

    private static final class UnsafeWrapperStub {}

    private static final class SilentWrapperStub {}

    private static final class DelayedDelegateStub {}

    private static final class FailingWrapperStub {}

    private static final class VanillaInternalMutationStub {}

    @Test
    void classifierTransitionsFollowBehaviorProbeRules() {
        final ModAiParallelClassifier classifier = new ModAiParallelClassifier();

        assertEquals(ModAiParallelClassifier.State.PROBING, classifier.classify(CleanWrapperStub.class));
        assertEquals(ModAiParallelClassifier.State.WRAPPER_PARALLEL,
                classifier.finishProbe(CleanWrapperStub.class, true, false));
        assertEquals(ModAiParallelClassifier.State.WRAPPER_PARALLEL, classifier.classify(CleanWrapperStub.class));

        assertEquals(ModAiParallelClassifier.State.SERIAL_ONLY,
                classifier.finishProbe(UnsafeWrapperStub.class, true, true));
        assertEquals(ModAiParallelClassifier.State.SERIAL_ONLY,
                classifier.finishProbe(UnsafeWrapperStub.class, true, false));

        for (int i = 0; i < ModAiParallelClassifier.MAX_PROBES_WITHOUT_DELEGATION - 1; i++) {
            assertEquals(ModAiParallelClassifier.State.PROBING,
                    classifier.finishProbe(SilentWrapperStub.class, false, false));
        }
        assertEquals(ModAiParallelClassifier.State.SERIAL_ONLY,
                classifier.finishProbe(SilentWrapperStub.class, false, false));

        assertEquals(ModAiParallelClassifier.State.PROBING,
                classifier.finishProbe(DelayedDelegateStub.class, false, false));
        assertEquals(ModAiParallelClassifier.State.WRAPPER_PARALLEL,
                classifier.finishProbe(DelayedDelegateStub.class, true, false));

        assertEquals(ModAiParallelClassifier.State.WRAPPER_PARALLEL,
                classifier.finishProbe(FailingWrapperStub.class, true, false));
        classifier.demoteToSerial(FailingWrapperStub.class, new IllegalStateException("boom"));
        assertEquals(ModAiParallelClassifier.State.SERIAL_ONLY, classifier.classify(FailingWrapperStub.class));
    }

    @Test
    void probeRejectsOuterEngineMutationButIgnoresMutationInsideVanillaAi() {
        final ModAiParallelClassifier classifier = new ModAiParallelClassifier();
        final ModAiLockGate gate = new ModAiLockGate(classifier);

        gate.runWithProbe(UnsafeWrapperStub.class, () -> {
            assertTrue(gate.isProbingOutsideVanillaAi());
            gate.markProbeUnsafe();
            final int token = gate.onVanillaAiEnter();
            try {
                assertFalse(gate.isProbingOutsideVanillaAi());
            } finally {
                gate.onVanillaAiExit(token);
            }
            assertTrue(gate.isProbingOutsideVanillaAi());
        });
        assertFalse(gate.isProbingOutsideVanillaAi());
        assertEquals(ModAiParallelClassifier.State.SERIAL_ONLY, classifier.classify(UnsafeWrapperStub.class));

        gate.runWithProbe(VanillaInternalMutationStub.class, () -> {
            assertTrue(gate.isProbingOutsideVanillaAi());
            final int token = gate.onVanillaAiEnter();
            try {
                assertFalse(gate.isProbingOutsideVanillaAi());
                gate.markProbeUnsafe();
            } finally {
                gate.onVanillaAiExit(token);
            }
            assertTrue(gate.isProbingOutsideVanillaAi());
        });
        assertFalse(gate.isProbingOutsideVanillaAi());
        assertEquals(ModAiParallelClassifier.State.WRAPPER_PARALLEL,
                classifier.classify(VanillaInternalMutationStub.class));
    }

    @Test
    void passThroughReleasesReentrantLocksAndRestoresExactHoldCountsOnNormalAndExceptionalExit() {
        final ModAiLockGate gate = new ModAiLockGate(new ModAiParallelClassifier());

        gate.enterModShipAiAdvance(true);
        gate.enterModShipAiAdvance(true);
        try {
            assertEquals(2, gate.modScriptLock().getHoldCount());
            assertEquals(2, gate.modShipAiLock().getHoldCount());

            final int token = gate.onVanillaAiEnter();
            assertNotEquals(0, token);
            assertEquals(0, gate.modScriptLock().getHoldCount());
            assertEquals(0, gate.modShipAiLock().getHoldCount());
            gate.onVanillaAiExit(token);

            assertEquals(2, gate.modScriptLock().getHoldCount());
            assertEquals(2, gate.modShipAiLock().getHoldCount());

            final AtomicBoolean lockRestoredInCatch = new AtomicBoolean(false);
            try {
                final int exToken = gate.onVanillaAiEnter();
                try {
                    assertEquals(0, gate.modScriptLock().getHoldCount());
                    assertEquals(0, gate.modShipAiLock().getHoldCount());
                    throw new IllegalStateException("vanilla ai failure");
                } finally {
                    gate.onVanillaAiExit(exToken);
                }
            } catch (final IllegalStateException expected) {
                lockRestoredInCatch.set(
                        gate.modScriptLock().getHoldCount() == 2
                                && gate.modShipAiLock().getHoldCount() == 2);
            }
            assertTrue(lockRestoredInCatch.get());
        } finally {
            gate.exitModShipAiAdvance(true);
            gate.exitModShipAiAdvance(true);
        }
        assertEquals(0, gate.modScriptLock().getHoldCount());
        assertEquals(0, gate.modShipAiLock().getHoldCount());
    }

    @Test
    void nestedModScriptGuardPreventsPassThroughLockRelease() {
        final ModAiLockGate gate = new ModAiLockGate(new ModAiParallelClassifier());

        gate.enterModShipAiAdvance(true);
        try {
            gate.enterModScriptGuard();
            try {
                assertEquals(2, gate.modScriptLock().getHoldCount());
                assertEquals(1, gate.modShipAiLock().getHoldCount());

                final int token = gate.onVanillaAiEnter();
                assertEquals(0, token);
                assertEquals(2, gate.modScriptLock().getHoldCount());
                assertEquals(1, gate.modShipAiLock().getHoldCount());
                gate.onVanillaAiExit(token);
            } finally {
                gate.exitModScriptGuard();
            }
        } finally {
            gate.exitModShipAiAdvance(true);
        }
        assertEquals(0, gate.modScriptLock().getHoldCount());
        assertEquals(0, gate.modShipAiLock().getHoldCount());
    }

    @Test
    void concurrentPassThroughAndScriptGuardsRunInParallelWithoutDeadlock() throws Exception {
        final ModAiLockGate gate = new ModAiLockGate(new ModAiParallelClassifier());
        final int workerCount = 6;
        final ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        try {
            final CountDownLatch enteredVanilla = new CountDownLatch(2);
            final CountDownLatch allowExitVanilla = new CountDownLatch(1);
            final AtomicInteger maxConcurrentVanilla = new AtomicInteger();
            final AtomicInteger currentVanilla = new AtomicInteger();

            final List<Future<?>> parallelChecks = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                parallelChecks.add(pool.submit(() -> {
                    gate.enterModShipAiAdvance(true);
                    try {
                        final int token = gate.onVanillaAiEnter();
                        try {
                            final int active = currentVanilla.incrementAndGet();
                            maxConcurrentVanilla.accumulateAndGet(active, Math::max);
                            enteredVanilla.countDown();
                            assertTrue(allowExitVanilla.await(5, TimeUnit.SECONDS));
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        } finally {
                            currentVanilla.decrementAndGet();
                            gate.onVanillaAiExit(token);
                        }
                    } finally {
                        gate.exitModShipAiAdvance(true);
                    }
                }));
            }

            assertTrue(enteredVanilla.await(5, TimeUnit.SECONDS),
                    "两个包装器线程进入原版 AI 后必须释放锁并真正并发");
            allowExitVanilla.countDown();
            for (final Future<?> future : parallelChecks) {
                future.get(5, TimeUnit.SECONDS);
            }
            assertEquals(2, maxConcurrentVanilla.get());

            final List<Future<?>> stressFutures = new ArrayList<>();
            for (int t = 0; t < workerCount; t++) {
                final int threadId = t;
                stressFutures.add(pool.submit(() -> {
                    for (int iter = 0; iter < 150; iter++) {
                        final int mode = (iter + threadId) % 4;
                        if (mode == 0) {
                            gate.enterModShipAiAdvance(true);
                            try {
                                final int token = gate.onVanillaAiEnter();
                                try {
                                    if (iter % 7 == 0) {
                                        gate.enterModScriptGuard();
                                        try {
                                            gate.lockShipAi();
                                            try {
                                                // 验证原版内部再次获取两把锁仍遵守统一锁序。
                                            } finally {
                                                gate.unlockShipAi();
                                            }
                                        } finally {
                                            gate.exitModScriptGuard();
                                        }
                                    }
                                    if (iter % 11 == 0) {
                                        throw new IllegalStateException("simulated vanilla error");
                                    }
                                } finally {
                                    gate.onVanillaAiExit(token);
                                }
                            } catch (final IllegalStateException expected) {
                                assertTrue(gate.modScriptLock().isHeldByCurrentThread());
                                assertTrue(gate.modShipAiLock().isHeldByCurrentThread());
                            } finally {
                                gate.exitModShipAiAdvance(true);
                            }
                        } else if (mode == 1) {
                            gate.enterModScriptGuard();
                            try {
                                gate.lockShipAi();
                                try {
                                    final int token = gate.onVanillaAiEnter();
                                    assertEquals(0, token);
                                    gate.onVanillaAiExit(token);
                                } finally {
                                    gate.unlockShipAi();
                                }
                            } finally {
                                gate.exitModScriptGuard();
                            }
                        } else if (mode == 2) {
                            gate.lockShipAi();
                            try {
                                assertTrue(gate.modShipAiLock().isHeldByCurrentThread());
                            } finally {
                                gate.unlockShipAi();
                            }
                        } else {
                            gate.enterModShipAiAdvance(false);
                            try {
                                final int token = gate.onVanillaAiEnter();
                                assertEquals(0, token);
                                gate.onVanillaAiExit(token);
                            } finally {
                                gate.exitModShipAiAdvance(false);
                            }
                        }
                    }
                    assertEquals(0, gate.modScriptLock().getHoldCount());
                    assertEquals(0, gate.modShipAiLock().getHoldCount());
                }));
            }
            for (final Future<?> future : stressFutures) {
                future.get(10, TimeUnit.SECONDS);
            }
            assertFalse(gate.modScriptLock().isLocked());
            assertFalse(gate.modShipAiLock().isLocked());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void probeExceptionDoesNotPromoteAndMarksUnsafeIfObserved() {
        final ModAiParallelClassifier classifier = new ModAiParallelClassifier();
        final ModAiLockGate gate = new ModAiLockGate(classifier);

        final class ThrowAfterVanilla {}
        assertThrows(IllegalStateException.class, () -> gate.runWithProbe(ThrowAfterVanilla.class, () -> {
            final int token = gate.onVanillaAiEnter();
            try {
                // 正常进入一次原版 AI 后，外层抛出异常。
            } finally {
                gate.onVanillaAiExit(token);
            }
            throw new IllegalStateException("outer failure");
        }));
        assertFalse(gate.isProbingOutsideVanillaAi());
        assertEquals(ModAiParallelClassifier.State.PROBING, classifier.classify(ThrowAfterVanilla.class));

        final class ThrowAfterUnsafe {}
        assertThrows(IllegalStateException.class, () -> gate.runWithProbe(ThrowAfterUnsafe.class, () -> {
            gate.markProbeUnsafe();
            throw new IllegalStateException("outer unsafe failure");
        }));
        assertEquals(ModAiParallelClassifier.State.SERIAL_ONLY, classifier.classify(ThrowAfterUnsafe.class));
    }

}
