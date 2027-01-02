package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.util.ResourceLoader;

public final class ResourceLoaderInstanceCache {

    private static volatile ResourceLoader instance;

    private ResourceLoaderInstanceCache() {
    }

    public static ResourceLoader get() {
        return instance;
    }

    public static void set(final ResourceLoader loader) {
        instance = loader;
    }

}
