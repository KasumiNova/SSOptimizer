package github.kasuminova.ssoptimizer.common.loading.spec;

import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

public final class DeferredScriptLoadCoordinator {
    private static final Logger LOGGER = Logger.getLogger(DeferredScriptLoadCoordinator.class);

    private static final long IDLE_POLL_MILLIS = 50L;
    private static final long INITIAL_SOURCE_LOADER_POLL_MILLIS = 5L;
    private static final long FAST_POLL_WINDOW_NANOS = 100_000_000L;
    private static final int WARMUP_YIELD_STRIDE = 4;

    private static final Object WAIT_LOCK = new Object();
    private static final AtomicLong ACTIVE_GENERATION = new AtomicLong();
    private static volatile boolean pluginRegistryReady;
    private static volatile boolean sessionAborted;
    private static volatile SourceLoaderStatus sourceLoaderStatus = SourceLoaderStatus.PENDING;
    private static volatile RuntimeException sessionFailure;
    private static volatile long sourceLoaderTimedOutGeneration = -1L;

    private enum SourceLoaderStatus {
        PENDING,
        READY,
        FAILED
    }

    public sealed interface SourceLoaderWaitResult
            permits SourceLoaderWaitResult.Ready,
                    SourceLoaderWaitResult.Failed,
                    SourceLoaderWaitResult.FinishedWithoutLoader,
                    SourceLoaderWaitResult.Aborted,
                    SourceLoaderWaitResult.TimedOut {
        record Ready() implements SourceLoaderWaitResult {
        }

        record Failed(RuntimeException failure) implements SourceLoaderWaitResult {
        }

        record FinishedWithoutLoader() implements SourceLoaderWaitResult {
        }

        record Aborted() implements SourceLoaderWaitResult {
        }

        record TimedOut(boolean firstTimeoutInSession) implements SourceLoaderWaitResult {
        }
    }

    private DeferredScriptLoadCoordinator() {
    }

    public static long beginLoadingSession() {
        final long generation = ACTIVE_GENERATION.incrementAndGet();
        synchronized (WAIT_LOCK) {
            pluginRegistryReady = false;
            sessionAborted = false;
            sourceLoaderStatus = SourceLoaderStatus.PENDING;
            sessionFailure = null;
            sourceLoaderTimedOutGeneration = -1L;
            WAIT_LOCK.notifyAll();
        }
        return generation;
    }

    public static void markPluginRegistryReady() {
        synchronized (WAIT_LOCK) {
            pluginRegistryReady = true;
            WAIT_LOCK.notifyAll();
        }
    }

    public static void notifyWaitingForScripts() {
        synchronized (WAIT_LOCK) {
            WAIT_LOCK.notifyAll();
        }
    }

    public static void abortLoadingSession() {
        synchronized (WAIT_LOCK) {
            sessionAborted = true;
            WAIT_LOCK.notifyAll();
        }
    }

    public static RuntimeException currentSessionFailure() {
        return sessionFailure;
    }

    public static SourceLoaderWaitResult awaitSourceLoaderReady(final long timeoutNanos,
                                                                final BooleanSupplier loaderReadyCheck,
                                                                final BooleanSupplier loadingFinishedCheck,
                                                                final BooleanSupplier abortCheck) {
        final long generation = ACTIVE_GENERATION.get();
        if (generation != 0L) {
            final RuntimeException existingFailure = sessionFailure;
            if (existingFailure != null && ACTIVE_GENERATION.get() == generation) {
                return new SourceLoaderWaitResult.Failed(existingFailure);
            }
        }
        if (loaderReadyCheck.getAsBoolean()) {
            return new SourceLoaderWaitResult.Ready();
        }
        if (abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            return new SourceLoaderWaitResult.Aborted();
        }

        final long startNanos = System.nanoTime();
        final long deadline = startNanos + Math.max(0L, timeoutNanos);

        synchronized (WAIT_LOCK) {
            while (true) {
                if (abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                    return new SourceLoaderWaitResult.Aborted();
                }
                if (generation != 0L) {
                    if (ACTIVE_GENERATION.get() != generation || sessionAborted) {
                        return new SourceLoaderWaitResult.Aborted();
                    }
                    final RuntimeException failure = sessionFailure;
                    if (failure != null) {
                        return new SourceLoaderWaitResult.Failed(failure);
                    }
                }
                if (loaderReadyCheck.getAsBoolean()) {
                    return new SourceLoaderWaitResult.Ready();
                }
                if (generation != 0L && sourceLoaderStatus == SourceLoaderStatus.FAILED) {
                    return new SourceLoaderWaitResult.FinishedWithoutLoader();
                }
                if (loadingFinishedCheck.getAsBoolean()) {
                    return new SourceLoaderWaitResult.FinishedWithoutLoader();
                }
                if (sourceLoaderTimedOutGeneration == generation) {
                    return new SourceLoaderWaitResult.TimedOut(false);
                }

                final long now = System.nanoTime();
                final long remainingNanos = deadline - now;
                if (remainingNanos <= 0L) {
                    final boolean firstTimeout = sourceLoaderTimedOutGeneration != generation;
                    sourceLoaderTimedOutGeneration = generation;
                    return new SourceLoaderWaitResult.TimedOut(firstTimeout);
                }

                final long pollCapMillis = (now - startNanos) < FAST_POLL_WINDOW_NANOS
                        ? INITIAL_SOURCE_LOADER_POLL_MILLIS
                        : IDLE_POLL_MILLIS;
                final long remainingMillis = Math.max(1L, (remainingNanos + 999_999L) / 1_000_000L);
                final long waitMillis = Math.min(pollCapMillis, remainingMillis);
                try {
                    WAIT_LOCK.wait(waitMillis);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new SourceLoaderWaitResult.Aborted();
                }
            }
        }
    }

    public static void runPriorityLoading(final long generation,
                                          final ScriptStoreBridge bridge,
                                          final WarmupDispatcher warmupDispatcher) {
        final long startNanos = System.nanoTime();
        final SsoJfrEvents.SsoLoadStageEvent loadStage = GameFrameTelemetry.beginLoadStage("SCRIPT_LOAD", "deferred");
        int priorityCount = 0;
        String currentScript = null;
        try {
            final ClassLoader sourceLoader = bridge.initializeSourceClassLoader();
            markSourceLoaderInitialized(generation, sourceLoader);
            final Set<String> priorityTargets = new LinkedHashSet<>();
            addNonBlank(priorityTargets, bridge.snapshotEnabledModPluginClassNames());

            final Set<String> loadedPriority = new HashSet<>();
            final Set<String> registeredInRepository = new HashSet<>();
            final Set<String> deferredScripts = new LinkedHashSet<>();

            boolean initialBatchConsumed = false;
            boolean pluginsSynced = false;

            while (true) {
                if (isSessionCancelled(generation)) {
                    LOGGER.debug("[SSOptimizer] 启动期脚本加载会话已中止，提前退出等待");
                    return;
                }
                final boolean waiting = bridge.isWaitingForScripts();
                final boolean canReadPluginSet = waiting || pluginRegistryReady;

                Set<String> pluginClassNames = Set.of();
                if (canReadPluginSet) {
                    pluginClassNames = snapshotNonBlank(bridge.snapshotPluginClassNames());
                    if (!pluginsSynced) {
                        priorityTargets.addAll(pluginClassNames);
                        addNonBlank(priorityTargets, bridge.snapshotEnabledModPluginClassNames());
                        pluginsSynced = true;
                    }
                }

                final List<String> batch = bridge.drainScriptNames();
                if (!initialBatchConsumed) {
                    // startLoadingThread 之前由 ResourceLoaderState 注册的均为模组入口类。
                    addNonBlank(priorityTargets, batch);
                    initialBatchConsumed = true;
                }

                for (final String className : batch) {
                    if (isSessionCancelled(generation)) {
                        return;
                    }
                    if (isBlank(className)) {
                        continue;
                    }
                    if (loadedPriority.contains(className)) {
                        continue;
                    }
                    final boolean isPlugin = canReadPluginSet && pluginClassNames.contains(className);
                    if (isPlugin || priorityTargets.contains(className)) {
                        currentScript = className;
                        deferredScripts.remove(className);
                        bridge.loadAndRegisterPriorityScript(className, isPlugin);
                        loadedPriority.add(className);
                        if (isPlugin) {
                            registeredInRepository.add(className);
                        }
                    } else {
                        deferredScripts.add(className);
                    }
                }

                if (canReadPluginSet) {
                    // 补偿 registerScriptClass 先于 scriptClassNames.add 执行导致的先期归类延迟。
                    for (final String pluginClass : pluginClassNames) {
                        if (isSessionCancelled(generation)) {
                            return;
                        }
                        if (loadedPriority.contains(pluginClass)) {
                            if (registeredInRepository.add(pluginClass)) {
                                currentScript = pluginClass;
                                bridge.registerInObjectRepository(pluginClass);
                            }
                            continue;
                        }
                        currentScript = pluginClass;
                        deferredScripts.remove(pluginClass);
                        bridge.loadAndRegisterPriorityScript(pluginClass, true);
                        loadedPriority.add(pluginClass);
                        registeredInRepository.add(pluginClass);
                    }
                    for (final String modPluginClass : priorityTargets) {
                        if (isSessionCancelled(generation)) {
                            return;
                        }
                        if (loadedPriority.contains(modPluginClass)) {
                            continue;
                        }
                        currentScript = modPluginClass;
                        deferredScripts.remove(modPluginClass);
                        final boolean isPlugin = pluginClassNames.contains(modPluginClass);
                        bridge.loadAndRegisterPriorityScript(modPluginClass, isPlugin);
                        loadedPriority.add(modPluginClass);
                        if (isPlugin) {
                            registeredInRepository.add(modPluginClass);
                        }
                    }
                }

                if (waiting && batch.isEmpty()) {
                    final List<String> trailing = bridge.drainScriptNames();
                    if (trailing.isEmpty()) {
                        final Set<String> finalPlugins = snapshotNonBlank(bridge.snapshotPluginClassNames());
                        final Set<String> finalModPlugins = snapshotNonBlank(bridge.snapshotEnabledModPluginClassNames());
                        for (final String pluginClass : finalPlugins) {
                            if (loadedPriority.contains(pluginClass)) {
                                if (registeredInRepository.add(pluginClass)) {
                                    currentScript = pluginClass;
                                    bridge.registerInObjectRepository(pluginClass);
                                }
                                continue;
                            }
                            currentScript = pluginClass;
                            deferredScripts.remove(pluginClass);
                            bridge.loadAndRegisterPriorityScript(pluginClass, true);
                            loadedPriority.add(pluginClass);
                            registeredInRepository.add(pluginClass);
                        }
                        for (final String modPluginClass : finalModPlugins) {
                            if (loadedPriority.contains(modPluginClass)) {
                                continue;
                            }
                            currentScript = modPluginClass;
                            deferredScripts.remove(modPluginClass);
                            final boolean isPlugin = finalPlugins.contains(modPluginClass);
                            bridge.loadAndRegisterPriorityScript(modPluginClass, isPlugin);
                            loadedPriority.add(modPluginClass);
                            if (isPlugin) {
                                registeredInRepository.add(modPluginClass);
                            }
                        }
                        bridge.markScriptsLoaded(true);
                        synchronized (WAIT_LOCK) {
                            WAIT_LOCK.notifyAll();
                        }
                        break;
                    }
                    for (final String className : trailing) {
                        if (!isBlank(className) && !loadedPriority.contains(className)) {
                            deferredScripts.add(className);
                        }
                    }
                    continue;
                }

                if (batch.isEmpty()) {
                    awaitSignal(generation, bridge, pluginsSynced);
                }
            }

            final List<String> warmupQueue = new ArrayList<>(deferredScripts);
            priorityCount = loadedPriority.size();
            final long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            LOGGER.debug("[SSOptimizer] 启动期必选脚本加载完成: priority=" + loadedPriority.size()
                    + " repository=" + registeredInRepository.size()
                    + " deferred=" + warmupQueue.size()
                    + " elapsedMs=" + elapsedMs);

            if (!warmupQueue.isEmpty() && ACTIVE_GENERATION.get() == generation && !sessionAborted) {
                final ClassLoader parentLoader = sourceLoader != null ? sourceLoader.getParent() : null;
                if (parentLoader != null) {
                    warmupDispatcher.dispatch(generation, warmupQueue, parentLoader);
                } else {
                    LOGGER.debug("[SSOptimizer] 跳过后台脚本预热：sourceClassLoader 父加载器为空");
                }
            }
        } catch (final Throwable t) {
            final String suffix = (t instanceof UnsupportedClassVersionError)
                    ? "\n\nCompiled for the wrong version of Java, change the compile target to Java 7"
                    : "";
            final String stage = currentScript != null ? currentScript : "ScriptStore.initializeSourceClassLoader";
            final RuntimeException wrapped = new RuntimeException("Error loading [" + currentScript + "]" + suffix, t);
            LOGGER.error("[SSOptimizer] 启动期脚本加载失败 (stage=" + stage + ")", t);
            bridge.recordLoadException(wrapped);
            markSessionFailed(generation, wrapped);
        } finally {
            GameFrameTelemetry.endLoadStage(loadStage, priorityCount);
        }
    }

    private static void markSourceLoaderInitialized(final long generation,
                                                    final ClassLoader sourceLoader) {
        synchronized (WAIT_LOCK) {
            if (ACTIVE_GENERATION.get() != generation) {
                return;
            }
            if (sourceLoader != null) {
                sourceLoaderStatus = SourceLoaderStatus.READY;
            } else {
                LOGGER.error("[SSOptimizer] ScriptStore.createSourceClassLoader 未生成有效的 sourceClassLoader");
                sourceLoaderStatus = SourceLoaderStatus.FAILED;
            }
            WAIT_LOCK.notifyAll();
        }
    }

    private static void markSessionFailed(final long generation, final RuntimeException failure) {
        synchronized (WAIT_LOCK) {
            if (ACTIVE_GENERATION.get() != generation) {
                return;
            }
            if (sessionFailure == null) {
                sessionFailure = failure;
            }
            if (sourceLoaderStatus == SourceLoaderStatus.PENDING) {
                sourceLoaderStatus = SourceLoaderStatus.FAILED;
            }
            WAIT_LOCK.notifyAll();
        }
    }

    private static boolean isSessionCancelled(final long generation) {
        return sessionAborted
                || ACTIVE_GENERATION.get() != generation
                || Thread.currentThread().isInterrupted();
    }

    public static void dispatchBackgroundWarmup(final long generation,
                                                final List<String> deferredScripts,
                                                final ClassLoader parentLoader) {
        final Thread thread = new Thread(
                () -> runBackgroundWarmup(generation, deferredScripts, parentLoader, DeferredScriptLoadCoordinator::preloadClass),
                "SSOptimizer-ScriptWarmup-" + generation
        );
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    static WarmupSummary runBackgroundWarmup(final long generation,
                                             final List<String> deferredScripts,
                                             final ClassLoader parentLoader,
                                             final ClassPreloader preloader) {
        final long startNanos = System.nanoTime();
        int loaded = 0;
        int skippedNonJar = 0;
        int failed = 0;
        int processed = 0;

        for (final String className : deferredScripts) {
            if (ACTIVE_GENERATION.get() != generation || sessionAborted || Thread.currentThread().isInterrupted()) {
                break;
            }
            try {
                preloader.preload(className, parentLoader);
                loaded++;
            } catch (final ClassNotFoundException ignored) {
                // 散装 .java 源码脚本不在 JAR 中，留给首次按需调用经 Janino 缓存编译。
                skippedNonJar++;
            } catch (final Throwable t) {
                failed++;
                if (LOGGER.isDebugEnabled()) {
                    LOGGER.debug("[SSOptimizer] 后台预热脚本失败（保留按需加载报错路径）: " + className, t);
                }
            }
            processed++;
            if ((processed & (WARMUP_YIELD_STRIDE - 1)) == 0) {
                Thread.yield();
            }
        }

        final long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        final WarmupSummary summary = new WarmupSummary(
                deferredScripts.size(),
                loaded,
                skippedNonJar,
                failed,
                ACTIVE_GENERATION.get() != generation || sessionAborted,
                elapsedMs
        );
        LOGGER.debug("[SSOptimizer] 后台脚本预热结束: total=" + summary.total()
                + " loaded=" + summary.loaded()
                + " skippedNonJar=" + summary.skippedNonJar()
                + " failed=" + summary.failed()
                + " cancelled=" + summary.cancelled()
                + " elapsedMs=" + summary.elapsedMs());
        return summary;
    }

    private static void preloadClass(final String className, final ClassLoader parentLoader) throws ClassNotFoundException {
        Class.forName(className, false, parentLoader);
    }

    private static void awaitSignal(final long generation,
                                    final ScriptStoreBridge bridge,
                                    final boolean pluginsSynced) {
        synchronized (WAIT_LOCK) {
            if (isSessionCancelled(generation)
                    || bridge.isWaitingForScripts()
                    || (!pluginsSynced && pluginRegistryReady)) {
                return;
            }
            try {
                WAIT_LOCK.wait(IDLE_POLL_MILLIS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void addNonBlank(final Set<String> target, final Collection<String> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (final String item : items) {
            if (!isBlank(item)) {
                target.add(item);
            }
        }
    }

    private static Set<String> snapshotNonBlank(final Collection<String> items) {
        if (items == null || items.isEmpty()) {
            return Set.of();
        }
        final Set<String> copy = new LinkedHashSet<>(items.size());
        addNonBlank(copy, items);
        return copy;
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }

    public interface ScriptStoreBridge {
        ClassLoader initializeSourceClassLoader();

        List<String> drainScriptNames();

        Set<String> snapshotPluginClassNames();

        Set<String> snapshotEnabledModPluginClassNames();

        void loadAndRegisterPriorityScript(String className, boolean addToRepository) throws Throwable;

        void registerInObjectRepository(String className) throws Throwable;

        void markScriptsLoaded(boolean loaded);

        boolean isWaitingForScripts();

        void recordLoadException(Exception exception);

        static ScriptStoreBridge of(final java.util.function.Supplier<? extends ClassLoader> initializer,
                                    final java.util.function.Supplier<List<String>> drainer,
                                    final java.util.function.Supplier<Set<String>> pluginSnapshotter,
                                    final java.util.function.Supplier<Set<String>> modPluginSnapshotter,
                                    final PriorityScriptLoader priorityLoader,
                                    final ThrowingConsumer<String> repositoryRegistrar,
                                    final java.util.function.Consumer<Boolean> loadedMarker,
                                    final java.util.function.BooleanSupplier waitingSupplier,
                                    final java.util.function.Consumer<Exception> exceptionRecorder) {
            return new ScriptStoreBridge() {
                @Override
                public ClassLoader initializeSourceClassLoader() {
                    return initializer.get();
                }

                @Override
                public List<String> drainScriptNames() {
                    return drainer.get();
                }

                @Override
                public Set<String> snapshotPluginClassNames() {
                    return pluginSnapshotter.get();
                }

                @Override
                public Set<String> snapshotEnabledModPluginClassNames() {
                    return modPluginSnapshotter.get();
                }

                @Override
                public void loadAndRegisterPriorityScript(final String className,
                                                          final boolean addToRepository) throws Throwable {
                    priorityLoader.load(className, addToRepository);
                }

                @Override
                public void registerInObjectRepository(final String className) throws Throwable {
                    repositoryRegistrar.accept(className);
                }

                @Override
                public void markScriptsLoaded(final boolean loaded) {
                    loadedMarker.accept(loaded);
                }

                @Override
                public boolean isWaitingForScripts() {
                    return waitingSupplier.getAsBoolean();
                }

                @Override
                public void recordLoadException(final Exception exception) {
                    exceptionRecorder.accept(exception);
                }
            };
        }
    }

    @FunctionalInterface
    public interface PriorityScriptLoader {
        void load(String className, boolean addToRepository) throws Throwable;
    }

    @FunctionalInterface
    public interface ThrowingConsumer<T> {
        void accept(T value) throws Throwable;
    }

    @FunctionalInterface
    public interface WarmupDispatcher {
        void dispatch(long generation, List<String> deferredScripts, ClassLoader parentLoader);
    }

    @FunctionalInterface
    interface ClassPreloader {
        void preload(String className, ClassLoader parentLoader) throws Throwable;
    }

    record WarmupSummary(int total,
                         int loaded,
                         int skippedNonJar,
                         int failed,
                         boolean cancelled,
                         long elapsedMs) {
    }
}
