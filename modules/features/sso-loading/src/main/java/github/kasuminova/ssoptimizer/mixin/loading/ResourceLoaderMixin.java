package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.util.ResourceLoader;
import com.fs.util.container.Pair;
import github.kasuminova.ssoptimizer.common.loading.resource.CaseInsensitiveResourceFallback;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderInstanceCache;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderRouteFallback;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderSnapshot;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderThreadState;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceSourceFormatter;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

@Mixin(targets = GameClassNames.RESOURCE_LOADER_DOTTED)
public abstract class ResourceLoaderMixin implements ResourceLoaderSnapshot.Access {

    @Shadow(remap = false)
    private static @Nullable ResourceLoader instance;

    @Shadow(remap = false)
    private List<ResourceLoader.ResourceSpec> resourceSpecs;

    @Unique
    private static final Logger ssoptimizer$logger = Logger.getLogger(ResourceLoaderMixin.class);

    @Unique
    private volatile @Nullable ResourceLoaderSnapshot ssoptimizer$snapshot;

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$wrapResourceSpecs(final CallbackInfo ci) {
        if (!(this.resourceSpecs instanceof ResourceIndex.TrackedList<?>)) {
            this.resourceSpecs = new ResourceIndex.TrackedList<>(this.resourceSpecs);
        }
    }

    @Overwrite(remap = false)
    public static ResourceLoader getInstance() {
        ResourceLoader current = ResourceLoaderInstanceCache.get();
        if (current != null) {
            return current;
        }
        synchronized (ResourceLoader.class) {
            current = ResourceLoaderInstanceCache.get();
            if (current == null) {
                current = instance;
                if (current == null) {
                    current = new ResourceLoader();
                    instance = current;
                }
                ResourceLoaderInstanceCache.set(current);
            }
            return current;
        }
    }

    @Overwrite(remap = false)
    public void setResourcePath(final @Nullable String filter) {
        ResourceLoaderThreadState.setSourceFilter(filter);
    }

    @Overwrite(remap = false)
    public InputStream openStream(final String path) throws IOException {
        final String sourceFilter = ResourceLoaderThreadState.getSourceFilter();
        final boolean suppressCustomResources = ResourceLoaderThreadState.isSuppressCustomResources();
        try {
            return this.openResource(path, true);
        } catch (final RuntimeException exception) {
            final InputStream resolved = CaseInsensitiveResourceFallback.tryResolve(
                    path, exception, sourceFilter, suppressCustomResources);
            if (resolved != null) {
                return resolved;
            }
            throw exception;
        }
    }

    @Overwrite(remap = false)
    public InputStream openResource(final String path,
                                    final boolean allowCustom)
            throws IOException {
        final String sourceFilter = ResourceLoaderThreadState.getSourceFilter();
        if (sourceFilter != null) {
            ResourceLoaderThreadState.setSourceFilter(null);
        }
        boolean includeExcluded = allowCustom;
        if (ResourceLoaderThreadState.isSuppressCustomResources()) {
            includeExcluded = false;
            ResourceLoaderThreadState.setSuppressCustomResources(false);
        }

        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        final boolean track = LoadingTraceContext.isTrackingActive();
        final int[] matchedIndex = track ? new int[] {-1} : null;
        final InputStream stream = snapshot.routeTable().openFirst(
                path, includeExcluded, sourceFilter, snapshot.fallback(),
                matchedIndex == null ? null : idx -> matchedIndex[0] = idx);
        if (stream != null) {
            if (matchedIndex != null && matchedIndex[0] >= 0 && matchedIndex[0] < snapshot.specCount()) {
                final String source = ResourceSourceFormatter.formatSpec(snapshot.specAt(matchedIndex[0]));
                LoadingTraceContext.recordResourceAccess(
                        "STREAM",
                        path,
                        List.of(source),
                        false,
                        sourceFilter == null ? null : "sourceFilter=" + sourceFilter
                );
            }
            return stream;
        }
        throw new RuntimeException("Error loading [" + path + "] resource, not found in ["
                + snapshot.formatNotFoundRoots(includeExcluded, true) + "]");
    }

    @Overwrite(remap = false)
    public List<Pair<ResourceLoader.ResourceSpec, InputStream>> openResourceStreams(final String path) throws IOException {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        final List<Pair<ResourceLoader.ResourceSpec, InputStream>> result = new ArrayList<>();
        snapshot.routeTable().openAll(
                path,
                (specIndex, stream) -> result.add(new Pair<>(snapshot.specAt(specIndex), stream)),
                snapshot.fallback());
        if (!result.isEmpty()) {
            if (LoadingTraceContext.isTrackingActive()) {
                LoadingTraceContext.recordResourceAccess(
                        "STREAM",
                        path,
                        ResourceSourceFormatter.formatStreams(result),
                        false,
                        null
                );
            }
            return result;
        }
        throw new RuntimeException("Error loading [" + path + "] resource, not found in ["
                + snapshot.formatNotFoundRoots(true, true) + "]");
    }

    @Overwrite(remap = false)
    public File getResourceFile(final String path,
                                final boolean allowCustom)
            throws IOException {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        final File file = snapshot.routeTable().findFirstFile(
                path, allowCustom, snapshot.fallback());
        if (file != null) {
            return file;
        }
        throw new RuntimeException("Error loading [" + path + "] resource, not found in ["
                + snapshot.formatNotFoundRoots(allowCustom, false) + "]");
    }

    @Overwrite(remap = false)
    public long getResourceLastModified(final String path,
                                        final boolean allowCustom)
            throws IOException {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        return snapshot.routeTable().findFirstLastModified(
                path, allowCustom, snapshot.fallback());
    }

    @Overwrite(remap = false)
    public @Nullable String getResourceRootFolderName(final String path) throws IOException {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        return snapshot.routeTable().findFirstRootFolderName(path, snapshot.fallback());
    }

    @Overwrite(remap = false)
    public @Nullable InputStream openResource(final String path,
                                              final ResourceLoader.ResourceSpec spec)
            throws FileNotFoundException {
        return ResourceLoaderRouteFallback.openSpec(path, spec);
    }

    @Overwrite(remap = false)
    public long getResourceLastModified(final String path,
                                        final ResourceLoader.ResourceSpec spec) {
        return ResourceLoaderRouteFallback.findLastModifiedSpec(path, spec);
    }

    @Overwrite(remap = false)
    public boolean resourceExists(final String path,
                                  final ResourceLoader.ResourceSpec spec) {
        return ResourceLoaderRouteFallback.existsSpec(path, spec);
    }

    @Overwrite(remap = false)
    public @Nullable File getResourceFile(final String path,
                                          final ResourceLoader.ResourceSpec spec) {
        return ResourceLoaderRouteFallback.findFileSpec(path, spec);
    }

    @Overwrite(remap = false)
    public List<String> getPathsInDir(final String dir, final String suffix) {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        return snapshot.routeTable().getPathsInDir(dir, suffix, true, snapshot.fallback());
    }

    @Overwrite(remap = false)
    public List<String> getPathsInDir(final String dir, final String suffix, final boolean relative) {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        return snapshot.routeTable().getPathsInDir(dir, suffix, relative, snapshot.fallback());
    }

    @Overwrite(remap = false)
    public List<String> getSubdirectories(final String dir) {
        final ResourceLoaderSnapshot snapshot = ssoptimizer$currentSnapshot();
        return snapshot.routeTable().getSubdirectories(dir, snapshot.fallback());
    }

    @Override
    public ResourceLoaderSnapshot ssoptimizer$currentSnapshot() {
        final ResourceLoaderSnapshot current = this.ssoptimizer$snapshot;
        final List<ResourceLoader.ResourceSpec> liveSpecs = this.resourceSpecs;
        if (current != null
                && liveSpecs == current.sourceList()
                && liveSpecs instanceof ResourceIndex.TrackedList<?> tracked
                && current.isCurrentTracked(tracked.version())) {
            return current;
        }
        return ssoptimizer$rebuildSnapshot();
    }

    @Unique
    private ResourceLoaderSnapshot ssoptimizer$rebuildSnapshot() {
        // 仅在拷贝位置列表与复核版本发布时短持 this 锁，路由表构建完全在锁外执行；不引入额外重建锁，避免与外部 synchronized (loader) 产生锁序反转。
        List<ResourceLoader.ResourceSpec> sourceList = null;
        ResourceLoader.ResourceSpec[] copiedSpecs = null;
        long capturedVersion = 0L;
        boolean isTracked = false;
        boolean stableCapture = false;

        for (int attempt = 0; attempt < 4; attempt++) {
            synchronized (this) {
                sourceList = this.resourceSpecs;
                final ResourceLoaderSnapshot existing = this.ssoptimizer$snapshot;
                if (sourceList instanceof ResourceIndex.TrackedList<?> tracked) {
                    isTracked = true;
                    final long beforeVersion = tracked.version();
                    if (!ResourceIndex.TrackedList.isStableVersion(beforeVersion)) {
                        stableCapture = false;
                    } else {
                        if (existing != null && existing.matches(sourceList, beforeVersion, sourceList.size())) {
                            return existing;
                        }
                        copiedSpecs = sourceList.toArray(new ResourceLoader.ResourceSpec[0]);
                        final long afterVersion = tracked.version();
                        if (afterVersion == beforeVersion) {
                            capturedVersion = beforeVersion;
                            stableCapture = true;
                            break;
                        }
                        stableCapture = false;
                    }
                } else {
                    isTracked = false;
                    capturedVersion = ResourceLoaderSnapshot.computeFallbackVersion(sourceList);
                    if (existing != null && existing.matches(sourceList, capturedVersion, sourceList.size())) {
                        return existing;
                    }
                    copiedSpecs = sourceList.toArray(new ResourceLoader.ResourceSpec[0]);
                    stableCapture = true;
                    break;
                }
            }
            Thread.onSpinWait();
        }

        if (!stableCapture || sourceList == null || copiedSpecs == null) {
            ssoptimizer$logger.warn("[SSOptimizer] 检测到外部未同步修改 ResourceLoader.resourceSpecs，本次返回非缓存快照");
            synchronized (this) {
                sourceList = this.resourceSpecs;
                copiedSpecs = sourceList.toArray(new ResourceLoader.ResourceSpec[0]);
                capturedVersion = (sourceList instanceof ResourceIndex.TrackedList<?> tracked)
                        ? tracked.version()
                        : ResourceLoaderSnapshot.computeFallbackVersion(sourceList);
            }
        }

        final ResourceLoaderSnapshot built = ResourceLoaderSnapshot.build(
                sourceList, copiedSpecs, capturedVersion);

        if (stableCapture) {
            synchronized (this) {
                final List<ResourceLoader.ResourceSpec> latestList = this.resourceSpecs;
                if (latestList == sourceList) {
                    final long latestVersion;
                    final boolean canPublish;
                    if (latestList instanceof ResourceIndex.TrackedList<?> tracked) {
                        latestVersion = tracked.version();
                        canPublish = isTracked
                                && ResourceIndex.TrackedList.isStableVersion(capturedVersion)
                                && latestVersion == capturedVersion;
                    } else {
                        latestVersion = ResourceLoaderSnapshot.computeFallbackVersion(latestList);
                        canPublish = !isTracked && latestVersion == capturedVersion;
                    }
                    if (canPublish) {
                        this.ssoptimizer$snapshot = built;
                    }
                }
            }
        }
        return built;
    }

}
