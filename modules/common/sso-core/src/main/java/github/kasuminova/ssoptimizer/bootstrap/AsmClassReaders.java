package github.kasuminova.ssoptimizer.bootstrap;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 为读取开放模组类与 Janino 动态编译字节码提供统一的损坏调试属性容错。
 * Janino 等编译器可能向 LocalVariableTable 或 LineNumberTable 写入越界偏移，
 * JVM 加载时会忽略这些调试属性，但 ASM 未带 SKIP_DEBUG 解析时会抛出 IndexOutOfBoundsException。
 */
public final class AsmClassReaders {

    private static final Logger LOGGER = Logger.getLogger(AsmClassReaders.class);

    private AsmClassReaders() {
    }

    public static <T> T acceptSkippingCorruptDebug(final ClassReader reader,
                                                   final @Nullable String className,
                                                   final int parsingOptions,
                                                   final Supplier<T> stateFactory,
                                                   final Function<T, ? extends ClassVisitor> visitorFactory) {
        final T state = stateFactory.get();
        try {
            reader.accept(visitorFactory.apply(state), parsingOptions);
            return state;
        } catch (final IndexOutOfBoundsException ex) {
            if ((parsingOptions & ClassReader.SKIP_DEBUG) != 0) {
                throw ex;
            }
            final String resolvedName = className != null ? className : reader.getClassName();
            LOGGER.warn("[SSOptimizer] 类文件调试属性偏移越界，已改用 SKIP_DEBUG 重新解析: "
                    + resolvedName + " (" + ex.getMessage() + ")");
            final T retryState = stateFactory.get();
            reader.accept(visitorFactory.apply(retryState), parsingOptions | ClassReader.SKIP_DEBUG);
            return retryState;
        }
    }

    public static ClassNode readClassNode(final ClassReader reader,
                                          final @Nullable String className,
                                          final int parsingOptions) {
        return acceptSkippingCorruptDebug(
                reader,
                className,
                parsingOptions,
                () -> new ClassNode(Opcodes.ASM9),
                Function.identity()
        );
    }

}
