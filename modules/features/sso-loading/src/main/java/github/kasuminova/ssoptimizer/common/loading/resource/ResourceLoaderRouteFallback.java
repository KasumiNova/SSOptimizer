package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.util.io.ResourcePaths;
import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 未索引位置的回退实现：绑定同代快照中的不可变条目副本，负责 ABSOLUTE_AND_CWD、CLASSPATH 与未建立索引的 DIRECTORY，
 * 查询过程中不持有 {@link ResourceLoader} 实例锁。
 */
public final class ResourceLoaderRouteFallback implements ResourceIndex.RouteFallback {

    record SpecEntry(ResourceLoader.@Nullable ResourceType type, @Nullable String path, boolean excluded) {
    }

    private final @Nullable SpecEntry[] entries;

    ResourceLoaderRouteFallback(final @Nullable SpecEntry[] entries) {
        this.entries = Objects.requireNonNull(entries, "entries");
    }

    private @Nullable SpecEntry entryAt(final int specIndex) {
        if (specIndex < 0 || specIndex >= entries.length) {
            return null;
        }
        return entries[specIndex];
    }

    @Override
    public @Nullable InputStream open(final int specIndex,
                                      final String path,
                                      final boolean includeExcluded,
                                      final @Nullable String locationFilter)
            throws IOException {
        final SpecEntry spec = entryAt(specIndex);
        if (spec == null) {
            return null;
        }
        if (!includeExcluded && spec.excluded()) {
            return null;
        }
        if (locationFilter != null
                && (spec.type() != ResourceLoader.ResourceType.DIRECTORY
                        || spec.path() == null
                        || !spec.path().endsWith(locationFilter))) {
            return null;
        }
        return openEntry(path, spec.type(), spec.path());
    }

    @Override
    public boolean isNonDirectory(final int specIndex) {
        final SpecEntry spec = entryAt(specIndex);
        return spec != null && (spec.type() == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD
                || spec.type() == ResourceLoader.ResourceType.CLASSPATH);
    }

    @Override
    public @Nullable File findFile(final int specIndex,
                                   final String path,
                                   final boolean includeExcluded) {
        final SpecEntry spec = entryAt(specIndex);
        if (spec == null) {
            return null;
        }
        if (!includeExcluded && spec.excluded()) {
            return null;
        }
        if (spec.type() == ResourceLoader.ResourceType.CLASSPATH) {
            return null;
        }
        return findFileEntry(path, spec.type(), spec.path());
    }

    @Override
    public long findLastModified(final int specIndex,
                                 final String path,
                                 final boolean includeExcluded) {
        final SpecEntry spec = entryAt(specIndex);
        if (spec == null || (!includeExcluded && spec.excluded())) {
            return 0L;
        }
        return findLastModifiedEntry(path, spec.type(), spec.path());
    }

    @Override
    public @Nullable String findRootFolderName(final int specIndex, final String path) {
        final SpecEntry spec = entryAt(specIndex);
        if (spec == null || spec.type() != ResourceLoader.ResourceType.DIRECTORY || spec.path() == null) {
            return null;
        }
        if (ResourcePaths.endsWithSegment(spec.path(), "res")) {
            return null;
        }
        if (existsEntry(path, spec.type(), spec.path())) {
            return new File(spec.path()).getName();
        }
        return null;
    }

    @Override
    public boolean isAbsoluteAndCwd(final int specIndex) {
        final SpecEntry spec = entryAt(specIndex);
        return spec != null && spec.type() == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD;
    }

    @Override
    public @Nullable String directoryRootPath(final int specIndex) {
        final SpecEntry spec = entryAt(specIndex);
        return (spec != null && spec.type() == ResourceLoader.ResourceType.DIRECTORY) ? spec.path() : null;
    }

    @Override
    public List<ResourceIndex.Entry> listChildren(final int specIndex, final String dir) {
        final SpecEntry spec = entryAt(specIndex);
        if (spec == null) {
            return List.of();
        }
        if (spec.type() == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD) {
            return directChildren(new File(dir), "");
        }
        if (spec.type() == ResourceLoader.ResourceType.DIRECTORY && spec.path() != null) {
            return directChildren(new File(spec.path()), dir);
        }
        return List.of();
    }

    public static @Nullable InputStream openSpec(final String path,
                                                 final ResourceLoader.ResourceSpec spec)
            throws FileNotFoundException {
        return openEntry(path, spec.type, spec.path);
    }

    public static long findLastModifiedSpec(final String path, final ResourceLoader.ResourceSpec spec) {
        return findLastModifiedEntry(path, spec.type, spec.path);
    }

    public static boolean existsSpec(final String path, final ResourceLoader.ResourceSpec spec) {
        return existsEntry(path, spec.type, spec.path);
    }

    public static @Nullable File findFileSpec(final String path, final ResourceLoader.ResourceSpec spec) {
        return findFileEntry(path, spec.type, spec.path);
    }

    private static @Nullable InputStream openEntry(final String path,
                                                   final ResourceLoader.@Nullable ResourceType type,
                                                   final @Nullable String specPath)
            throws FileNotFoundException {
        if (type == null) {
            return null;
        }
        switch (type) {
            case DIRECTORY : {
                if (specPath == null) {
                    return null;
                }
                try {
                    return ResourceIndex.openDirectory(specPath, path);
                } catch (final FileNotFoundException e) {
                    throw e;
                } catch (final IOException e) {
                    final FileNotFoundException fnfe = new FileNotFoundException(e.getMessage());
                    fnfe.initCause(e);
                    throw fnfe;
                }
            }
            case ABSOLUTE_AND_CWD : {
                final String indexedCwd = indexableCwdForRelative(path);
                if (indexedCwd != null) {
                    try {
                        return ResourceIndex.openCwd(indexedCwd, path);
                    } catch (final FileNotFoundException e) {
                        throw e;
                    } catch (final IOException e) {
                        final FileNotFoundException fnfe = new FileNotFoundException(e.getMessage());
                        fnfe.initCause(e);
                        throw fnfe;
                    }
                }
                final File file = new File(path);
                if (file.exists()) {
                    return new BufferedInputStream(new FileInputStream(file));
                }
                return null;
            }
            case CLASSPATH : {
                final InputStream stream = ClasspathResourceIndex.openResourceAsStream(
                        ResourceLoader.class.getClassLoader(), path);
                if (stream != null) {
                    return new BufferedInputStream(stream);
                }
                return null;
            }
            default :
                return null;
        }
    }

    private static long findLastModifiedEntry(final String path,
                                              final ResourceLoader.@Nullable ResourceType type,
                                              final @Nullable String specPath) {
        if (type == null) {
            return 0L;
        }
        switch (type) {
            case DIRECTORY :
                return specPath == null ? 0L : ResourceIndex.lastModifiedDirectory(specPath, path);
            case ABSOLUTE_AND_CWD : {
                final String indexedCwd = indexableCwdForRelative(path);
                if (indexedCwd != null) {
                    return ResourceIndex.lastModifiedCwd(indexedCwd, path);
                }
                final File file = new File(path);
                return file.exists() ? file.lastModified() : 0L;
            }
            default :
                return 0L;
        }
    }

    private static boolean existsEntry(final String path,
                                       final ResourceLoader.@Nullable ResourceType type,
                                       final @Nullable String specPath) {
        if (type == null) {
            return false;
        }
        switch (type) {
            case DIRECTORY :
                return specPath != null && ResourceIndex.existsDirectory(specPath, path);
            case ABSOLUTE_AND_CWD : {
                final String indexedCwd = indexableCwdForRelative(path);
                if (indexedCwd != null) {
                    return ResourceIndex.existsCwd(indexedCwd, path);
                }
                return new File(path).exists();
            }
            case CLASSPATH : {
                try (InputStream stream = ClasspathResourceIndex.openResourceAsStream(
                        ResourceLoader.class.getClassLoader(), path)) {
                    return stream != null;
                } catch (final IOException e) {
                    throw new RuntimeException(e);
                }
            }
            default :
                return false;
        }
    }

    private static @Nullable File findFileEntry(final String path,
                                                final ResourceLoader.@Nullable ResourceType type,
                                                final @Nullable String specPath) {
        if (type == null) {
            return null;
        }
        switch (type) {
            case DIRECTORY :
                return specPath == null ? null : ResourceIndex.fileDirectory(specPath, path);
            case ABSOLUTE_AND_CWD : {
                final String indexedCwd = indexableCwdForRelative(path);
                if (indexedCwd != null) {
                    return ResourceIndex.fileCwd(indexedCwd, path);
                }
                final File file = new File(path);
                return file.exists() ? file : null;
            }
            case CLASSPATH :
                throw new RuntimeException("Can't find a file on the classpath - use openResource() instead.");
            default :
                return null;
        }
    }

    private static @Nullable String indexableCwdForRelative(final String path) {
        if (!ResourceIndex.isCwdPathIndexable(path)) {
            return null;
        }
        final String cwd = System.getProperty("user.dir");
        return (cwd == null || cwd.isEmpty()) ? null : cwd;
    }

    private static List<ResourceIndex.Entry> directChildren(final File dir, final String relDir) {
        final File target = relDir.isEmpty() ? dir : new File(dir, relDir);
        final File[] files = target.listFiles();
        final List<ResourceIndex.Entry> result = new ArrayList<>(files == null ? 0 : files.length);
        if (files == null) {
            return result;
        }
        for (final File file : files) {
            final boolean directory = file.isDirectory();
            result.add(new ResourceIndex.Entry(file.getName(), file, directory, file.lastModified(),
                    directory ? 0L : file.length()));
        }
        return result;
    }

}
