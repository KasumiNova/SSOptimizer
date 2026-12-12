package github.kasuminova.ssoptimizer.common.loading.spec;

import org.codehaus.janino.JavaSourceClassLoader;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeferredScriptLoadCoordinatorTest {
    @Test
    void loadsPriorityScriptsImmediatelyAndDefersRegularScriptsDeduplicated() {
        final long generation = DeferredScriptLoadCoordinator.beginLoadingSession();
        final FakeBridge bridge = new FakeBridge();
        bridge.modPlugins.add("mod.EntryPlugin");
        bridge.batches.add(List.of("mod.EntryPlugin"));
        bridge.batches.add(List.of(
                "hullmod.Alpha",
                "plugin.LateMarkedPlugin",
                "hullmod.Beta",
                "hullmod.Alpha",
                "weapon.Gamma"
        ));
        bridge.pluginsToRevealOnWait.add("plugin.LateMarkedPlugin");
        bridge.pluginsToRevealOnWait.add("mod.EntryPlugin");

        final AtomicReference<List<String>> dispatched = new AtomicReference<>();
        DeferredScriptLoadCoordinator.runPriorityLoading(
                generation,
                bridge,
                (gen, deferred, parent) -> dispatched.set(List.copyOf(deferred))
        );

        assertNull(bridge.recordedException);
        assertTrue(bridge.scriptsLoaded);
        assertEquals(List.of("mod.EntryPlugin", "plugin.LateMarkedPlugin"), bridge.loadedPriority);
        assertEquals(Set.of("mod.EntryPlugin", "plugin.LateMarkedPlugin"), bridge.registeredRepository);
        assertEquals(List.of("hullmod.Alpha", "hullmod.Beta", "weapon.Gamma"), dispatched.get());
    }

    @Test
    void recordsUnsupportedVersionErrorWithoutDispatchingWarmup() {
        final long generation = DeferredScriptLoadCoordinator.beginLoadingSession();
        final FakeBridge bridge = new FakeBridge();
        bridge.modPlugins.add("mod.BrokenPlugin");
        bridge.batches.add(List.of("mod.BrokenPlugin", "hullmod.Unused"));
        bridge.failOnClass = "mod.BrokenPlugin";
        bridge.failure = new UnsupportedClassVersionError("major 69");

        final AtomicBoolean dispatched = new AtomicBoolean();
        DeferredScriptLoadCoordinator.runPriorityLoading(
                generation,
                bridge,
                (gen, deferred, parent) -> dispatched.set(true)
        );

        assertFalse(dispatched.get());
        assertFalse(bridge.scriptsLoaded);
        assertNotNull(bridge.recordedException);
        assertTrue(bridge.recordedException.getMessage().contains("mod.BrokenPlugin"));
        assertTrue(bridge.recordedException.getMessage().contains("Java 7"));
    }

    @Test
    void backgroundWarmupHandlesNonJarSkipsFailuresAndGenerationCancellation() {
        final long generation = DeferredScriptLoadCoordinator.beginLoadingSession();
        final List<String> visited = new ArrayList<>();
        final DeferredScriptLoadCoordinator.WarmupSummary summary = DeferredScriptLoadCoordinator.runBackgroundWarmup(
                generation,
                List.of("jar.First", "source.OnlyJava", "broken.Linkage", "jar.AfterCancel"),
                DeferredScriptLoadCoordinatorTest.class.getClassLoader(),
                (className, parent) -> {
                    visited.add(className);
                    if ("source.OnlyJava".equals(className)) {
                        throw new ClassNotFoundException(className);
                    }
                    if ("broken.Linkage".equals(className)) {
                        DeferredScriptLoadCoordinator.beginLoadingSession();
                        throw new LinkageError("missing optional dep");
                    }
                }
        );

        assertEquals(List.of("jar.First", "source.OnlyJava", "broken.Linkage"), visited);
        assertEquals(4, summary.total());
        assertEquals(1, summary.loaded());
        assertEquals(1, summary.skippedNonJar());
        assertEquals(1, summary.failed());
        assertTrue(summary.cancelled());
    }

    private static final class FakeBridge implements DeferredScriptLoadCoordinator.ScriptStoreBridge {
        final Deque<List<String>> batches = new ArrayDeque<>();
        final Set<String> modPlugins = new LinkedHashSet<>();
        final Set<String> pluginClassNames = new LinkedHashSet<>();
        final Set<String> pluginsToRevealOnWait = new LinkedHashSet<>();
        final List<String> loadedPriority = new ArrayList<>();
        final Set<String> registeredRepository = new LinkedHashSet<>();
        boolean waiting;
        boolean scriptsLoaded;
        Exception recordedException;
        String failOnClass;
        Throwable failure;

        @Override
        public JavaSourceClassLoader initializeSourceClassLoader() {
            return new JavaSourceClassLoader(DeferredScriptLoadCoordinatorTest.class.getClassLoader());
        }

        @Override
        public List<String> drainScriptNames() {
            final List<String> next = batches.pollFirst();
            if (next != null) {
                return next;
            }
            if (!waiting) {
                pluginClassNames.addAll(pluginsToRevealOnWait);
                waiting = true;
            }
            return List.of();
        }

        @Override
        public Set<String> snapshotPluginClassNames() {
            return new LinkedHashSet<>(pluginClassNames);
        }

        @Override
        public Set<String> snapshotEnabledModPluginClassNames() {
            return new LinkedHashSet<>(modPlugins);
        }

        @Override
        public void loadAndRegisterPriorityScript(final String className,
                                                  final boolean addToRepository) throws Throwable {
            if (className.equals(failOnClass) && failure != null) {
                throw failure;
            }
            loadedPriority.add(className);
            if (addToRepository) {
                registeredRepository.add(className);
            }
        }

        @Override
        public void registerInObjectRepository(final String className) {
            registeredRepository.add(className);
        }

        @Override
        public void markScriptsLoaded(final boolean loaded) {
            scriptsLoaded = loaded;
        }

        @Override
        public boolean isWaitingForScripts() {
            return waiting;
        }

        @Override
        public void recordLoadException(final Exception exception) {
            recordedException = exception;
        }
    }
}
