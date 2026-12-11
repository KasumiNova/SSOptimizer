package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceLoaderThreadState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@Mixin(targets = GameClassNames.RESOURCE_LOADER_DOTTED)
public abstract class ResourceLoaderMixin {
    @Unique
    private static final AtomicBoolean ssoptimizer$warmupTriggered = new AtomicBoolean();

    @Shadow(remap = false)
    private List<ResourceLoader.ResourceSpec> resourceSpecs;

    @Redirect(method = "openResource(Ljava/lang/String;Z)Ljava/io/InputStream;", remap = false,
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
                    target = "Lcom/fs/util/ResourceLoader;resourcePath:Ljava/lang/String;"))
    private String ssoptimizer$getSourceFilter(final ResourceLoader self) {
        return ResourceLoaderThreadState.getSourceFilter();
    }

    @Redirect(method = {"openResource(Ljava/lang/String;Z)Ljava/io/InputStream;",
            "setResourcePath(Ljava/lang/String;)V"}, remap = false,
            at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
                    target = "Lcom/fs/util/ResourceLoader;resourcePath:Ljava/lang/String;"))
    private void ssoptimizer$setSourceFilter(final ResourceLoader self, final String filter) {
        ResourceLoaderThreadState.setSourceFilter(filter);
    }

    @Redirect(method = "openResource(Ljava/lang/String;Z)Ljava/io/InputStream;", remap = false,
            at = @At(value = "FIELD", opcode = Opcodes.GETSTATIC,
                    target = "Lcom/fs/util/ResourceLoader;suppressCustomResources:Z"))
    private static boolean ssoptimizer$isSuppressCustomResources() {
        return ResourceLoaderThreadState.isSuppressCustomResources();
    }

    @Redirect(method = "openResource(Ljava/lang/String;Z)Ljava/io/InputStream;", remap = false,
            at = @At(value = "FIELD", opcode = Opcodes.PUTSTATIC,
                    target = "Lcom/fs/util/ResourceLoader;suppressCustomResources:Z"))
    private static void ssoptimizer$setSuppressCustomResources(final boolean suppress) {
        ResourceLoaderThreadState.setSuppressCustomResources(suppress);
    }

    @Overwrite(remap = false)
    public InputStream openResource(final String path,
                                    final ResourceLoader.ResourceSpec spec) throws FileNotFoundException {
        switch (spec.type) {
            case DIRECTORY: {
                if (ResourceIndex.isEnabled()) {
                    ssoptimizer$triggerWarmup();
                    try {
                        return ResourceIndex.openDirectory(spec.path, path);
                    } catch (final FileNotFoundException e) {
                        throw e;
                    } catch (final IOException e) {
                        throw new FileNotFoundException(e.getMessage());
                    }
                }
                final File file = new File(spec.path + "/" + path);
                if (file.exists()) {
                    return new BufferedInputStream(new FileInputStream(file));
                }
                return null;
            }
            case ABSOLUTE_AND_CWD: {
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

    @Overwrite(remap = false)
    public long getResourceLastModified(final String path,
                                        final ResourceLoader.ResourceSpec spec) {
        switch (spec.type) {
            case DIRECTORY: {
                if (ResourceIndex.isEnabled()) {
                    ssoptimizer$triggerWarmup();
                    return ResourceIndex.lastModified(new File(spec.path), path);
                }
                final File file = new File(spec.path + "/" + path);
                return file.exists() ? file.lastModified() : 0L;
            }
            case ABSOLUTE_AND_CWD: {
                final File file = new File(path);
                return file.exists() ? file.lastModified() : 0L;
            }
            default:
                return 0L;
        }
    }

    @Overwrite(remap = false)
    public boolean resourceExists(final String path,
                                  final ResourceLoader.ResourceSpec spec) {
        switch (spec.type) {
            case DIRECTORY: {
                if (ResourceIndex.isEnabled()) {
                    ssoptimizer$triggerWarmup();
                    return ResourceIndex.exists(new File(spec.path), path);
                }
                return new File(spec.path + "/" + path).exists();
            }
            case ABSOLUTE_AND_CWD:
                return new File(path).exists();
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

    @Overwrite(remap = false)
    public File getResourceFile(final String path,
                                final ResourceLoader.ResourceSpec spec) {
        switch (spec.type) {
            case DIRECTORY: {
                if (ResourceIndex.isEnabled()) {
                    ssoptimizer$triggerWarmup();
                    return ResourceIndex.file(new File(spec.path), path);
                }
                final File file = new File(spec.path + "/" + path);
                return file.exists() ? file : null;
            }
            case ABSOLUTE_AND_CWD: {
                final File file = new File(path);
                return file.exists() ? file : null;
            }
            case CLASSPATH:
                throw new RuntimeException("Can't find a file on the classpath - use openResource() instead.");
            default:
                return null;
        }
    }

    @Overwrite(remap = false)
    public List<String> getPathsInDir(final String dir, final String suffix) {
        final LinkedHashSet<String> seen = new LinkedHashSet<>();
        final LinkedHashSet<String> result = new LinkedHashSet<>();

        for (final ResourceLoader.ResourceSpec spec : this.resourceSpecs) {
            switch (spec.type) {
                case DIRECTORY: {
                    final File root = new File(spec.path);
                    final List<ResourceIndex.Entry> children = ResourceIndex.isEnabled()
                            ? ResourceIndex.children(root, dir)
                            : ssoptimizer$directChildren(root, dir);
                    final String rootAbsolute = root.getAbsolutePath();
                    for (final ResourceIndex.Entry child : children) {
                        if (!child.file().getName().endsWith(suffix)) {
                            continue;
                        }
                        if (!seen.add(dir + "/" + child.file().getName())) {
                            continue;
                        }
                        String absolute = child.file().getAbsolutePath();
                        if (absolute.length() > rootAbsolute.length()) {
                            absolute = absolute.substring(rootAbsolute.length());
                            if (absolute.startsWith("\\") || absolute.startsWith("/")) {
                                absolute = absolute.substring(1);
                            }
                        }
                        result.add(absolute);
                    }
                    break;
                }
                case ABSOLUTE_AND_CWD: {
                    for (final ResourceIndex.Entry child : ssoptimizer$directChildren(new File(dir), "")) {
                        if (child.file().getName().endsWith(suffix) && seen.add(dir + "/" + child.file().getName())) {
                            result.add(child.file().getAbsolutePath());
                        }
                    }
                    break;
                }
                default:
                    break;
            }
        }

        return new ArrayList<>(result);
    }

    @Overwrite(remap = false)
    public List<String> getPathsInDir(final String dir, final String suffix, final boolean relative) {
        if (relative) {
            return getPathsInDir(dir, suffix);
        }

        final List<String> result = new ArrayList<>();
        for (final ResourceLoader.ResourceSpec spec : this.resourceSpecs) {
            switch (spec.type) {
                case DIRECTORY: {
                    final List<ResourceIndex.Entry> children = ResourceIndex.isEnabled()
                            ? ResourceIndex.children(new File(spec.path), dir)
                            : ssoptimizer$directChildren(new File(spec.path), dir);
                    for (final ResourceIndex.Entry child : children) {
                        if (child.file().getName().endsWith(suffix)) {
                            result.add(child.file().getAbsolutePath());
                        }
                    }
                    break;
                }
                case ABSOLUTE_AND_CWD: {
                    for (final ResourceIndex.Entry child : ssoptimizer$directChildren(new File(dir), "")) {
                        if (child.file().getName().endsWith(suffix)) {
                            result.add(child.file().getAbsolutePath());
                        }
                    }
                    break;
                }
                default:
                    break;
            }
        }
        return result;
    }

    @Overwrite(remap = false)
    public List<String> getSubdirectories(final String dir) {
        final LinkedHashSet<String> result = new LinkedHashSet<>();

        for (final ResourceLoader.ResourceSpec spec : this.resourceSpecs) {
            final List<ResourceIndex.Entry> children;
            switch (spec.type) {
                case DIRECTORY:
                    children = ResourceIndex.isEnabled()
                            ? ResourceIndex.children(new File(spec.path), dir)
                            : ssoptimizer$directChildren(new File(spec.path), dir);
                    break;
                case ABSOLUTE_AND_CWD:
                    children = ssoptimizer$directChildren(new File(dir), "");
                    break;
                default:
                    continue;
            }
            for (final ResourceIndex.Entry child : children) {
                final String name = child.file().getName();
                if (child.directory() && !child.file().isHidden() && !name.startsWith(".")) {
                    result.add(dir + "/" + name);
                }
            }
        }

        return new ArrayList<>(result);
    }

    @Unique
    private void ssoptimizer$triggerWarmup() {
        if (ssoptimizer$warmupTriggered.get() || !ssoptimizer$warmupTriggered.compareAndSet(false, true)) {
            return;
        }
        final List<File> roots = new ArrayList<>(this.resourceSpecs.size());
        for (final ResourceLoader.ResourceSpec spec : this.resourceSpecs) {
            if (spec.type == ResourceLoader.ResourceType.DIRECTORY && spec.path != null) {
                roots.add(new File(spec.path));
            }
        }
        ResourceIndex.warmupAsync(roots);
    }

    @Unique
    private static List<ResourceIndex.Entry> ssoptimizer$directChildren(final File dir, final String relDir) {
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
