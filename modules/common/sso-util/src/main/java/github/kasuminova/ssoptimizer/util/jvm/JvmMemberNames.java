package github.kasuminova.ssoptimizer.util.jvm;

import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * JVM 成员名合法性判定与规范化编码工具，无状态且线程安全。
 * 非法成员名统一编码为 {@code "$sso$" + sha256Hex(name)}，保证重映射与 obf 规范化命名一致。
 */
public final class JvmMemberNames {

    private static final String SANITIZED_PREFIX = "$sso$";

    private JvmMemberNames() {
    }

    /**
     * 判断给定字段名或方法名是否包含 JVM 规范禁止的字符。
     * 方法位置允许 {@code <init>} 与 {@code <clinit>}。
     */
    public static boolean isInvalid(final @Nullable String name, final boolean method) {
        if (name == null || name.isEmpty()) {
            return true;
        }
        if (method && ("<init>".equals(name) || "<clinit>".equals(name))) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            final char c = name.charAt(i);
            if (c == '.' || c == ';' || c == '[' || c == '/' || (method && (c == '<' || c == '>'))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将成员名规范化为合法 JVM 标识符；合法名称原样返回，非法名称返回 {@code "$sso$" + sha256Hex(name)}。
     */
    public static String sanitize(final String name, final boolean method) {
        Objects.requireNonNull(name, "name");
        if (!isInvalid(name, method)) {
            return name;
        }
        return SANITIZED_PREFIX + Digests.sha256Hex(name);
    }

}
