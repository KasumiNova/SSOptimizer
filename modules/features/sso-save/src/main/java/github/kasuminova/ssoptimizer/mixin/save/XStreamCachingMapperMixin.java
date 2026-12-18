package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.mapper.Mapper;
import com.thoughtworks.xstream.mapper.MapperWrapper;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Mixin(targets = "com.thoughtworks.xstream.mapper.CachingMapper")
public abstract class XStreamCachingMapperMixin extends MapperWrapper {
    @Unique
    private static final int SSOPTIMIZER_INITIAL_CLASS_CACHE = 128;

    @Shadow
    private transient Map realClassCache;

    @Unique
    private transient volatile Reference2ObjectOpenHashMap<Class<?>, String> ssoptimizer$serializedClassCache;

    @Unique
    private transient volatile String ssoptimizer$nullSerializedClass;

    @Unique
    private transient volatile boolean ssoptimizer$nullSerializedResolved;

    protected XStreamCachingMapperMixin(final Mapper wrapped) {
        super(wrapped);
    }

    @Override
    public String serializedClass(final Class type) {
        if (type == null) {
            if (ssoptimizer$nullSerializedResolved) {
                return ssoptimizer$nullSerializedClass;
            }
            final String resolved = super.serializedClass(null);
            ssoptimizer$nullSerializedClass = resolved;
            ssoptimizer$nullSerializedResolved = true;
            return resolved;
        }
        Reference2ObjectOpenHashMap<Class<?>, String> snapshot = ssoptimizer$serializedClassCache;
        if (snapshot != null) {
            final String cached = snapshot.get(type);
            if (cached != null) {
                return cached;
            }
        }
        final String resolved = super.serializedClass(type);
        if (resolved == null) {
            return null;
        }
        synchronized (this) {
            snapshot = ssoptimizer$serializedClassCache;
            final Reference2ObjectOpenHashMap<Class<?>, String> updated = snapshot == null
                    ? new Reference2ObjectOpenHashMap<>(SSOPTIMIZER_INITIAL_CLASS_CACHE, 0.5f)
                    : snapshot.clone();
            updated.put(type, resolved);
            ssoptimizer$serializedClassCache = updated;
        }
        return resolved;
    }

    @Inject(method = "flushCache", at = @At("HEAD"), remap = false)
    private void ssoptimizer$clearSerializedClassCache(final CallbackInfo ci) {
        synchronized (this) {
            ssoptimizer$serializedClassCache = new Reference2ObjectOpenHashMap<>(SSOPTIMIZER_INITIAL_CLASS_CACHE, 0.5f);
            ssoptimizer$nullSerializedResolved = false;
            ssoptimizer$nullSerializedClass = null;
        }
    }

    @Overwrite(remap = false)
    private Object readResolve() {
        this.realClassCache = new ConcurrentHashMap<>(SSOPTIMIZER_INITIAL_CLASS_CACHE);
        this.ssoptimizer$serializedClassCache =
                new Reference2ObjectOpenHashMap<>(SSOPTIMIZER_INITIAL_CLASS_CACHE, 0.5f);
        this.ssoptimizer$nullSerializedResolved = false;
        this.ssoptimizer$nullSerializedClass = null;
        return this;
    }
}
