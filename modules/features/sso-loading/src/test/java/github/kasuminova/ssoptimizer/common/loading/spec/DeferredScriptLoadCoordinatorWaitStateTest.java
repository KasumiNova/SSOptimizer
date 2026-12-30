package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void doesNotPromoteOrdinaryScriptsInFirstBatchToPriorityLoading() {
        final long generation = DeferredScriptLoadCoordinator.beginLoadingSession();
        final Deque<List<String>> batches = new ArrayDeque<>();
        batches.add(List.of(
                "example.ModEntryPlugin",
                "example.SpecialItemScript",
                "example.GlobalPluginScript"
        ));
        final Set<String> pluginClasses = new LinkedHashSet<>(List.of("example.GlobalPluginScript"));
        final Set<String> modPluginClasses = new LinkedHashSet<>(List.of("example.ModEntryPlugin"));
        final List<String> priorityLoaded = new ArrayList<>();
        final List<String> repositoryAdded = new ArrayList<>();
        final List<String> warmupReceived = new ArrayList<>();
        final AtomicBoolean markedLoaded = new AtomicBoolean(false);
        final AtomicReference<Exception> recordedError = new AtomicReference<>();
        final ClassLoader parentLoader = DeferredScriptLoadCoordinatorWaitStateTest.class.getClassLoader();
        final ClassLoader sourceLoader = new ClassLoader(parentLoader) {
        };

        final DeferredScriptLoadCoordinator.ScriptStoreBridge bridge = DeferredScriptLoadCoordinator.ScriptStoreBridge.of(
                () -> sourceLoader,
                () -> {
                    final List<String> next = batches.pollFirst();
                    return next != null ? next : List.of();
                },
                () -> pluginClasses,
                () -> modPluginClasses,
                (className, addToRepository) -> {
                    priorityLoaded.add(className);
                    if (addToRepository) {
                        repositoryAdded.add(className);
                    }
                },
                repositoryAdded::add,
                markedLoaded::set,
                batches::isEmpty,
                recordedError::set
        );

        DeferredScriptLoadCoordinator.runPriorityLoading(
                generation,
                bridge,
                (gen, deferredScripts, loader) -> warmupReceived.addAll(deferredScripts)
        );

        assertNull(recordedError.get());
        assertTrue(markedLoaded.get());
        assertEquals(List.of("example.ModEntryPlugin", "example.GlobalPluginScript"), priorityLoaded);
        assertEquals(List.of("example.GlobalPluginScript"), repositoryAdded);
        assertEquals(List.of("example.SpecialItemScript"), warmupReceived);
    }
}
