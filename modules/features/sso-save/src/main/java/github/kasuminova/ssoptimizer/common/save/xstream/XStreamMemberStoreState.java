package github.kasuminova.ssoptimizer.common.save.xstream;

import java.util.concurrent.ConcurrentHashMap;

public final class XStreamMemberStoreState {

    private final ConcurrentHashMap<String, Object> nullClassStore = new ConcurrentHashMap<>();

    public Object getNullClassMember(final String member) {
        return this.nullClassStore.get(member);
    }

    public Object putNullClassMember(final String member, final Object value) {
        return this.nullClassStore.put(member, value);
    }

}
