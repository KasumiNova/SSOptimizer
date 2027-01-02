package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.util.ResourceLoader;
import org.jspecify.annotations.Nullable;

public final class ResourceLoaderInstanceCache {

    private static volatile @Nullable ResourceLoader instance;

    private ResourceLoaderInstanceCache() {
    }

    public static @Nullable ResourceLoader get() {
        return instance;
    }

    public static void set(final ResourceLoader loader) {
        instance = loader;
    }

}
