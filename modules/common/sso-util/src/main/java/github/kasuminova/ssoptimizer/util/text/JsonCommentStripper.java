package github.kasuminova.ssoptimizer.util.text;

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * JSON 文本预处理与转义工具，无状态且线程安全。
 */
public final class JsonCommentStripper {

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private JsonCommentStripper() {
    }

    /**
     * 剥离文本中的 {@code #} 行注释并将换行统一为 {@code \n}。
     * 为兼容游戏原有配置解析行为，换行会同时重置注释与字符串状态。
     */
    public static String strip(final String text) {
        Objects.requireNonNull(text, "text");
        final StringBuilder result = new StringBuilder(text.length());
        boolean inComment = false;
        boolean inString = false;

        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '"') {
                inString = !inString;
            }

            if (c == '\n' || c == '\r') {
                inComment = false;
                inString = false;
                if (c == '\n') {
                    result.append('\n');
                }
            } else if (c == '#' && !inString) {
                inComment = true;
            } else if (!inComment) {
                result.append(c);
            }
        }

        return result.toString();
    }

    /**
     * 清除文本中的 {@code #}、{@code //} 行注释，{@code /* ... *\/} 块注释，以及紧邻 {@code ]} 或 {@code }} 前的尾逗号。
     * 保留原有行数结构与单/双引号字符串内的转义内容，供宽松 JSON 解析器复用。
     */
    public static String stripCommentsAndTrailingCommas(final String text) {
        Objects.requireNonNull(text, "text");
        final char[] chars = text.toCharArray();
        char quote = 0;
        int last = -1;
        for (int i = 0; i < chars.length; i++) {
            final char c = chars[i];
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                    last = i;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (Character.isWhitespace(c)) {
                continue;
            }
            final char next = i + 1 < chars.length ? chars[i + 1] : 0;
            if (c == '#' || (c == '/' && next == '/')) {
                while (i < chars.length && chars[i] != '\n' && chars[i] != '\r') {
                    chars[i++] = ' ';
                }
                i--;
                continue;
            }
            if (c == '/' && next == '*') {
                final int end = text.indexOf("*/", i + 2);
                final int limit = end < 0 ? chars.length - 1 : end + 1;
                for (; i <= limit; i++) {
                    if (chars[i] != '\r' && chars[i] != '\n') {
                        chars[i] = ' ';
                    }
                }
                i--;
                continue;
            }
            if ((c == ']' || c == '}') && last >= 0 && chars[last] == ',') {
                chars[last] = ' ';
            }
            last = i;
        }
        return new String(chars);
    }

    /**
     * 对 JSON 字符串字面量内容进行转义（不含外侧双引号）；{@code null} 返回空字符串。
     */
    public static String escapeJsonString(final @Nullable String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }

        final StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            switch (ch) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        escaped.append("\\u00")
                                .append(HEX_DIGITS[(ch >>> 4) & 0xF])
                                .append(HEX_DIGITS[ch & 0xF]);
                    } else {
                        escaped.append(ch);
                    }
                }
            }
        }
        return escaped.toString();
    }

}
