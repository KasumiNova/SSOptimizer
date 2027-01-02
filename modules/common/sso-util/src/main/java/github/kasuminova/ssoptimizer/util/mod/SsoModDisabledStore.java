package github.kasuminova.ssoptimizer.util.mod;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 负责原子读写 {@code work/disabled-sso-mods.json}，记录用户手动禁用的 SSO 模组 ID。
 * 零第三方依赖，供启动器与游戏内设置面板共用。
 */
public final class SsoModDisabledStore {

    public static final String  DEFAULT_FILE_NAME = "disabled-sso-mods.json";
    private static final String KEY_DISABLED_MODS = "disabledMods";

    private SsoModDisabledStore() {
    }

    public static Set<String> read(final Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        if (!Files.isRegularFile(file)) {
            return Set.of();
        }
        final String content = Files.readString(file, StandardCharsets.UTF_8);
        return parseJson(content);
    }

    public static void write(final Path file, final Collection<String> disabledModIds) throws IOException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(disabledModIds, "disabledModIds");
        final String serialized = formatJson(disabledModIds);
        AtomicFileWriter.write(file, serialized, false);
    }

    static Set<String> parseJson(final String json) throws IOException {
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        final Parser parser = new Parser(json);
        parser.skipWhitespace();
        parser.expect('{');
        final Set<String> result = new LinkedHashSet<>();
        parser.skipWhitespace();
        if (parser.peek() == '}') {
            parser.advance();
            parser.skipWhitespace();
            if (!parser.isEnd()) {
                throw new IOException("disabled-sso-mods.json 顶层对象后存在多余内容，位置 " + parser.pos);
            }
            return Set.copyOf(result);
        }
        while (true) {
            parser.skipWhitespace();
            final String key = parser.readString();
            parser.skipWhitespace();
            parser.expect(':');
            parser.skipWhitespace();
            if (KEY_DISABLED_MODS.equals(key)) {
                parser.readStringArray(result);
            } else {
                parser.skipValue();
            }
            parser.skipWhitespace();
            final char next = parser.peek();
            if (next == ',') {
                parser.advance();
                continue;
            }
            if (next == '}') {
                parser.advance();
                break;
            }
            throw new IOException("disabled-sso-mods.json 语法错误，位置 " + parser.pos);
        }
        parser.skipWhitespace();
        if (!parser.isEnd()) {
            throw new IOException("disabled-sso-mods.json 顶层对象后存在多余内容，位置 " + parser.pos);
        }
        return Set.copyOf(result);
    }

    static String formatJson(final Collection<String> disabledModIds) {
        final Set<String> normalized = new LinkedHashSet<>();
        for (final String id : disabledModIds) {
            if (id != null && !id.isBlank()) {
                normalized.add(id.trim());
            }
        }
        final StringBuilder out = new StringBuilder(64 + normalized.size() * 24);
        out.append("{\n");
        out.append("  \"").append(KEY_DISABLED_MODS).append("\": [");
        if (!normalized.isEmpty()) {
            out.append('\n');
            int index = 0;
            for (final String id : normalized) {
                out.append("    \"");
                appendEscaped(out, id);
                out.append('"');
                if (++index < normalized.size()) {
                    out.append(',');
                }
                out.append('\n');
            }
            out.append("  ");
        }
        out.append("]\n");
        out.append("}\n");
        return out.toString();
    }

    private static void appendEscaped(final StringBuilder out, final String value) {
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
    }

    private static final class Parser {

        private final String input;
        private int          pos;

        private Parser(final String input) {
            this.input = input;
        }

        private boolean isEnd() {
            return pos >= input.length();
        }

        private char peek() throws IOException {
            if (pos >= input.length()) {
                throw new IOException("disabled-sso-mods.json 意外结束");
            }
            return input.charAt(pos);
        }

        private void advance() {
            pos++;
        }

        private void expect(final char expected) throws IOException {
            if (peek() != expected) {
                throw new IOException("disabled-sso-mods.json 期望字符 '" + expected + "'，位置 " + pos);
            }
            pos++;
        }

        private void skipWhitespace() {
            while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        private String readString() throws IOException {
            expect('"');
            final StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                final char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= input.length()) {
                        throw new IOException("disabled-sso-mods.json 转义序列不完整");
                    }
                    final char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > input.length()) {
                                throw new IOException("disabled-sso-mods.json Unicode 转义不完整");
                            }
                            final String hex = input.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (final NumberFormatException e) {
                                throw new IOException("disabled-sso-mods.json Unicode 转义非法: " + hex, e);
                            }
                        }
                        default -> throw new IOException("disabled-sso-mods.json 未知转义字符: \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IOException("disabled-sso-mods.json 字符串未闭合");
        }

        private void readStringArray(final Set<String> target) throws IOException {
            expect('[');
            skipWhitespace();
            if (peek() == ']') {
                advance();
                return;
            }
            while (true) {
                skipWhitespace();
                final String value = readString().trim();
                if (!value.isEmpty()) {
                    target.add(value);
                }
                skipWhitespace();
                final char next = peek();
                if (next == ',') {
                    advance();
                    continue;
                }
                if (next == ']') {
                    advance();
                    return;
                }
                throw new IOException("disabled-sso-mods.json 数组语法错误，位置 " + pos);
            }
        }

        private void skipValue() throws IOException {
            skipWhitespace();
            final char c = peek();
            switch (c) {
                case '"' -> readString();
                case '{' -> {
                    advance();
                    skipWhitespace();
                    if (peek() == '}') {
                        advance();
                        return;
                    }
                    while (true) {
                        skipWhitespace();
                        readString();
                        skipWhitespace();
                        expect(':');
                        skipValue();
                        skipWhitespace();
                        final char next = peek();
                        if (next == ',') {
                            advance();
                        } else if (next == '}') {
                            advance();
                            return;
                        } else {
                            throw new IOException("disabled-sso-mods.json 对象语法错误，位置 " + pos);
                        }
                    }
                }
                case '[' -> {
                    advance();
                    skipWhitespace();
                    if (peek() == ']') {
                        advance();
                        return;
                    }
                    while (true) {
                        skipValue();
                        skipWhitespace();
                        final char next = peek();
                        if (next == ',') {
                            advance();
                        } else if (next == ']') {
                            advance();
                            return;
                        } else {
                            throw new IOException("disabled-sso-mods.json 数组语法错误，位置 " + pos);
                        }
                    }
                }
                default -> {
                    final int start = pos;
                    while (pos < input.length()) {
                        final char cur = input.charAt(pos);
                        if (cur == ',' || cur == '}' || cur == ']' || Character.isWhitespace(cur)) {
                            break;
                        }
                        pos++;
                    }
                    final String literal = input.substring(start, pos);
                    if (!isValidJsonPrimitive(literal)) {
                        throw new IOException("disabled-sso-mods.json 字面量非法: " + literal);
                    }
                }
            }
        }

        private static boolean isValidJsonPrimitive(final String literal) {
            if ("true".equals(literal) || "false".equals(literal) || "null".equals(literal)) {
                return true;
            }
            if (literal.isEmpty()) {
                return false;
            }
            try {
                Double.parseDouble(literal);
                return !literal.equalsIgnoreCase("NaN") && !literal.equalsIgnoreCase("Infinity")
                        && !literal.equalsIgnoreCase("-Infinity");
            } catch (final NumberFormatException e) {
                return false;
            }
        }

    }

}
