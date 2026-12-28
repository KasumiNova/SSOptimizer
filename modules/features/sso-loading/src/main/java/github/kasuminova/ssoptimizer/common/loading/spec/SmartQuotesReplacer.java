package github.kasuminova.ssoptimizer.common.loading.spec;

/**
 * 与原版 {@code SpecStore.replaceSmartQuotes} 语义等价的单遍字符替换实现：
 * 连续的 {@code \u201c/\u201d} 折叠为单个 {@code "}，连续的 {@code \u2018/\u2019/\ufffd} 折叠为单个 {@code '}。
 */
public final class SmartQuotesReplacer {
    private SmartQuotesReplacer() {
    }

    public static String replace(final String text) {
        final int len = text.length();
        int first = -1;
        for (int i = 0; i < len; i++) {
            final char c = text.charAt(i);
            if (c >= '\u2018' && (c <= '\u201d' || c == '\ufffd') && isSmartQuoteOrReplacement(c)) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return text;
        }

        final StringBuilder sb = new StringBuilder(len);
        sb.append(text, 0, first);
        int i = first;
        while (i < len) {
            final char c = text.charAt(i);
            if (isDoubleQuote(c)) {
                sb.append('"');
                i++;
                while (i < len && isDoubleQuote(text.charAt(i))) {
                    i++;
                }
            } else if (isSingleQuoteOrReplacement(c)) {
                sb.append('\'');
                i++;
                while (i < len && isSingleQuoteOrReplacement(text.charAt(i))) {
                    i++;
                }
            } else {
                final int runStart = i;
                i++;
                while (i < len) {
                    final char next = text.charAt(i);
                    if (next >= '\u2018' && (next <= '\u201d' || next == '\ufffd') && isSmartQuoteOrReplacement(next)) {
                        break;
                    }
                    i++;
                }
                sb.append(text, runStart, i);
            }
        }
        return sb.toString();
    }

    private static boolean isDoubleQuote(final char c) {
        return c == '\u201c' || c == '\u201d';
    }

    private static boolean isSingleQuoteOrReplacement(final char c) {
        return c == '\u2018' || c == '\u2019' || c == '\ufffd';
    }

    private static boolean isSmartQuoteOrReplacement(final char c) {
        return c == '\u201c' || c == '\u201d' || c == '\u2018' || c == '\u2019' || c == '\ufffd';
    }
}
