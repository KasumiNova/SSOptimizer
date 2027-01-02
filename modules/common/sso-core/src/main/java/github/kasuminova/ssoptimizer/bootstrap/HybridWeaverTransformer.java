package github.kasuminova.ssoptimizer.bootstrap;

import net.minecraft.launchwrapper.IClassTransformer;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * LaunchWrapper transformer 链上的 ASM 处理器分发器。
 * 全局处理器先于按类名匹配的处理器执行，同目标类的多个处理器按注册顺序依次执行；
 * 同类重入时直接返回原字节，避免类定义循环。
 */
public final class HybridWeaverTransformer implements IClassTransformer {

    private static final Logger LOGGER = Logger.getLogger(HybridWeaverTransformer.class);

    private static final Map<String, CopyOnWriteArrayList<AsmClassProcessor>> PROCESSORS = new ConcurrentHashMap<>();

    /**
     * 全局处理器必须自带廉价预过滤，避免逐类进行全量 ASM 解析。
     */
    private static final List<AsmClassProcessor> GLOBAL_PROCESSORS = new CopyOnWriteArrayList<>();

    private static final ThreadLocal<Set<String>> IN_FLIGHT = ThreadLocal.withInitial(HashSet::new);

    public HybridWeaverTransformer() {
    }

    public static void registerProcessor(final String className, final AsmClassProcessor processor) {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(processor, "processor");
        PROCESSORS.computeIfAbsent(normalizeClassName(className), key -> new CopyOnWriteArrayList<>())
                .add(processor);
    }

    public static void removeProcessor(final @Nullable String className) {
        if (className == null) {
            return;
        }
        PROCESSORS.remove(normalizeClassName(className));
    }

    public static void registerGlobalProcessor(final AsmClassProcessor processor) {
        Objects.requireNonNull(processor, "processor");
        GLOBAL_PROCESSORS.add(processor);
    }

    public static int getProcessorCount() {
        int count = GLOBAL_PROCESSORS.size();
        for (final List<AsmClassProcessor> chain : PROCESSORS.values()) {
            count += chain.size();
        }
        return count;
    }

    @Override
    public byte @Nullable [] transform(final @Nullable String name,
                                       final @Nullable String transformedName,
                                       final byte @Nullable [] basicClass) {
        if (basicClass == null) {
            return null;
        }

        final String className = transformedName != null ? transformedName : name;
        if (className == null) {
            return basicClass;
        }

        final String key = normalizeClassName(className);
        final List<AsmClassProcessor> chain = PROCESSORS.get(key);
        if ((chain == null || chain.isEmpty()) && GLOBAL_PROCESSORS.isEmpty()) {
            return basicClass;
        }

        final Set<String> inFlight = IN_FLIGHT.get();
        if (!inFlight.add(key)) {
            return basicClass;
        }
        try {
            byte[] current = basicClass;
            boolean processed = false;
            for (final AsmClassProcessor global : GLOBAL_PROCESSORS) {
                try {
                    final byte[] result = global.process(current);
                    if (result != null) {
                        current = result;
                        processed = true;
                    }
                } catch (final Throwable t) {
                    LOGGER.error("[SSOptimizer] Global ASM processor failed for " + className, t);
                }
            }
            if (chain != null) {
                for (final AsmClassProcessor processor : chain) {
                    try {
                        final byte[] result = processor.process(current);
                        if (result != null) {
                            current = result;
                            processed = true;
                        }
                    } catch (final Throwable t) {
                        LOGGER.error("[SSOptimizer] ASM processor failed for " + className, t);
                    }
                }
            }
            if (processed) {
                LOGGER.debug("[SSOptimizer] Processed class: " + className);
            }
            return current;
        } finally {
            inFlight.remove(key);
        }
    }

    private static String normalizeClassName(final String className) {
        return className.replace('.', '/');
    }

}
