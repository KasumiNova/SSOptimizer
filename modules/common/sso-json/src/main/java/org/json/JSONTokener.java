package org.json;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.Objects;

public class JSONTokener {

    // String 快速路径字段（非空时直接按索引读取，跳过 Reader 与锁开销）。
    final @Nullable String source;

    final int sourceLen;
    int       pos;

    // 外部 Reader 流式路径字段（仅在传入 Reader 构造时启用）。
    private final @Nullable Reader reader;

    private int     character;
    private boolean eof;
    private int     index;
    private int     line;
    private char    previous;
    private boolean usePrevious;

    public JSONTokener(final Reader reader) {
        this.source = null;
        this.sourceLen = 0;
        this.pos = 0;
        this.reader = reader.markSupported() ? reader : new BufferedReader(reader);
        this.eof = false;
        this.usePrevious = false;
        this.previous = 0;
        this.index = 0;
        this.character = 1;
        this.line = 1;
    }

    public JSONTokener(final @Nullable String s) {
        this.source = s == null ? "" : s;
        this.sourceLen = this.source.length();
        this.pos = 0;
        this.reader = null;
        this.eof = false;
        this.usePrevious = false;
        this.previous = 0;
        this.index = 0;
        this.character = 1;
        this.line = 1;
    }

    public void back() throws JSONException {
        if (this.usePrevious || this.index <= 0) {
            throw new JSONException("Stepping back two steps is not supported");
        }
        this.index -= 1;
        this.character -= 1;
        this.usePrevious = true;
        this.eof = false;
    }

    public static int dehexchar(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'A' && c <= 'F') {
            return c - ('A' - 10);
        }
        if (c >= 'a' && c <= 'f') {
            return c - ('a' - 10);
        }
        return -1;
    }

    public boolean end() {
        return this.eof && !this.usePrevious;
    }

    public boolean more() throws JSONException {
        next();
        if (end()) {
            return false;
        }
        back();
        return true;
    }

    public char next() throws JSONException {
        int c;
        if (this.usePrevious) {
            this.usePrevious = false;
            c = this.previous;
        } else if (this.source != null) {
            if (this.pos >= this.sourceLen) {
                this.eof = true;
                c = 0;
            } else {
                c = this.source.charAt(this.pos++);
            }
        } else {
            c = readFromReader();
            if (c <= 0) {
                this.eof = true;
                c = 0;
            }
        }
        this.index += 1;
        if (this.previous == '\r') {
            this.line += 1;
            this.character = c == '\n' ? 0 : 1;
        } else if (c == '\n') {
            this.line += 1;
            this.character = 0;
        } else {
            this.character += 1;
        }
        this.previous = (char) c;
        return this.previous;
    }

    private int readFromReader() throws JSONException {
        try {
            return Objects.requireNonNull(this.reader).read();
        } catch (final IOException exception) {
            throw new JSONException(exception);
        }
    }

    public char next(final char c) throws JSONException {
        final char n = next();
        if (n != c) {
            throw syntaxError("Expected '" + c + "' and instead saw '" + n + "'");
        }
        return n;
    }

    public String next(final int n) throws JSONException {
        if (n == 0) {
            return "";
        }
        final char[] chars = new char[n];
        int p = 0;
        while (p < n) {
            chars[p] = next();
            if (end()) {
                throw syntaxError("Substring bounds error");
            }
            p++;
        }
        return new String(chars);
    }

    public char nextClean() throws JSONException {
        if (this.source != null && !this.usePrevious) {
            final String s = this.source;
            final int len = this.sourceLen;
            int p = this.pos;
            while (p < len) {
                final char c = s.charAt(p++);
                this.index++;
                if (this.previous == '\r') {
                    this.line++;
                    this.character = c == '\n' ? 0 : 1;
                } else if (c == '\n') {
                    this.line++;
                    this.character = 0;
                } else {
                    this.character++;
                }
                this.previous = c;
                if (c > ' ') {
                    this.pos = p;
                    return c;
                }
            }
            this.pos = p;
            this.eof = true;
            this.index++;
            if (this.previous == '\r') {
                this.line++;
                this.character = 1;
            } else {
                this.character++;
            }
            this.previous = 0;
            return 0;
        }
        for (;;) {
            final char c = next();
            if (c == 0 || c > ' ') {
                return c;
            }
        }
    }

    public String nextString(final char quote) throws JSONException {
        if (this.source != null && !this.usePrevious) {
            return nextStringFromSource(this.source, quote);
        }
        final StringBuilder sb = new StringBuilder(32);
        for (;;) {
            char c = next();
            switch (c) {
                case 0, '\n', '\r' -> throw syntaxError("Unterminated string");
                case '\\' -> {
                    c = next();
                    switch (c) {
                        case 'b' -> sb.append('\b');
                        case 't' -> sb.append('\t');
                        case 'n' -> sb.append('\n');
                        case 'f' -> sb.append('\f');
                        case 'r' -> sb.append('\r');
                        case 'u' -> sb.append(parseHex4());
                        case '"', '\'', '\\', '/' -> sb.append(c);
                        default -> throw syntaxError("Illegal escape.");
                    }
                }
                default -> {
                    if (c == quote) {
                        return sb.toString();
                    }
                    sb.append(c);
                }
            }
        }
    }

    private String nextStringFromSource(final String s, final char quote) throws JSONException {
        final int len = this.sourceLen;
        final int start = this.pos;
        int p = start;
        while (p < len) {
            final char c = s.charAt(p);
            if (c == quote) {
                final int consumed = p - start + 1;
                this.pos = p + 1;
                this.index += consumed;
                this.character += consumed;
                this.previous = quote;
                return s.substring(start, p);
            }
            if (c == '\\' || c == '\n' || c == '\r') {
                break;
            }
            p++;
        }
        if (p >= len) {
            final int consumed = p - start + 1;
            this.pos = len;
            this.eof = true;
            this.index += consumed;
            this.character += consumed;
            this.previous = 0;
            throw syntaxError("Unterminated string");
        }
        if (s.charAt(p) == '\n' || s.charAt(p) == '\r') {
            final int consumed = p - start;
            this.pos = p;
            this.index += consumed;
            this.character += consumed;
            this.previous = consumed > 0 ? s.charAt(p - 1) : this.previous;
            next();
            throw syntaxError("Unterminated string");
        }

        final StringBuilder sb = new StringBuilder(Math.max(32, (p - start) + 16));
        sb.append(s, start, p);
        final int prefixLen = p - start;
        this.pos = p;
        this.index += prefixLen;
        this.character += prefixLen;
        if (prefixLen > 0) {
            this.previous = s.charAt(p - 1);
        }
        for (;;) {
            char c = next();
            switch (c) {
                case 0, '\n', '\r' -> throw syntaxError("Unterminated string");
                case '\\' -> {
                    c = next();
                    switch (c) {
                        case 'b' -> sb.append('\b');
                        case 't' -> sb.append('\t');
                        case 'n' -> sb.append('\n');
                        case 'f' -> sb.append('\f');
                        case 'r' -> sb.append('\r');
                        case 'u' -> sb.append(parseHex4());
                        case '"', '\'', '\\', '/' -> sb.append(c);
                        default -> throw syntaxError("Illegal escape.");
                    }
                }
                default -> {
                    if (c == quote) {
                        return sb.toString();
                    }
                    sb.append(c);
                }
            }
        }
    }

    private char parseHex4() throws JSONException {
        final int d0 = dehexchar(next());
        final int d1 = dehexchar(next());
        final int d2 = dehexchar(next());
        final int d3 = dehexchar(next());
        if (d0 < 0 || d1 < 0 || d2 < 0 || d3 < 0) {
            throw syntaxError("Illegal escape.");
        }
        return (char) ((d0 << 12) | (d1 << 8) | (d2 << 4) | d3);
    }

    public String nextTo(final char delimiter) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        for (;;) {
            final char c = next();
            if (c == delimiter || c == 0 || c == '\n' || c == '\r') {
                if (c != 0) {
                    back();
                }
                return sb.toString().trim();
            }
            sb.append(c);
        }
    }

    public String nextTo(final String delimiters) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        for (;;) {
            final char c = next();
            if (delimiters.indexOf(c) >= 0 || c == 0 || c == '\n' || c == '\r') {
                if (c != 0) {
                    back();
                }
                return sb.toString().trim();
            }
            sb.append(c);
        }
    }

    public Object nextValue() throws JSONException {
        char c = nextClean();
        switch (c) {
            case '"', '\'' -> {
                return nextString(c);
            }
            case '{' -> {
                back();
                return new JSONObject(this);
            }
            case '[', '(' -> {
                back();
                return new JSONArray(this);
            }
            default -> {
                final StringBuilder sb = new StringBuilder();
                while (c >= ' ' && ",:]}/\\\"[{;=#".indexOf(c) < 0) {
                    sb.append(c);
                    c = next();
                }
                back();
                final String s = sb.toString().trim();
                if (s.isEmpty()) {
                    throw syntaxError("Missing value");
                }
                return FastJsonParser.parsePrimitiveSlice(s, 0, s.length());
            }
        }
    }

    public char skipTo(final char to) throws JSONException {
        if (this.source != null) {
            final int startPos = this.pos;
            final int startIndex = this.index;
            final int startCharacter = this.character;
            final int startLine = this.line;
            final char startPrev = this.previous;
            final boolean startUsePrev = this.usePrevious;
            final boolean startEof = this.eof;
            char c;
            do {
                c = next();
                if (c == 0) {
                    this.pos = startPos;
                    this.index = startIndex;
                    this.character = startCharacter;
                    this.line = startLine;
                    this.previous = startPrev;
                    this.usePrevious = startUsePrev;
                    this.eof = startEof;
                    return c;
                }
            } while (c != to);
            back();
            return c;
        }
        char c;
        try {
            final int startIndex = this.index;
            final int startCharacter = this.character;
            final int startLine = this.line;
            final char startPrev = this.previous;
            final boolean startUsePrev = this.usePrevious;
            final boolean startEof = this.eof;
            final Reader stream = Objects.requireNonNull(this.reader);
            stream.mark(1_000_000);
            do {
                c = next();
                if (c == 0) {
                    stream.reset();
                    this.index = startIndex;
                    this.character = startCharacter;
                    this.line = startLine;
                    this.previous = startPrev;
                    this.usePrevious = startUsePrev;
                    this.eof = startEof;
                    return c;
                }
            } while (c != to);
        } catch (final IOException exc) {
            throw new JSONException(exc);
        }
        back();
        return c;
    }

    public JSONException syntaxError(final String message) {
        return new JSONException(message + toString());
    }

    @Override
    public String toString() {
        return " at " + this.index + " [character " + this.character + " line " + this.line + "]";
    }

    boolean isStringFastPathAtStart() {
        return this.source != null && !this.usePrevious && this.pos == 0;
    }

}
