package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.reflection.PureJavaReflectionProvider;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

public final class XStreamReflectionConverterState {

    public final ConcurrentHashMap<Class<?>, XStreamClassUnmarshalPlan> unmarshalPlans = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<Class<?>, XStreamMarshalPlan>        marshalPlans   = new ConcurrentHashMap<>();

    public final ConcurrentHashMap<Class<?>, String> serializedClassCache = new ConcurrentHashMap<>();

    private volatile @Nullable PureJavaReflectionProvider pureJavaReflectionProvider;

    public PureJavaReflectionProvider pureJavaReflectionProvider() {
        PureJavaReflectionProvider provider = this.pureJavaReflectionProvider;
        if (provider == null) {
            provider = new PureJavaReflectionProvider();
            this.pureJavaReflectionProvider = provider;
        }
        return provider;
    }

    public void clearCaches() {
        this.unmarshalPlans.clear();
        this.marshalPlans.clear();
        this.serializedClassCache.clear();
    }

}
