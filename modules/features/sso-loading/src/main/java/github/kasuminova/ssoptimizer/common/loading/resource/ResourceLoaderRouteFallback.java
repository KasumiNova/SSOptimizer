package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.util.ResourceLoader;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link ResourceLoader} 的未索引位置回退实现，负责 ABSOLUTE_AND_CWD、CLASSPATH 与未成功建立快照的 DIRECTORY。
 */
public final class ResourceLoaderRouteFallback implements ResourceIndex.RouteFallback {
    private final ResourceLoader loader;

    public ResourceLoaderRouteFallback(final ResourceLoader loader) {
        this.loader = loader;
    }

    @Override
    public InputStream open(final int specIndex,
                            final String path,
                            final boolean includeExcluded,
                            final String locationFilter) throws IOException {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        if (!includeExcluded && spec.excluded) {
            return null;
        }
        if (locationFilter != null
                && (spec.type != ResourceLoader.ResourceType.DIRECTORY
                || spec.path == null
                || !spec.path.endsWith(locationFilter))) {
            return null;
        }
        return openSpec(path, spec);
    }

    @Override
    public boolean isNonDirectory(final int specIndex) {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        return spec.type == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD
                || spec.type == ResourceLoader.ResourceType.CLASSPATH;
    }

    @Override
    public File findFile(final int specIndex,
                         final String path,
                         final boolean includeExcluded) {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        if (!includeExcluded && spec.excluded) {
            return null;
        }
        if (spec.type == ResourceLoader.ResourceType.CLASSPATH) {
            return null;
        }
        return findFileSpec(path, spec);
    }

    @Override
    public long findLastModified(final int specIndex,
                                 final String path,
                                 final boolean includeExcluded) {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        if (!includeExcluded && spec.excluded) {
            return 0L;
        }
        return findLastModifiedSpec(path, spec);
    }

    @Override
    public String findRootFolderName(final int specIndex, final String path) {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        if (spec.type != ResourceLoader.ResourceType.DIRECTORY || spec.path == null) {
            return null;
        }
        if (spec.path.endsWith("/res")) {
            return null;
        }
        if (existsSpec(path, spec)) {
            return new File(spec.path).getName();
        }
        return null;
    }

    @Override
    public boolean isAbsoluteAndCwd(final int specIndex) {
        return loader.getResourceSpecs().get(specIndex).type == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD;
    }

    @Override
    public String directoryRootPath(final int specIndex) {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        return spec.type == ResourceLoader.ResourceType.DIRECTORY ? spec.path : null;
    }

    @Override
    public List<ResourceIndex.Entry> listChildren(final int specIndex, final String dir) {
        final ResourceLoader.ResourceSpec spec = loader.getResourceSpecs().get(specIndex);
        if (spec.type == ResourceLoader.ResourceType.ABSOLUTE_AND_CWD) {
            return directChildren(new File(dir), "");
        }
        if (spec.type == ResourceLoader.ResourceType.DIRECTORY && spec.path != null) {
            return directChildren(new File(spec.path), dir);
        }
        return List.of();
    }

    public static InputStream openSpec(final String path,
                                       final ResourceLoader.ResourceSpec spec) throws FileNotFoundException {
        switch (spec.type) {
            case DIRECTORY: {
                if (spec.path == null) {
                    return null;
                }
                if (ResourceIndex.isEnabled()) {
                    try {
                        return ResourceIndex.openDirectory(spec.path, path);
                    } catch (final FileNotFoundException e) {
                        throw e;
                    } catch (final IOException e) {
                        final FileNotFoundException fnfe = new FileNotFoundException(e.getMessage());
                        fnfe.initCause(e);
                        throw fnfe;
                    }
                }
                final File file = new File(spec.path + "/" + path);
                if (file.exists()) {
                    return new BufferedInputStream(new FileInputStream(file));
                }
                return null;
            }
            case ABSOLUTE_AND_CWD: {
                final String indexedCwd = indexedCwdForRelative(path);
                if (indexedCwd != null) {
                    try {
                        return ResourceIndex.openDirectory(indexedCwd, path);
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
            case CLASSPATH: {
                final InputStream stream = ResourceLoader.class.getClassLoader().getResourceAsStream(path);
                if (stream != null) {
                    return new BufferedInputStream(stream);
                }
                return null;
            }
            default:
                return null;
        }
    }

    public static long findLastModifiedSpec(final String path, final ResourceLoader.ResourceSpec spec) {
        switch (spec.type) {
            case DIRECTORY: {
                if (spec.path == null) {
                    return 0L;
                }
                if (ResourceIndex.isEnabled()) {
                    return ResourceIndex.lastModifiedDirectory(spec.path, path);
                }
                final File file = new File(spec.path + "/" + path);
                return file.exists() ? file.lastModified() : 0L;
            }
            case ABSOLUTE_AND_CWD: {
                final String indexedCwd = indexedCwdForRelative(path);
                if (indexedCwd != null) {
                    return ResourceIndex.lastModifiedDirectory(indexedCwd, path);
                }
                final File file = new File(path);
                return file.exists() ? file.lastModified() : 0L;
            }
            default:
                return 0L;
        }
    }

    public static boolean existsSpec(final String path, final ResourceLoader.ResourceSpec spec) {
        switch (spec.type) {
            case DIRECTORY: {
                if (spec.path == null) {
                    return false;
                }
                if (ResourceIndex.isEnabled()) {
                    return ResourceIndex.existsDirectory(spec.path, path);
                }
                return new File(spec.path + "/" + path).exists();
            }
            case ABSOLUTE_AND_CWD: {
                final String indexedCwd = indexedCwdForRelative(path);
                if (indexedCwd != null) {
                    return ResourceIndex.existsDirectory(indexedCwd, path);
                }
                return new File(path).exists();
            }
            case CLASSPATH: {
                try (InputStream stream = ResourceLoader.class.getClassLoader().getResourceAsStream(path)) {
                    return stream != null;
                } catch (final IOException e) {
                    throw new RuntimeException(e);
                }
            }
            default:
                return false;
        }
    }

    public static File findFileSpec(final String path, final ResourceLoader.ResourceSpec spec) {
        switch (spec.type) {
            case DIRECTORY: {
                if (spec.path == null) {
                    return null;
                }
                if (ResourceIndex.isEnabled()) {
                    return ResourceIndex.fileDirectory(spec.path, path);
                }
                final File file = new File(spec.path + "/" + path);
                return file.exists() ? file : null;
            }
            case ABSOLUTE_AND_CWD: {
                final String indexedCwd = indexedCwdForRelative(path);
                if (indexedCwd != null) {
                    return ResourceIndex.fileDirectory(indexedCwd, path);
                }
                final File file = new File(path);
                return file.exists() ? file : null;
            }
            case CLASSPATH:
                throw new RuntimeException("Can't find a file on the classpath - use openResource() instead.");
            default:
                return null;
        }
    }

    private static String indexedCwdForRelative(final String path) {
        if (path == null || path.isEmpty() || !ResourceIndex.isEnabled()) {
            return null;
        }
        if (path.contains("..") || new File(path).isAbsolute()) {
            return null;
        }
        final String cwd = System.getProperty("user.dir");
        if (cwd == null || cwd.isEmpty()) {
            return null;
        }
        return ResourceIndex.hasIndexedSnapshot(cwd) ? cwd : null;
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
