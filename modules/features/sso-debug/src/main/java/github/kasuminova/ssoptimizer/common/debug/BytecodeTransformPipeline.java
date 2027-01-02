package github.kasuminova.ssoptimizer.common.debug;

import org.jspecify.annotations.Nullable;

/**
 * 热重载类重定义时的字节码变换回调。
 * 输入为 JVM 内部类名（以 {@code /} 分隔）与待重定义的类字节，返回变换后的类字节；
 * 返回 {@code null} 或与输入内容一致的字节数组表示无需修改。
 */
@FunctionalInterface
public interface BytecodeTransformPipeline { byte @Nullable [] transform(String internalName, byte[] classBytes); }
