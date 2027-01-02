package org.json;

import github.kasuminova.ssoptimizer.util.collection.StringMap;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * 面向 {@link String} 的单遍零锁 JSON 解析引擎，完整兼容 2010 版 {@code org.json} 的宽容语法，
 * 并可选在同一次扫描中直接跳过 {@code #} 行注释。
 */
final class FastJsonParser {

    private static final int KEY_CACHE_SIZE     = 1024;
    private static final int KEY_CACHE_MASK     = KEY_CACHE_SIZE - 1;
    private static final int MAX_CACHED_KEY_LEN = 32;

    private static final ThreadLocal<@Nullable String[]> KEY_CACHE = ThreadLocal.withInitial(() -> new String[KEY_CACHE_SIZE]);

    private static final ThreadLocal<char[]> ESCAPE_BUF = ThreadLocal.withInitial(() -> new char[128]);

    // 查表判断无引号值终止字符：c < ' ' 或属于 ",:]}/\\\"[{;=#"
    private static final boolean[] UNQUOTED_STOP = new boolean[128];

    static {
        for (int i = 0; i < ' '; i++) {
            UNQUOTED_STOP[i] = true;
        }
        final String stops = ",:]}/\\\"[{;=#";
        for (int i = 0; i < stops.length(); i++) {
            UNQUOTED_STOP[stops.charAt(i)] = true;
        }
    }

    private final String  text;
    private final int     len;
    private final boolean stripHashComments;

    private final @Nullable String[] keyCache;

    private char[] escapeBuf;
    private int    pos;

    private FastJsonParser(final String text, final boolean stripHashComments) {
        this.text = text;
        this.len = text.length();
        this.stripHashComments = stripHashComments;
        this.keyCache = KEY_CACHE.get();
        this.escapeBuf = ESCAPE_BUF.get();
    }

    static StringMap<Object> parseObject(final String text, final boolean stripHashComments) throws JSONException {
        final FastJsonParser parser = new FastJsonParser(text, stripHashComments);
        return parser.parseRootObject();
    }

    static JSONArray parseArray(final String text, final boolean stripHashComments) throws JSONException {
        final FastJsonParser parser = new FastJsonParser(text, stripHashComments);
        return parser.parseRootArray();
    }

    private StringMap<Object> parseRootObject() throws JSONException {
        final char c = nextClean();
        if (c != '{') {
            throw syntaxError("A JSONObject text must begin with '{'");
        }
        return parseObjectBody();
    }

    private JSONArray parseRootArray() throws JSONException {
        final char c = nextClean();
        final char closeChar;
        if (c == '[') {
            closeChar = ']';
        } else if (c == '(') {
            closeChar = ')';
        } else {
            throw syntaxError("A JSONArray text must start with '['");
        }
        return parseArrayBody(closeChar);
    }

    private StringMap<Object> parseObjectBody() throws JSONException {
        final StringMap<Object> map = new StringMap<>();
        for (;;) {
            final char c = nextClean();
            switch (c) {
                case 0 -> throw syntaxError("A JSONObject text must end with '}'");
                case '}' -> {
                    return map;
                }
                default -> {
                    pos--;
                    final String key = parseKey();
                    final char sep = nextClean();
                    if (sep == '=') {
                        if (pos < len && text.charAt(pos) == '>') {
                            pos++;
                        }
                    } else if (sep != ':') {
                        throw syntaxError("Expected a ':' after a key");
                    }

                    final Object value = parseValue();
                    if (key == null) {
                        throw new JSONException("Null key.");
                    }
                    if (map.containsKey(key)) {
                        throw new JSONException("Duplicate key \"" + key + "\"");
                    }
                    if (value != null) {
                        JSONObject.testValidity(value);
                        map.put(key, value);
                    }

                    final char next = nextClean();
                    switch (next) {
                        case ';', ',' -> {
                            if (nextClean() == '}') {
                                return map;
                            }
                            pos--;
                        }
                        case '}' -> {
                            return map;
                        }
                        default -> throw syntaxError("Expected a ',' or '}'");
                    }
                }
            }
        }
    }

    private JSONArray parseArrayBody(final char closeChar) throws JSONException {
        final JSONArray array = new JSONArray();
        if (nextClean() == closeChar) {
            return array;
        }
        pos--;
        for (;;) {
            if (nextClean() == ',') {
                pos--;
                array.appendRaw(JSONObject.NULL);
            } else {
                pos--;
                array.appendRaw(parseValue());
            }
            final char sep = nextClean();
            switch (sep) {
                case ';', ',' -> {
                    if (nextClean() == closeChar) {
                        return array;
                    }
                    pos--;
                }
                case ']', ')' -> {
                    if (closeChar != sep) {
                        throw syntaxError("Expected a '" + closeChar + "'");
                    }
                    return array;
                }
                default -> throw syntaxError("Expected a ',' or ']'");
            }
        }
    }

    private String parseKey() throws JSONException {
        final char c = nextClean();
        if (c == '"' || c == '\'') {
            return parseString(c, true);
        }
        pos--;
        final Object raw = parseValue();
        return raw.toString();
    }

    private Object parseValue() throws JSONException {
        final char c = nextClean();
        return switch (c) {
            case '"', '\'' -> parseString(c, false);
            case '{' -> new JSONObject(parseObjectBody());
            case '[' -> parseArrayBody(']');
            case '(' -> parseArrayBody(')');
            default -> parseUnquoted(c);
        };
    }

    private String parseString(final char quote, final boolean cacheKey) throws JSONException {
        final String s = this.text;
        final int limit = this.len;
        final int start = this.pos;
        int p = start;
        int hash = 0;
        final boolean tryCache = cacheKey;

        while (p < limit) {
            final char c = s.charAt(p);
            if (c == quote) {
                this.pos = p + 1;
                final int strLen = p - start;
                if (strLen == 0) {
                    return "";
                }
                if (tryCache && strLen <= MAX_CACHED_KEY_LEN) {
                    return internCachedKey(s, start, strLen, hash);
                }
                return s.substring(start, p);
            }
            if (c == '\\' || c == '\n' || c == '\r') {
                break;
            }
            if (tryCache) {
                hash = 31 * hash + c;
            }
            p++;
        }

        if (p >= limit) {
            this.pos = limit;
            throw syntaxError("Unterminated string");
        }
        final char stop = s.charAt(p);
        if (stop == '\n' || stop == '\r') {
            this.pos = p + 1;
            throw syntaxError("Unterminated string");
        }

        // 含转义字符：拷贝已扫描前缀到复用缓冲后逐字符解码。
        int outLen = p - start;
        ensureEscapeBuf(outLen + 32);
        s.getChars(start, p, escapeBuf, 0);
        while (p < limit) {
            final char c = s.charAt(p++);
            if (c == quote) {
                this.pos = p;
                return new String(escapeBuf, 0, outLen);
            }
            if (c == '\n' || c == '\r') {
                this.pos = p;
                throw syntaxError("Unterminated string");
            }
            if (c == '\\') {
                if (p >= limit) {
                    this.pos = limit;
                    throw syntaxError("Unterminated string");
                }
                final char esc = s.charAt(p++);
                final char decoded = switch (esc) {
                    case 'b' -> '\b';
                    case 't' -> '\t';
                    case 'n' -> '\n';
                    case 'f' -> '\f';
                    case 'r' -> '\r';
                    case '"', '\'', '\\', '/' -> esc;
                    case 'u' -> {
                        if (p + 4 > limit) {
                            this.pos = limit;
                            throw syntaxError("Substring bounds error");
                        }
                        final int d0 = JSONTokener.dehexchar(s.charAt(p));
                        final int d1 = JSONTokener.dehexchar(s.charAt(p + 1));
                        final int d2 = JSONTokener.dehexchar(s.charAt(p + 2));
                        final int d3 = JSONTokener.dehexchar(s.charAt(p + 3));
                        if (d0 < 0 || d1 < 0 || d2 < 0 || d3 < 0) {
                            this.pos = p + 4;
                            throw syntaxError("Illegal escape.");
                        }
                        p += 4;
                        yield (char) ((d0 << 12) | (d1 << 8) | (d2 << 4) | d3);
                    }
                    default -> {
                        this.pos = p;
                        throw syntaxError("Illegal escape.");
                    }
                };
                ensureEscapeBuf(outLen + 1);
                escapeBuf[outLen++] = decoded;
            } else {
                ensureEscapeBuf(outLen + 1);
                escapeBuf[outLen++] = c;
            }
        }
        this.pos = limit;
        throw syntaxError("Unterminated string");
    }

    private Object parseUnquoted(final char firstChar) throws JSONException {
        final String s = this.text;
        final int limit = this.len;
        final int start = this.pos - 1;
        if (firstChar == 0 || (firstChar < 128 && UNQUOTED_STOP[firstChar])) {
            this.pos = start;
            throw syntaxError("Missing value");
        }
        int p = this.pos;
        while (p < limit) {
            final char c = s.charAt(p);
            if (c < 128 && UNQUOTED_STOP[c]) {
                break;
            }
            p++;
        }
        this.pos = p;

        // 去除尾部空白（与 String.trim() 对 <= ' ' 的语义一致）。
        int end = p;
        while (end > start && s.charAt(end - 1) <= ' ') {
            end--;
        }
        if (end == start) {
            throw syntaxError("Missing value");
        }
        return parsePrimitiveSlice(s, start, end);
    }

    /**
     * 在零异常快速路径上等价复现 {@link JSONObject#stringToValue(String)} 语义。
     */
    static Object parsePrimitiveSlice(final String s, final int start, final int end) {
        final int length = end - start;
        if (length == 0) {
            return "";
        }
        final char c0 = s.charAt(start);
        if (length == 4) {
            if ((c0 == 't' || c0 == 'T') && s.regionMatches(true, start, "true", 0, 4)) {
                return Boolean.TRUE;
            }
            if ((c0 == 'n' || c0 == 'N') && s.regionMatches(true, start, "null", 0, 4)) {
                return JSONObject.NULL;
            }
        } else if (length == 5 && (c0 == 'f' || c0 == 'F') && s.regionMatches(true, start, "false", 0, 5)) {
            return Boolean.FALSE;
        }

        if ((c0 >= '0' && c0 <= '9') || c0 == '.' || c0 == '-' || c0 == '+') {
            final Object num = tryParseNumber(s, start, end, c0);
            if (num != null) {
                return num;
            }
        }
        return start == 0 && end == s.length() ? s : s.substring(start, end);
    }

    static @Nullable Object tryParseNumber(final String s, final int start, final int end, final char c0) {
        final int length = end - start;
        if (c0 == '0' && length > 2) {
            final char c1 = s.charAt(start + 1);
            if (c1 == 'x' || c1 == 'X') {
                final Integer hex = tryParseHexInt(s, start + 2, end);
                if (hex != null) {
                    return hex;
                }
            }
        }

        boolean hasFloatMarker = false;
        for (int i = start; i < end; i++) {
            final char ch = s.charAt(i);
            if (ch == '.' || ch == 'e' || ch == 'E') {
                hasFloatMarker = true;
                break;
            }
        }

        if (hasFloatMarker) {
            int trimmedEnd = end;
            while (trimmedEnd > start && s.charAt(trimmedEnd - 1) <= ' ') {
                trimmedEnd--;
            }
            final Double fast = tryParseSimpleDouble(s, start, trimmedEnd);
            if (fast != null) {
                return fast;
            }
            if (!looksLikeJavaDouble(s, start, trimmedEnd)) {
                return null;
            }
            final String slice = start == 0 && trimmedEnd == s.length() ? s : s.substring(start, trimmedEnd);
            try {
                return Double.valueOf(slice);
            } catch (final NumberFormatException ignored) {
                return null;
            }
        }

        return tryParseDecimalIntOrLong(s, start, end);
    }

    private static @Nullable Integer tryParseHexInt(final String s, final int start, final int end) {
        if (start >= end) {
            return null;
        }
        int p = start;
        boolean negative = false;
        final char first = s.charAt(p);
        if (first == '-') {
            negative = true;
            p++;
        } else if (first == '+') {
            p++;
        }
        if (p >= end) {
            return null;
        }
        // 严格对齐 Integer.parseInt(sub, 16) 的有符号 32 位边界。
        final int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        final int multmin = limit / 16;
        int result = 0;
        while (p < end) {
            final int digit = JSONTokener.dehexchar(s.charAt(p++));
            if (digit < 0 || result < multmin) {
                return null;
            }
            result *= 16;
            if (result < limit + digit) {
                return null;
            }
            result -= digit;
        }
        return negative ? Integer.valueOf(result) : Integer.valueOf(-result);
    }

    private static @Nullable Number tryParseDecimalIntOrLong(final String s, final int start, final int end) {
        int p = start;
        boolean negative = false;
        final char first = s.charAt(p);
        if (first == '-') {
            negative = true;
            p++;
        } else if (first == '+') {
            // 2010 年原版使用 new Long(String)，JDK 7+ 的 Long.parseLong 接受单个前导 '+'。
            p++;
        }
        if (p >= end) {
            return null;
        }
        final long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        final long multmin = limit / 10L;
        long result = 0L;
        while (p < end) {
            final int digit = s.charAt(p++) - '0';
            if (digit < 0 || digit > 9 || result < multmin) {
                return null;
            }
            result *= 10L;
            if (result < limit + digit) {
                return null;
            }
            result -= digit;
        }
        final long val = negative ? result : -result;
        if (val == (int) val) {
            return Integer.valueOf((int) val);
        }
        return Long.valueOf(val);
    }

    private static final double[] POW10 = {
            1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9,
            1e10, 1e11, 1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18
    };

    /**
     * 针对不超过 15 位有效数字且不含指数的常规十进制小数做精确快速解析（严格满足 IEEE-754 双精度精确舍入）。
     */
    static @Nullable Double tryParseSimpleDouble(final String s, final int start, final int end) {
        int p = start;
        boolean negative = false;
        final char first = s.charAt(p);
        if (first == '-') {
            negative = true;
            p++;
        } else if (first == '+') {
            p++;
        }
        if (p >= end) {
            return null;
        }
        long mantissa = 0L;
        int digits = 0;
        int fracDigits = 0;
        boolean seenDot = false;
        while (p < end) {
            final char ch = s.charAt(p++);
            if (ch >= '0' && ch <= '9') {
                final int d = ch - '0';
                if (mantissa != 0L || d != 0) {
                    digits++;
                    if (digits > 15) {
                        return null;
                    }
                    mantissa = mantissa * 10L + d;
                }
                if (seenDot) {
                    fracDigits++;
                }
            } else if (ch == '.' && !seenDot) {
                seenDot = true;
            } else {
                return null;
            }
        }
        if (digits == 0 && !seenDot) {
            return null;
        }
        // 单独的 "." 或 "-." 非合法数字。
        if (digits == 0) {
            // 仅当存在至少一个 '0' 时（例如 "0.0"、".0"）才有效。
            boolean hasZero = false;
            for (int i = start; i < end; i++) {
                if (s.charAt(i) == '0') {
                    hasZero = true;
                    break;
                }
            }
            if (!hasZero) {
                return null;
            }
            return negative ? Double.valueOf(-0.0d) : Double.valueOf(0.0d);
        }
        if (fracDigits >= POW10.length) {
            return null;
        }
        final double absVal = fracDigits == 0 ? (double) mantissa : ((double) mantissa) / POW10[fracDigits];
        return Double.valueOf(negative ? -absVal : absVal);
    }

    private static boolean looksLikeJavaDouble(final String s, final int start, final int end) {
        boolean hasDigit = false;
        for (int i = start; i < end; i++) {
            final char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
            } else if ((c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')) {
                hasDigit = true;
            } else if (c != '.' && c != '-' && c != '+' && c != 'x' && c != 'X' && c != 'p' && c != 'P') {
                return false;
            }
        }
        return hasDigit;
    }

    private char nextClean() {
        final String s = this.text;
        final int limit = this.len;
        int p = this.pos;
        if (!stripHashComments) {
            while (p < limit) {
                final char c = s.charAt(p++);
                if (c > ' ') {
                    this.pos = p;
                    return c;
                }
            }
            this.pos = limit;
            return 0;
        }
        while (p < limit) {
            final char c = s.charAt(p++);
            if (c <= ' ') {
                continue;
            }
            if (c == '#') {
                while (p < limit) {
                    final char cc = s.charAt(p++);
                    if (cc == '\n' || cc == '\r') {
                        break;
                    }
                }
                continue;
            }
            this.pos = p;
            return c;
        }
        this.pos = limit;
        return 0;
    }

    private String internCachedKey(final String s, final int start, final int length, final int hash) {
        final int slot = (hash ^ (hash >>> 10)) & KEY_CACHE_MASK;
        final String cached = keyCache[slot];
        if (cached != null && cached.length() == length && cached.hashCode() == hash
                && s.regionMatches(start, cached, 0, length)) {
            return cached;
        }
        final String created = s.substring(start, start + length);
        keyCache[slot] = created;
        return created;
    }

    private void ensureEscapeBuf(final int required) {
        if (required <= escapeBuf.length) {
            return;
        }
        int next = escapeBuf.length << 1;
        while (next < required) {
            next <<= 1;
        }
        escapeBuf = Arrays.copyOf(escapeBuf, next);
        if (next <= 4096) {
            ESCAPE_BUF.set(escapeBuf);
        }
    }

    private JSONException syntaxError(final String message) {
        int line = 1;
        int col = 1;
        final int upto = Math.min(pos, len);
        for (int i = 0; i < upto; i++) {
            final char c = text.charAt(i);
            if (c == '\n') {
                line++;
                col = 1;
            } else {
                col++;
            }
        }
        return new JSONException(message + " at " + upto + " [character " + col + " line " + line + "]");
    }

}
