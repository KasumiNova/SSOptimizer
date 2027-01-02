package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.util.ResourceLoader;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@link ResourceLoader} 的只读快照视图，将同一版本的位置列表副本、路由表和未索引回退绑定在一起，
 * 以便读查询在不持有 {@link ResourceLoader} 实例锁的情况下并发执行。
 */
public final class ResourceLoaderSnapshot {

    public interface Access { ResourceLoaderSnapshot ssoptimizer$currentSnapshot(); }

    private final long version;

    private final List<ResourceLoader.ResourceSpec>       sourceList;
    private final ResourceLoader.@Nullable ResourceSpec[] specs;

    private final ResourceLoaderRouteFallback.@Nullable SpecEntry[] entries;

    private final ResourceIndex.RouteTable    routeTable;
    private final ResourceLoaderRouteFallback fallback;

    private ResourceLoaderSnapshot(final List<ResourceLoader.ResourceSpec> sourceList,
                                   final ResourceLoader.@Nullable ResourceSpec[] specs,
                                   final ResourceLoaderRouteFallback.@Nullable SpecEntry[] entries,
                                   final long version,
                                   final ResourceIndex.RouteTable routeTable,
                                   final ResourceLoaderRouteFallback fallback) {
        this.sourceList = sourceList;
        this.specs = specs;
        this.entries = entries;
        this.version = version;
        this.routeTable = routeTable;
        this.fallback = fallback;
    }

    public static ResourceLoaderSnapshot build(final List<ResourceLoader.ResourceSpec> sourceList,
                                               final ResourceLoader.@Nullable ResourceSpec[] copiedSpecs,
                                               final long version) {
        final int size = copiedSpecs.length;
        final List<ResourceIndex.RootDescriptor> directoryRoots = new ArrayList<>(size);
        final ResourceLoaderRouteFallback.@Nullable SpecEntry[] entries = new ResourceLoaderRouteFallback.SpecEntry[size];
        final int[] nonDirBuf = new int[size];
        int nonDirCount = 0;

        for (int i = 0; i < size; i++) {
            final ResourceLoader.ResourceSpec spec = copiedSpecs[i];
            if (spec != null) {
                entries[i] = new ResourceLoaderRouteFallback.SpecEntry(spec.type, spec.path, spec.excluded);
            }
            if (spec != null && spec.type == ResourceLoader.ResourceType.DIRECTORY && spec.path != null) {
                directoryRoots.add(new ResourceIndex.RootDescriptor(i, spec.path, spec.excluded));
            } else {
                nonDirBuf[nonDirCount++] = i;
            }
        }

        final int[] nonDirIndices = new int[nonDirCount];
        System.arraycopy(nonDirBuf, 0, nonDirIndices, 0, nonDirCount);
        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(
                directoryRoots, nonDirIndices, size, version);
        final ResourceLoaderRouteFallback fallback = new ResourceLoaderRouteFallback(entries);
        return new ResourceLoaderSnapshot(sourceList, copiedSpecs, entries, version, table, fallback);
    }

    public static long computeFallbackVersion(final List<ResourceLoader.ResourceSpec> specs) {
        long hash = 1469598103934665603L;
        for (int i = 0; i < specs.size(); i++) {
            final ResourceLoader.ResourceSpec spec = specs.get(i);
            hash = (hash ^ System.identityHashCode(spec)) * 1099511628211L;
            if (spec != null) {
                hash = (hash ^ (spec.type == null ? 0 : spec.type.ordinal())) * 1099511628211L;
                hash = (hash ^ Objects.hashCode(spec.path)) * 1099511628211L;
                hash = (hash ^ (spec.excluded ? 1 : 0)) * 1099511628211L;
            }
        }
        return hash;
    }

    public List<ResourceLoader.ResourceSpec> sourceList() {
        return sourceList;
    }

    public boolean isCurrentTracked(final long trackedVersion) {
        return ResourceIndex.TrackedList.isStableVersion(trackedVersion)
                && routeTable.isCurrent(trackedVersion, specs.length);
    }

    public boolean matches(final List<ResourceLoader.ResourceSpec> currentList,
                           final long currentVersion,
                           final int currentSize) {
        return this.sourceList == currentList
                && this.version == currentVersion
                && routeTable.isCurrent(currentVersion, currentSize);
    }

    public ResourceIndex.RouteTable routeTable() {
        return routeTable;
    }

    public ResourceLoaderRouteFallback fallback() {
        return fallback;
    }

    public int specCount() {
        return specs.length;
    }

    public ResourceLoader.@Nullable ResourceSpec specAt(final int index) {
        return specs[index];
    }

    public String formatNotFoundRoots(final boolean includeExcluded, final boolean includeClasspath) {
        final StringBuilder sb = new StringBuilder();
        for (final ResourceLoaderRouteFallback.SpecEntry entry : entries) {
            if (entry == null || (!includeExcluded && entry.excluded())) {
                continue;
            }
            if (entry.type() == ResourceLoader.ResourceType.DIRECTORY) {
                sb.append(entry.path()).append(',');
            } else if (includeClasspath && entry.type() == ResourceLoader.ResourceType.CLASSPATH) {
                sb.append("CLASSPATH,");
            }
        }
        if (sb.length() > 0) {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

}
