package github.kasuminova.ssoptimizer.util.io;

import org.jspecify.annotations.Nullable;

/**
 * 资源相对路径标准化工具，无状态且线程安全。
 * 将路径统一转换为正斜杠格式，去除所有前导 {@code /} 与 {@code ./}，并压缩多余的连续斜杠。
 */
public final class ResourcePaths {

    private ResourcePaths() {
    }

    /**
     * 标准化资源路径；输入为 {@code null} 或仅含前导斜杠与当前目录段时返回空字符串。
     */
    public static String normalize(final @Nullable String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        final int length = path.length();
        final StringBuilder out = new StringBuilder(length);
        boolean prevSlash = false;
        for (int i = 0; i < length; i++) {
            final char c = path.charAt(i);
            final char normalized = c == '\\' ? '/' : c;
            if (normalized == '/') {
                if (!prevSlash) {
                    out.append('/');
                    prevSlash = true;
                }
            } else {
                out.append(normalized);
                prevSlash = false;
            }
        }
        int start = 0;
        final int collapsedLen = out.length();
        while (start < collapsedLen) {
            if (out.charAt(start) == '/') {
                start++;
            } else if (start + 1 < collapsedLen && out.charAt(start) == '.' && out.charAt(start + 1) == '/') {
                start += 2;
            } else {
                break;
            }
        }
        if (start >= collapsedLen) {
            return "";
        }
        return start == 0 ? out.toString() : out.substring(start);
    }

    /**
     * 返回规范化路径是否以指定逻辑路径段结尾。
     */
    public static boolean endsWithSegment(final @Nullable String path, final @Nullable String segment) {
        if (segment == null || segment.isEmpty()) {
            return false;
        }
        final String normalized = normalize(path);
        return normalized.equals(segment) || normalized.endsWith('/' + segment);
    }

}
