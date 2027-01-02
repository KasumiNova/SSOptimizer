package github.kasuminova.ssoptimizer.util.mod;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * 系统加载域共享的类来源索引，供宿主登记实际读取的类，供录制器导出唯一归属。
 */
public final class ModClassIndex {

    /**
     * 独立宿主与游戏端使用的同一个进程级索引。
     */
    public static final ModClassIndex SHARED = new ModClassIndex();

    private final ConcurrentHashMap<String, Owner> entries = new ConcurrentHashMap<>();

    /**
     * 只共享模组标识和展示名，不保存加载器、归档路径或类对象。
     */
    public record Owner(String id, String name) {

        /**
         * 非模组类及来源冲突的类都阻止后续按同名类归属。
         */
        public static final Owner UNKNOWN = new Owner("", "");

        public Owner {
            Objects.requireNonNull(id);
            Objects.requireNonNull(name);
        }

        /**
         * 同名类被多个来源读取时永久撤销归属，包括与游戏类冲突的情况。
         */
        public Owner merge(final Owner other) {
            return equals(other) ? this : UNKNOWN;
        }

    }

    /**
     * 由并发的归档读取线程传入运行时 .class 资源名。
     */
    public void record(final String resource, final Owner owner) {
        entries.merge(resource, owner, Owner::merge);
    }

    /**
     * 在 JFR Chunk 边界增量导出唯一归属。exported 由调用者按 Chunk 持有，记录已经写出的资源名。
     * 如果同名类在录制中出现来源冲突，则恰好发送一次空归属，撤销先前声明。
     */
    public void forEachChange(final Set<String> exported, final BiConsumer<String, Owner> consumer) {
        entries.forEach((resource, owner) -> {
            final boolean changed = owner.id().isEmpty() ? exported.remove(resource) : exported.add(resource);
            if (changed) {
                consumer.accept(resource.substring(0, resource.length() - ".class".length()), owner);
            }
        });
    }

}
