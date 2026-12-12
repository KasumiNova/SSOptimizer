package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.util.ResourceLoader;
import com.fs.util.container.Pair;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderRouteFallback;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderThreadState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Mixin(targets = GameClassNames.RESOURCE_LOADER_DOTTED)
public abstract class ResourceLoaderMixin {
    @Shadow(remap = false)
    private List<ResourceLoader.ResourceSpec> resourceSpecs;

    @Unique
    private ResourceIndex.RouteTable ssoptimizer$routeTable;

    @Unique
    private ResourceIndex.RouteFallback ssoptimizer$fallback;

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$wrapResourceSpecs(final CallbackInfo ci) {
        if (!(this.resourceSpecs instanceof ResourceIndex.TrackedList<?>)) {
            this.resourceSpecs = new ResourceIndex.TrackedList<>(this.resourceSpecs);
        }
        this.ssoptimizer$fallback = new ResourceLoaderRouteFallback((ResourceLoader) (Object) this);
    }

    @Redirect(method = "setResourcePath(Ljava/lang/String;)V", remap = false,
            at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
                    target = "Lcom/fs/util/ResourceLoader;resourcePath:Ljava/lang/String;"))
    private void ssoptimizer$setSourceFilter(final ResourceLoader self, final String filter) {
        ResourceLoaderThreadState.setSourceFilter(filter);
    }

    @Overwrite(remap = false)
    public synchronized InputStream openResource(final String path,
                                                 final boolean allowCustom) throws IOException {
        final String sourceFilter = ResourceLoaderThreadState.getSourceFilter();
        if (sourceFilter != null) {
            ResourceLoaderThreadState.setSourceFilter(null);
        }
        boolean includeExcluded = allowCustom;
        if (ResourceLoaderThreadState.isSuppressCustomResources()) {
            includeExcluded = false;
            ResourceLoaderThreadState.setSuppressCustomResources(false);
        }

        final InputStream stream = ssoptimizer$routeTable().openFirst(
                path, includeExcluded, sourceFilter, ssoptimizer$routeFallback());
        if (stream != null) {
            return stream;
        }
        throw new RuntimeException("Error loading [" + path + "] resource, not found in ["
                + ssoptimizer$formatNotFoundRoots(includeExcluded, true) + "]");
    }

    @Overwrite(remap = false)
    public synchronized List<Pair<ResourceLoader.ResourceSpec, InputStream>> openResourceStreams(
            final String path) throws IOException {
        final List<Pair<ResourceLoader.ResourceSpec, InputStream>> result = new ArrayList<>();
        final List<ResourceLoader.ResourceSpec> specs = this.resourceSpecs;
        ssoptimizer$routeTable().openAll(
                path,
                (specIndex, stream) -> result.add(new Pair<>(specs.get(specIndex), stream)),
                ssoptimizer$routeFallback());
        if (!result.isEmpty()) {
            return result;
        }
        throw new RuntimeException("Error loading [" + path + "] resource, not found in ["
                + ssoptimizer$formatNotFoundRoots(true, true) + "]");
    }

    @Overwrite(remap = false)
    public synchronized File getResourceFile(final String path,
                                             final boolean allowCustom) throws IOException {
        final File file = ssoptimizer$routeTable().findFirstFile(
                path, allowCustom, ssoptimizer$routeFallback());
        if (file != null) {
            return file;
        }
        throw new RuntimeException("Error loading [" + path + "] resource, not found in ["
                + ssoptimizer$formatNotFoundRoots(allowCustom, false) + "]");
    }

    @Overwrite(remap = false)
    public synchronized long getResourceLastModified(final String path,
                                                     final boolean allowCustom) throws IOException {
        return ssoptimizer$routeTable().findFirstLastModified(
                path, allowCustom, ssoptimizer$routeFallback());
    }

    @Overwrite(remap = false)
    public synchronized String getResourceRootFolderName(final String path) throws IOException {
        return ssoptimizer$routeTable().findFirstRootFolderName(path, ssoptimizer$routeFallback());
    }

    @Overwrite(remap = false)
    public synchronized InputStream openResource(final String path,
                                                 final ResourceLoader.ResourceSpec spec) throws FileNotFoundException {
        return ResourceLoaderRouteFallback.openSpec(path, spec);
    }

    @Overwrite(remap = false)
    public synchronized long getResourceLastModified(final String path,
                                                     final ResourceLoader.ResourceSpec spec) {
        return ResourceLoaderRouteFallback.findLastModifiedSpec(path, spec);
    }

    @Overwrite(remap = false)
    public synchronized boolean resourceExists(final String path,
                                               final ResourceLoader.ResourceSpec spec) {
        return ResourceLoaderRouteFallback.existsSpec(path, spec);
    }

    @Overwrite(remap = false)
    public synchronized File getResourceFile(final String path,
                                             final ResourceLoader.ResourceSpec spec) {
        return ResourceLoaderRouteFallback.findFileSpec(path, spec);
    }

    @Overwrite(remap = false)
    public synchronized List<String> getPathsInDir(final String dir, final String suffix) {
        return ssoptimizer$routeTable().getPathsInDir(dir, suffix, true, ssoptimizer$routeFallback());
    }

    @Overwrite(remap = false)
    public synchronized List<String> getPathsInDir(final String dir, final String suffix, final boolean relative) {
        return ssoptimizer$routeTable().getPathsInDir(dir, suffix, relative, ssoptimizer$routeFallback());
    }

    @Overwrite(remap = false)
    public synchronized List<String> getSubdirectories(final String dir) {
        return ssoptimizer$routeTable().getSubdirectories(dir, ssoptimizer$routeFallback());
    }

    @Unique
    private ResourceIndex.RouteTable ssoptimizer$routeTable() {
        final List<ResourceLoader.ResourceSpec> specs = this.resourceSpecs;
        final ResourceIndex.RouteTable cached = this.ssoptimizer$routeTable;
        final long version;
        if (specs instanceof ResourceIndex.TrackedList<?> tracked) {
            version = tracked.version();
        } else {
            // 外部直接替换列表引用时，按内容指纹校验是否需要重建。
            version = ssoptimizer$computeFallbackVersion(specs);
        }
        if (cached != null && cached.isCurrent(version, specs.size())) {
            return cached;
        }
        final ResourceIndex.RouteTable rebuilt = ssoptimizer$buildRouteTable(specs, version);
        this.ssoptimizer$routeTable = rebuilt;
        if ((Object) this == ResourceLoader.getInstance()) {
            ResourceIndex.publishDefaultRouteTable(rebuilt);
        }
        return rebuilt;
    }

    @Unique
    private static ResourceIndex.RouteTable ssoptimizer$buildRouteTable(
            final List<ResourceLoader.ResourceSpec> specs,
            final long version) {
        final int size = specs.size();
        final List<ResourceIndex.RootDescriptor> directoryRoots = new ArrayList<>(size);
        final int[] nonDirBuf = new int[size];
        int nonDirCount = 0;

        for (int i = 0; i < size; i++) {
            final ResourceLoader.ResourceSpec spec = specs.get(i);
            if (spec.type == ResourceLoader.ResourceType.DIRECTORY && spec.path != null) {
                directoryRoots.add(new ResourceIndex.RootDescriptor(i, spec.path, spec.excluded));
            } else {
                nonDirBuf[nonDirCount++] = i;
            }
        }

        final int[] nonDirIndices = new int[nonDirCount];
        System.arraycopy(nonDirBuf, 0, nonDirIndices, 0, nonDirCount);
        return ResourceIndex.buildRouteTable(directoryRoots, nonDirIndices, size, version);
    }

    @Unique
    private static long ssoptimizer$computeFallbackVersion(final List<ResourceLoader.ResourceSpec> specs) {
        long hash = 1469598103934665603L;
        for (int i = 0; i < specs.size(); i++) {
            final ResourceLoader.ResourceSpec spec = specs.get(i);
            hash = (hash ^ System.identityHashCode(spec)) * 1099511628211L;
            hash = (hash ^ (spec.type == null ? 0 : spec.type.ordinal())) * 1099511628211L;
            hash = (hash ^ Objects.hashCode(spec.path)) * 1099511628211L;
            hash = (hash ^ (spec.excluded ? 1 : 0)) * 1099511628211L;
        }
        return hash;
    }

    @Unique
    private String ssoptimizer$formatNotFoundRoots(final boolean includeExcluded, final boolean includeClasspath) {
        final StringBuilder sb = new StringBuilder();
        for (final ResourceLoader.ResourceSpec spec : this.resourceSpecs) {
            if (!includeExcluded && spec.excluded) {
                continue;
            }
            if (spec.type == ResourceLoader.ResourceType.DIRECTORY) {
                sb.append(spec.path).append(',');
            } else if (includeClasspath && spec.type == ResourceLoader.ResourceType.CLASSPATH) {
                sb.append("CLASSPATH,");
            }
        }
        if (sb.length() > 0) {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    @Unique
    private ResourceIndex.RouteFallback ssoptimizer$routeFallback() {
        ResourceIndex.RouteFallback fallback = this.ssoptimizer$fallback;
        if (fallback == null) {
            fallback = new ResourceLoaderRouteFallback((ResourceLoader) (Object) this);
            this.ssoptimizer$fallback = fallback;
        }
        return fallback;
    }
}
