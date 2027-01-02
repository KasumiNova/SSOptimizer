package github.kasuminova.ssoptimizer.common.save.xstream;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

public final class XStreamMemberStoreState {

    private final ConcurrentHashMap<String, Object> nullClassStore = new ConcurrentHashMap<>();

    public @Nullable Object getNullClassMember(final String member) {
        return this.nullClassStore.get(member);
    }

    public @Nullable Object putNullClassMember(final String member, final Object value) {
        return this.nullClassStore.put(member, value);
    }

}
