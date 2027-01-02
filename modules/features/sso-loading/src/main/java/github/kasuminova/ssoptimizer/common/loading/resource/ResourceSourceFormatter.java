package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.starfarer.launcher.ModManager;
import com.fs.util.ResourceLoader;
import com.fs.util.container.Pair;
import org.jspecify.annotations.Nullable;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class ResourceSourceFormatter {

    private ResourceSourceFormatter() {
    }

    public static String formatSpec(final ResourceLoader.@Nullable ResourceSpec spec) {
        if (spec == null) {
            return "unknown";
        }
        if (spec.data instanceof ModManager.ModSpec modSpec) {
            return formatModSpec(modSpec, spec.path);
        }
        if (spec.type == ResourceLoader.ResourceType.CLASSPATH) {
            return "classpath";
        }
        if (!spec.excluded) {
            return spec.path == null || spec.path.isEmpty() ? "core" : "core (" + spec.path + ")";
        }
        final String typeName = spec.type == null ? "UNKNOWN" : spec.type.name();
        return spec.path == null || spec.path.isEmpty() ? typeName : typeName + ":" + spec.path;
    }

    public static List<String> formatStreams(final @Nullable List<Pair<ResourceLoader.ResourceSpec, InputStream>> streams) {
        if (streams == null || streams.isEmpty()) {
            return List.of();
        }
        final List<String> sources = new ArrayList<>(streams.size());
        for (int i = 0; i < streams.size(); i++) {
            final Pair<ResourceLoader.ResourceSpec, InputStream> entry = streams.get(i);
            sources.add(formatSpec(entry == null ? null : entry.one));
        }
        return sources;
    }

    public static ResourceLoader.@Nullable ResourceSpec findFullOverrideSpec(
                                                                             final @Nullable List<Pair<ResourceLoader.ResourceSpec, InputStream>> streams,
                                                                             final @Nullable String logicalPath) {
        if (streams == null || streams.isEmpty() || logicalPath == null || logicalPath.isEmpty()) {
            return null;
        }
        final String slashPath = logicalPath.replace('\\', '/');
        final String backslashPath = logicalPath.replace('/', '\\');
        for (int i = 0; i < streams.size(); i++) {
            final Pair<ResourceLoader.ResourceSpec, InputStream> entry = streams.get(i);
            if (entry == null || entry.one == null) {
                continue;
            }
            final ResourceLoader.ResourceSpec spec = entry.one;
            if (!spec.excluded || !(spec.data instanceof ModManager.ModSpec modSpec)) {
                continue;
            }
            final Set<String> overrides = modSpec.getFullOverrides();
            if (overrides != null
                    && (overrides.contains(logicalPath)
                            || overrides.contains(slashPath)
                            || overrides.contains(backslashPath))) {
                return spec;
            }
        }
        return null;
    }

    private static String formatModSpec(final ModManager.ModSpec modSpec, final @Nullable String fallbackPath) {
        final String id = modSpec.getId();
        final String name = modSpec.getName();
        final String dirName = modSpec.getDirName();
        final StringBuilder sb = new StringBuilder(64);
        sb.append("mod:");
        sb.append(id != null && !id.isEmpty() ? id : "unknown");
        final boolean hasDistinctName = name != null && !name.isEmpty() && !name.equals(id);
        final boolean hasDir = dirName != null && !dirName.isEmpty();
        if (hasDistinctName || hasDir) {
            sb.append(" (");
            if (hasDistinctName) {
                sb.append(name);
            }
            if (hasDir) {
                if (hasDistinctName) {
                    sb.append(" | ");
                }
                sb.append("dir=").append(dirName);
            }
            sb.append(')');
        } else if (fallbackPath != null && !fallbackPath.isEmpty()) {
            sb.append(" (").append(fallbackPath).append(')');
        }
        return sb.toString();
    }

}
