package github.kasuminova.ssoptimizer.common.runtime;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 有序字体链的字符串编解码器，使用 {@code |} 分隔并用 {@code \} 转义特殊字符。
 */
public final class FontChainCodec {

    private static final char SEPARATOR = '|';
    private static final char ESCAPE    = '\\';

    private FontChainCodec() {
    }

    public static List<String> decode(final @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        final String trimmed = raw.trim();
        if (FontChoice.DEFAULT_ID.equalsIgnoreCase(trimmed)) {
            return List.of();
        }
        final Set<String> unique = new LinkedHashSet<>();
        final StringBuilder token = new StringBuilder(trimmed.length());
        boolean escaping = false;
        for (int i = 0; i < trimmed.length(); i++) {
            final char c = trimmed.charAt(i);
            if (escaping) {
                if (c != ESCAPE && c != SEPARATOR) {
                    token.append(ESCAPE);
                }
                token.append(c);
                escaping = false;
                continue;
            }
            if (c == ESCAPE) {
                escaping = true;
                continue;
            }
            if (c == SEPARATOR) {
                addNormalizedEntry(unique, token);
                token.setLength(0);
                continue;
            }
            token.append(c);
        }
        if (escaping) {
            token.append(ESCAPE);
        }
        addNormalizedEntry(unique, token);
        return unique.isEmpty() ? List.of() : List.copyOf(unique);
    }

    public static String encode(final @Nullable List<? extends @Nullable String> fontIds) {
        if (fontIds == null || fontIds.isEmpty()) {
            return "";
        }
        final List<String> normalized = new ArrayList<>(fontIds.size());
        final Set<String> seen = new LinkedHashSet<>();
        for (final String entry : fontIds) {
            if (entry == null) {
                continue;
            }
            final String trimmed = entry.trim();
            if (trimmed.isEmpty() || FontChoice.DEFAULT_ID.equalsIgnoreCase(trimmed)) {
                continue;
            }
            if (seen.add(trimmed)) {
                normalized.add(trimmed);
            }
        }
        if (normalized.isEmpty()) {
            return "";
        }
        final StringBuilder out = new StringBuilder(normalized.size() * 32);
        for (int i = 0; i < normalized.size(); i++) {
            if (i > 0) {
                out.append(SEPARATOR);
            }
            final String id = normalized.get(i);
            for (int j = 0; j < id.length(); j++) {
                final char c = id.charAt(j);
                if (c == SEPARATOR || c == ESCAPE) {
                    out.append(ESCAPE);
                }
                out.append(c);
            }
        }
        return out.toString();
    }

    private static void addNormalizedEntry(final Set<String> target, final StringBuilder token) {
        final String value = token.toString().trim();
        if (!value.isEmpty() && !FontChoice.DEFAULT_ID.equalsIgnoreCase(value)) {
            target.add(value);
        }
    }

}
