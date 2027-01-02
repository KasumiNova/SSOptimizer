package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.mapper.Mapper;
import com.thoughtworks.xstream.mapper.MapperWrapper;
import github.kasuminova.ssoptimizer.common.save.xstream.XStreamCachingMapperState;
import org.jspecify.annotations.Nullable;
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

    @Shadow
    private transient Map realClassCache;

    @Unique
    private transient volatile @Nullable XStreamCachingMapperState ssoptimizer$cacheState;

    protected XStreamCachingMapperMixin(final Mapper wrapped) {
        super(wrapped);
    }

    @Unique
    private XStreamCachingMapperState ssoptimizer$ensureState() {
        XStreamCachingMapperState state = this.ssoptimizer$cacheState;
        if (state != null) {
            return state;
        }
        synchronized (this) {
            state = this.ssoptimizer$cacheState;
            if (state == null) {
                state = new XStreamCachingMapperState();
                this.ssoptimizer$cacheState = state;
            }
            return state;
        }
    }

    @Override
    public @Nullable String serializedClass(final @Nullable Class type) {
        final XStreamCachingMapperState state = ssoptimizer$ensureState();
        if (type == null) {
            if (state.isNullSerializedResolved()) {
                return state.getNullSerializedClass();
            }
            final String resolved = super.serializedClass(null);
            state.setNullSerializedClass(resolved);
            return resolved;
        }
        final String cached = state.getCached(type);
        if (cached != null) {
            return cached;
        }
        final String resolved = super.serializedClass(type);
        if (resolved == null) {
            return null;
        }
        state.putCached(type, resolved);
        return resolved;
    }

    @Inject(method = "flushCache", at = @At("HEAD"), remap = false)
    private void ssoptimizer$clearSerializedClassCache(final CallbackInfo ci) {
        ssoptimizer$ensureState().clear();
    }

    @Overwrite(remap = false)
    private Object readResolve() {
        this.realClassCache = new ConcurrentHashMap<>(XStreamCachingMapperState.INITIAL_CLASS_CACHE);
        this.ssoptimizer$cacheState = new XStreamCachingMapperState();
        return this;
    }

}
