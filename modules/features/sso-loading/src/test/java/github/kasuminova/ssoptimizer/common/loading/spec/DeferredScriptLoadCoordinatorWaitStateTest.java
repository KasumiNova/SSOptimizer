package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeferredScriptLoadCoordinatorWaitStateTest {
    @AfterEach
    void tearDown() {
        DeferredScriptLoadCoordinator.beginLoadingSession();
        DeferredScriptLoadCoordinator.abortLoadingSession();
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void deduplicatesTimeoutWithinSameSessionAndResetsAcrossSessions() {
        DeferredScriptLoadCoordinator.beginLoadingSession();

        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult first =
                DeferredScriptLoadCoordinator.awaitSourceLoaderReady(
                        1L,
                        () -> false,
                        () -> false,
                        () -> false
                );
        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult.TimedOut firstTimeout =
                assertInstanceOf(DeferredScriptLoadCoordinator.SourceLoaderWaitResult.TimedOut.class, first);
        assertTrue(firstTimeout.firstTimeoutInSession());

        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult second =
                DeferredScriptLoadCoordinator.awaitSourceLoaderReady(
                        TimeUnit.SECONDS.toNanos(30L),
                        () -> false,
                        () -> false,
                        () -> false
                );
        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult.TimedOut secondTimeout =
                assertInstanceOf(DeferredScriptLoadCoordinator.SourceLoaderWaitResult.TimedOut.class, second);
        assertFalse(secondTimeout.firstTimeoutInSession());

        DeferredScriptLoadCoordinator.beginLoadingSession();
        final DeferredScriptLoadCoordinator.SourceLoaderWaitResult nextSession =
                DeferredScriptLoadCoordinator.awaitSourceLoaderReady(
                        1L,
                        () -> false,
                        () -> false,
                        () -> false
                );
        assertEquals(new DeferredScriptLoadCoordinator.SourceLoaderWaitResult.TimedOut(true), nextSession);
    }
}
