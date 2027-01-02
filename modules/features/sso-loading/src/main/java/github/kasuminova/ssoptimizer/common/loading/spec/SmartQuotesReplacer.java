package github.kasuminova.ssoptimizer.common.loading.spec;

/**
 * 与原版 {@code SpecStore.replaceSmartQuotes} 语义等价的单遍字符替换实现：
 * 连续的 {@code \u201c/\u201d} 折叠为单个 {@code "}，连续的 {@code \u2018/\u2019/\ufffd} 折叠为单个 {@code '}。
 */
public final class SmartQuotesReplacer {

    private static final int INITIAL_SCRATCH_CHARS    = 256;
    private static final int MAX_POOLED_SCRATCH_CHARS = 65_536;

    private static final ThreadLocal<char[]> SCRATCH = ThreadLocal.withInitial(() -> new char[INITIAL_SCRATCH_CHARS]);

    private SmartQuotesReplacer() {
    }

    public static String replace(final String text) {
        final int len = text.length();
        if (len == 0) {
            return text;
        }

        // 冷启动期 C2 尚未内联 String.charAt，使用 char[] 裸索引避免 UTF-16 文本逐字符触发方法调用。
        final char[] buf = borrowBuffer(len);
        text.getChars(0, len, buf, 0);

        int first = -1;
        for (int i = 0; i < len; i++) {
            final char c = buf[i];
            if (c >= '\u2018' && (c <= '\u201d' || c == '\ufffd')
                    && (c == '\u201c' || c == '\u201d' || c == '\u2018' || c == '\u2019' || c == '\ufffd')) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return text;
        }

        int write = first;
        int i = first;
        while (i < len) {
            final char c = buf[i];
            if (c == '\u201c' || c == '\u201d') {
                buf[write++] = '"';
                i++;
                while (i < len && (buf[i] == '\u201c' || buf[i] == '\u201d')) {
                    i++;
                }
            } else if (c == '\u2018' || c == '\u2019' || c == '\ufffd') {
                buf[write++] = '\'';
                i++;
                while (i < len && (buf[i] == '\u2018' || buf[i] == '\u2019' || buf[i] == '\ufffd')) {
                    i++;
                }
            } else {
                buf[write++] = c;
                i++;
            }
        }
        return new String(buf, 0, write);
    }

    private static char[] borrowBuffer(final int len) {
        if (len > MAX_POOLED_SCRATCH_CHARS) {
            return new char[len];
        }
        char[] buf = SCRATCH.get();
        if (buf.length < len) {
            int next = buf.length;
            while (next < len) {
                next <<= 1;
            }
            buf = new char[Math.min(next, MAX_POOLED_SCRATCH_CHARS)];
            SCRATCH.set(buf);
        }
        return buf;
    }

}
