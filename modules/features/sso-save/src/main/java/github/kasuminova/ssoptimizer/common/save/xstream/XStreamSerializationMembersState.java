package github.kasuminova.ssoptimizer.common.save.xstream;

import java.lang.invoke.MethodHandle;
import java.util.concurrent.ConcurrentHashMap;

public final class XStreamSerializationMembersState {

    public final ConcurrentHashMap<Class<?>, MethodHandle> readResolveHandles  = new ConcurrentHashMap<>();
    public final ConcurrentHashMap<Class<?>, MethodHandle> writeReplaceHandles = new ConcurrentHashMap<>();

}
