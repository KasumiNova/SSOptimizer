package github.kasuminova.ssoptimizer.common.render.atlas;

import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedPageData;
import github.kasuminova.ssoptimizer.util.concurrent.VtWorkers;
import github.kasuminova.ssoptimizer.util.digest.Digests;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;

final class AtlasPrepareSession {

    enum State {
        IDLE,
        PREPARING,
        READY,
        CONSUMED,
        FAILED,
        CANCELLED
    }

    @FunctionalInterface
    interface PathImageLoader {
        RawRgbaImage load(String path);
    }

    static final class PreparedAtlas {
        private final int pageSize;
        private final int padding;
        private final int precomposeWindow;
        private final AtlasPacker.Result packed;
        private final int decodedCount;
        private final Set<String> preparedPaths;
        private final Set<String> excludedPaths;
        private final long prepareElapsedNanos;
        private final Object lock = new Object();
        private final String[] pageHashes;
        private final CompressedPageData[] cachedCompressedPages;
        private final Map<String, RawRgbaImage>[] pendingPageImages;
        private final Future<ByteBuffer>[] pageFutures;
        private final boolean[] consumedPages;
        private boolean cancelled;

        PreparedAtlas(final int pageSize,
                      final int padding,
                      final int precomposeWindow,
                      final AtlasPacker.Result packed,
                      final int decodedCount,
                      final Set<String> preparedPaths,
                      final Set<String> excludedPaths,
                      final long prepareElapsedNanos,
                      final String[] pageHashes,
                      final CompressedPageData[] cachedCompressedPages,
                      final Map<String, RawRgbaImage>[] pendingPageImages,
                      final Future<ByteBuffer>[] pageFutures) {
            this.pageSize = pageSize;
            this.padding = padding;
            this.precomposeWindow = precomposeWindow;
            this.packed = packed;
            this.decodedCount = decodedCount;
            this.preparedPaths = preparedPaths;
            this.excludedPaths = excludedPaths;
            this.prepareElapsedNanos = prepareElapsedNanos;
            this.pageHashes = pageHashes;
            this.cachedCompressedPages = cachedCompressedPages;
            this.pendingPageImages = pendingPageImages;
            this.pageFutures = pageFutures;
            this.consumedPages = new boolean[packed.pages().size()];
        }

        String pageHash(final int pageIndex) {
            return pageHashes[pageIndex];
        }

        CompressedPageData takeCachedCompressedPage(final int pageIndex) {
            final int pageCount = packed.pages().size();
            if (pageIndex < 0 || pageIndex >= pageCount) {
                throw new IndexOutOfBoundsException("pageIndex=" + pageIndex + ", pageCount=" + pageCount);
            }
            synchronized (lock) {
                if (cancelled) {
                    throw new CancellationException("[SSOptimizer] Atlas prepared pages were cancelled");
                }
                final CompressedPageData cached = cachedCompressedPages[pageIndex];
                if (cached == null) {
                    return null;
                }
                if (consumedPages[pageIndex]) {
                    throw new IllegalStateException("[SSOptimizer] Atlas page already consumed: " + pageIndex);
                }
                consumedPages[pageIndex] = true;
                cachedCompressedPages[pageIndex] = null;
                scheduleNextUncachedPageLocked(pageIndex);
                return cached;
            }
        }

        int pageSize() {
            return pageSize;
        }

        AtlasPacker.Result packed() {
            return packed;
        }

        int decodedCount() {
            return decodedCount;
        }

        Set<String> preparedPaths() {
            return preparedPaths;
        }

        Set<String> excludedPaths() {
            return excludedPaths;
        }

        long prepareElapsedNanos() {
            return prepareElapsedNanos;
        }

        ByteBuffer takePagePixels(final int pageIndex) {
            final int pageCount = packed.pages().size();
            if (pageIndex < 0 || pageIndex >= pageCount) {
                throw new IndexOutOfBoundsException("pageIndex=" + pageIndex + ", pageCount=" + pageCount);
            }
            final Future<ByteBuffer> currentFuture;
            synchronized (lock) {
                if (cancelled) {
                    throw new CancellationException("[SSOptimizer] Atlas prepared pages were cancelled");
                }
                if (consumedPages[pageIndex]) {
                    throw new IllegalStateException("[SSOptimizer] Atlas page already consumed: " + pageIndex);
                }
                consumedPages[pageIndex] = true;
                if (pageFutures[pageIndex] == null) {
                    submitPageLocked(pageIndex);
                }
                currentFuture = pageFutures[pageIndex];
                pageFutures[pageIndex] = null;
                scheduleNextUncachedPageLocked(pageIndex);
            }
            return awaitPage(currentFuture);
        }

        private void scheduleNextUncachedPageLocked(final int currentPageIndex) {
            final int pageCount = packed.pages().size();
            int scheduledAhead = 0;
            for (int candidate = currentPageIndex + 1; candidate < pageCount && scheduledAhead < precomposeWindow; candidate++) {
                if (consumedPages[candidate] || cachedCompressedPages[candidate] != null) {
                    continue;
                }
                if (pageFutures[candidate] == null && pendingPageImages[candidate] != null) {
                    submitPageLocked(candidate);
                }
                scheduledAhead++;
            }
        }

        void cancelRemaining() {
            synchronized (lock) {
                cancelled = true;
                for (int i = 0; i < pageFutures.length; i++) {
                    final Future<ByteBuffer> future = pageFutures[i];
                    if (future != null) {
                        future.cancel(true);
                        pageFutures[i] = null;
                    }
                    pendingPageImages[i] = null;
                    cachedCompressedPages[i] = null;
                }
            }
        }

        private void submitPageLocked(final int index) {
            final AtlasPacker.Page page = packed.pages().get(index);
            final Map<String, RawRgbaImage> pageImages = pendingPageImages[index];
            pendingPageImages[index] = null;
            pageFutures[index] = VtWorkers.submit(() -> AtlasPagePixels.compose(page, pageImages, pageSize, padding));
        }

        private static ByteBuffer awaitPage(final Future<ByteBuffer> future) {
            try {
                return future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("[SSOptimizer] Atlas page composition interrupted", e);
            } catch (ExecutionException e) {
                final Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException("[SSOptimizer] Atlas page composition failed", cause);
            }
        }
    }

    private final Map<String, String> pathAffinity;
    private final Set<String> excludedPaths;
    private final int pageSize;
    private final int padding;
    private final int cellAlignment;
    private final int decodeConcurrency;
    private final int precomposeWindow;
    private final PathImageLoader loader;
    private final Function<String, String> sourceHashProvider;
    private final BiFunction<String, Integer, CompressedPageData> cachedPageLoader;
    private final AtomicReference<State> state = new AtomicReference<>(State.IDLE);
    private final CompletableFuture<PreparedAtlas> preparation = new CompletableFuture<>();
    private final Object lifecycleLock = new Object();
    private Future<?> runnerFuture;
    private PreparedAtlas preparedAtlas;

    AtlasPrepareSession(final Map<String, String> pathAffinity,
                        final Set<String> excludedPaths,
                        final int pageSize,
                        final int padding,
                        final int decodeConcurrency,
                        final int precomposeWindow,
                        final PathImageLoader loader) {
        this(pathAffinity, excludedPaths, pageSize, padding, 1, decodeConcurrency, precomposeWindow,
                loader, null, null);
    }

    AtlasPrepareSession(final Map<String, String> pathAffinity,
                        final Set<String> excludedPaths,
                        final int pageSize,
                        final int padding,
                        final int cellAlignment,
                        final int decodeConcurrency,
                        final int precomposeWindow,
                        final PathImageLoader loader,
                        final Function<String, String> sourceHashProvider,
                        final BiFunction<String, Integer, CompressedPageData> cachedPageLoader) {
        Objects.requireNonNull(pathAffinity, "pathAffinity");
        Objects.requireNonNull(excludedPaths, "excludedPaths");
        Objects.requireNonNull(loader, "loader");
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive: " + pageSize);
        }
        if (padding < 0) {
            throw new IllegalArgumentException("padding must be non-negative: " + padding);
        }
        if (cellAlignment <= 0) {
            throw new IllegalArgumentException("cellAlignment must be positive: " + cellAlignment);
        }
        if (decodeConcurrency <= 0) {
            throw new IllegalArgumentException("decodeConcurrency must be positive: " + decodeConcurrency);
        }
        if (precomposeWindow <= 0) {
            throw new IllegalArgumentException("precomposeWindow must be positive: " + precomposeWindow);
        }
        this.pathAffinity = Collections.unmodifiableMap(new LinkedHashMap<>(pathAffinity));
        this.excludedPaths = Set.copyOf(excludedPaths);
        this.pageSize = pageSize;
        this.padding = padding;
        this.cellAlignment = cellAlignment;
        this.decodeConcurrency = decodeConcurrency;
        this.precomposeWindow = precomposeWindow;
        this.loader = loader;
        this.sourceHashProvider = sourceHashProvider;
        this.cachedPageLoader = cachedPageLoader;
    }

    State state() {
        return state.get();
    }

    boolean start() {
        synchronized (lifecycleLock) {
            if (!state.compareAndSet(State.IDLE, State.PREPARING)) {
                return false;
            }
            runnerFuture = VtWorkers.submit(this::runPrepare);
            return true;
        }
    }

    PreparedAtlas awaitPrepared() {
        final State current = state.get();
        if (current == State.IDLE) {
            throw new IllegalStateException("[SSOptimizer] AtlasPrepareSession has not been started");
        }
        if (current == State.CANCELLED) {
            throw new CancellationException("[SSOptimizer] AtlasPrepareSession was cancelled");
        }
        if (current == State.CONSUMED) {
            throw new IllegalStateException("[SSOptimizer] AtlasPrepareSession was already consumed");
        }
        final PreparedAtlas result;
        try {
            result = preparation.join();
        } catch (CompletionException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("[SSOptimizer] Atlas preparation failed", cause);
        }
        synchronized (lifecycleLock) {
            if (state.get() == State.CANCELLED) {
                throw new CancellationException("[SSOptimizer] AtlasPrepareSession was cancelled");
            }
            if (!state.compareAndSet(State.READY, State.CONSUMED)) {
                throw new IllegalStateException(
                        "[SSOptimizer] AtlasPrepareSession cannot be consumed in state " + state.get());
            }
            return result;
        }
    }

    void cancel() {
        final PreparedAtlas toCancel;
        final Future<?> runner;
        synchronized (lifecycleLock) {
            final State prev = state.get();
            if (prev == State.CONSUMED || prev == State.CANCELLED) {
                return;
            }
            state.set(State.CANCELLED);
            toCancel = preparedAtlas;
            preparedAtlas = null;
            runner = runnerFuture;
            runnerFuture = null;
        }
        if (runner != null) {
            runner.cancel(true);
        }
        if (toCancel != null) {
            toCancel.cancelRemaining();
        }
        preparation.cancel(true);
    }

    @SuppressWarnings("unchecked")
    private void runPrepare() {
        final long startNanos = System.nanoTime();
        try {
            final Map<String, RawRgbaImage> images = decodeAll();
            if (state.get() == State.CANCELLED) {
                images.clear();
                return;
            }
            final int decodedCount = images.size();
            final AtlasPacker.Result packed;
            if (images.isEmpty()) {
                packed = new AtlasPacker.Result(List.of(), List.of());
            } else {
                final List<AtlasPacker.Entry> entries = new ArrayList<>(images.size());
                images.forEach((path, image) -> entries.add(
                        new AtlasPacker.Entry(path, image.width(), image.height(),
                                pathAffinity.getOrDefault(path, ""))));
                packed = AtlasPacker.pack(entries, pageSize, padding, cellAlignment);
            }

            final List<AtlasPacker.Page> pages = packed.pages();
            final int pageCount = pages.size();
            final String[] pageHashes = new String[pageCount];
            final CompressedPageData[] cachedCompressedPages = new CompressedPageData[pageCount];
            final Map<String, RawRgbaImage>[] perPageImages = new Map[pageCount];
            for (int i = 0; i < pageCount; i++) {
                final AtlasPacker.Page page = pages.get(i);
                final String pageHash = computePageHash(page, pageSize, padding, cellAlignment, sourceHashProvider);
                pageHashes[i] = pageHash;
                final CompressedPageData cachedPage = (pageHash != null && cachedPageLoader != null)
                        ? cachedPageLoader.apply(pageHash, pageSize)
                        : null;
                if (cachedPage != null) {
                    cachedCompressedPages[i] = cachedPage;
                    for (AtlasPacker.Placement placement : page.placements()) {
                        images.remove(placement.path());
                    }
                    continue;
                }
                final Map<String, RawRgbaImage> pageMap = new HashMap<>(page.placements().size() * 2);
                for (AtlasPacker.Placement placement : page.placements()) {
                    final RawRgbaImage image = images.remove(placement.path());
                    if (image != null) {
                        pageMap.put(placement.path(), image);
                    }
                }
                perPageImages[i] = pageMap;
            }
            images.clear();

            final Future<ByteBuffer>[] pageFutures = new Future[pageCount];
            final PreparedAtlas atlas;
            synchronized (lifecycleLock) {
                if (state.get() == State.CANCELLED) {
                    return;
                }
                int scheduled = 0;
                for (int i = 0; i < pageCount && scheduled < precomposeWindow; i++) {
                    if (cachedCompressedPages[i] != null) {
                        continue;
                    }
                    final AtlasPacker.Page page = pages.get(i);
                    final Map<String, RawRgbaImage> pageImages = perPageImages[i];
                    perPageImages[i] = null;
                    pageFutures[i] = VtWorkers.submit(
                            () -> AtlasPagePixels.compose(page, pageImages, pageSize, padding));
                    scheduled++;
                }
                atlas = new PreparedAtlas(
                        pageSize,
                        padding,
                        precomposeWindow,
                        packed,
                        decodedCount,
                        pathAffinity.keySet(),
                        excludedPaths,
                        System.nanoTime() - startNanos,
                        pageHashes,
                        cachedCompressedPages,
                        perPageImages,
                        pageFutures);
                preparedAtlas = atlas;
                if (!state.compareAndSet(State.PREPARING, State.READY)) {
                    atlas.cancelRemaining();
                    preparedAtlas = null;
                    return;
                }
            }
            preparation.complete(atlas);
        } catch (Throwable failure) {
            synchronized (lifecycleLock) {
                if (state.get() != State.CANCELLED) {
                    state.set(State.FAILED);
                }
            }
            preparation.completeExceptionally(failure);
        }
    }

    private Map<String, RawRgbaImage> decodeAll() {
        final Set<String> paths = pathAffinity.keySet();
        if (paths.isEmpty()) {
            return new ConcurrentHashMap<>();
        }
        final Map<String, RawRgbaImage> images = new ConcurrentHashMap<>(paths.size());
        final Semaphore gate = new Semaphore(decodeConcurrency);
        final List<Future<?>> futures = new ArrayList<>(paths.size());
        for (String path : paths) {
            futures.add(VtWorkers.submit(() -> {
                if (state.get() == State.CANCELLED) {
                    return;
                }
                try {
                    gate.acquire();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (state.get() == State.CANCELLED) {
                        return;
                    }
                    throw new IllegalStateException("[SSOptimizer] Atlas decode interrupted", e);
                }
                try {
                    if (state.get() == State.CANCELLED) {
                        return;
                    }
                    final RawRgbaImage image = loader.load(path);
                    if (image != null) {
                        images.put(path, image);
                    }
                } finally {
                    gate.release();
                }
            }));
        }
        try {
            VtWorkers.awaitAll(futures.toArray(new Future[0]));
        } catch (RuntimeException failure) {
            for (Future<?> future : futures) {
                future.cancel(true);
            }
            if (state.get() == State.CANCELLED) {
                return new ConcurrentHashMap<>();
            }
            throw failure;
        }
        return images;
    }

    static String computePageHash(final AtlasPacker.Page page,
                                  final int pageSize,
                                  final int padding,
                                  final int cellAlignment,
                                  final Function<String, String> sourceHashProvider) {
        if (sourceHashProvider == null || page == null || page.placements().isEmpty()) {
            return null;
        }
        final StringBuilder sb = new StringBuilder(page.placements().size() * 96 + 64);
        sb.append("atlas-v1|size=").append(pageSize)
                .append("|pad=").append(padding)
                .append("|align=").append(cellAlignment);
        for (final AtlasPacker.Placement placement : page.placements()) {
            final String sourceHash = sourceHashProvider.apply(placement.path());
            if (sourceHash == null || sourceHash.isBlank()) {
                return null;
            }
            sb.append('\n')
                    .append(placement.path()).append('|')
                    .append(placement.x()).append('|')
                    .append(placement.y()).append('|')
                    .append(placement.width()).append('|')
                    .append(placement.height()).append('|')
                    .append(sourceHash);
        }
        return Digests.sha256Hex(sb.toString().getBytes(StandardCharsets.UTF_8));
    }
}
