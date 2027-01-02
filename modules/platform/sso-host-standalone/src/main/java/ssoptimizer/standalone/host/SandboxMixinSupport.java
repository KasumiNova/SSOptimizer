package ssoptimizer.standalone.host;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.CopyOnWriteArrayList;

final class SandboxMixinSupport {

    private static final Logger LOG = LogManager.getLogger(SandboxMixinSupport.class);

    private static volatile boolean modMixinsRegistered;

    private static volatile @Nullable URLClassLoader bootstrapResourceLoader;

    private static final CopyOnWriteArrayList<URLClassLoader> ACTIVE_SANDBOX_LOADERS = new CopyOnWriteArrayList<>();

    private SandboxMixinSupport() {
    }

    static void markModMixinsRegistered() {
        modMixinsRegistered = true;
    }

    static boolean hasModMixins() {
        return modMixinsRegistered;
    }

    static synchronized void installBootstrapModSources(@Nullable LaunchPlan plan) throws IOException {
        closeBootstrapLoader();
        if (plan == null || plan.mods.isEmpty()) {
            return;
        }
        MetadataResourceLoader loader = new MetadataResourceLoader();
        try {
            FlavorHost.mountSandboxMods(plan, plan.mods, url -> {}, loader::addArchiveUrl);
            bootstrapResourceLoader = loader;
        } catch (IOException | RuntimeException e) {
            try {
                loader.close();
            } catch (IOException closeErr) {
                e.addSuppressed(closeErr);
            }
            throw e;
        }
    }

    private static final class MetadataResourceLoader extends URLClassLoader {

        MetadataResourceLoader() {
            super("SSOptimizer-MixinModMetadata", new URL[0], null);
        }

        void addArchiveUrl(URL url) {
            super.addURL(url);
        }

    }

    static void attachSandboxLoader(@Nullable URLClassLoader loader) {
        if (loader != null) {
            ACTIVE_SANDBOX_LOADERS.addIfAbsent(loader);
        }
    }

    static synchronized void releaseBootstrapModSources() {
        closeBootstrapLoader();
    }

    static byte @Nullable [] readModClassBytes(@Nullable String className) {
        if (!modMixinsRegistered || className == null || className.isEmpty()) {
            return null;
        }
        String entryName = className.replace('.', '/') + ".class";
        try (InputStream in = openModResource(entryName)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            LOG.warn("读取沙盒模组类字节码失败: {}", className, e);
            return null;
        }
    }

    static @Nullable InputStream openModResource(@Nullable String resourceName) {
        if (!modMixinsRegistered || resourceName == null || resourceName.isEmpty()) {
            return null;
        }
        for (URLClassLoader loader : ACTIVE_SANDBOX_LOADERS) {
            URL resource = loader.findResource(resourceName);
            if (resource != null) {
                return openStreamQuietly(resource, resourceName);
            }
        }
        synchronized (SandboxMixinSupport.class) {
            URLClassLoader bootstrap = bootstrapResourceLoader;
            if (bootstrap != null) {
                URL resource = bootstrap.findResource(resourceName);
                return openStreamQuietly(resource, resourceName);
            }
        }
        return null;
    }

    private static @Nullable InputStream openStreamQuietly(@Nullable URL resource, String resourceName) {
        if (resource == null) {
            return null;
        }
        try {
            return resource.openStream();
        } catch (IOException e) {
            LOG.warn("读取沙盒模组只读资源失败: {} @ {}", resourceName, resource, e);
            return null;
        }
    }

    private static void closeBootstrapLoader() {
        URLClassLoader old = bootstrapResourceLoader;
        bootstrapResourceLoader = null;
        if (old != null) {
            try {
                old.close();
            } catch (IOException e) {
                LOG.warn("关闭 Mixin 模组只读元数据加载器失败", e);
            }
        }
    }

}
