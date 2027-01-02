package github.kasuminova.ssoptimizer.util.mod;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 解析并比较 Starsector 模组版本号及版本范围约束。
 * 支持常见点分数字版本（如 {@code 1.12.2}）、带后缀版本（如 {@code 0.98a-RC8}、{@code 0.3.6-beta1}）
 * 以及空格或逗号分隔的比较约束（如 {@code >=1.10.0 <2.0.0}、{@code 1.12.x}、{@code *}）。
 */
public final class ModVersion implements Comparable<ModVersion> {

    private final String        raw;
    private final List<Segment> segments;

    private ModVersion(final String raw, final List<Segment> segments) {
        this.raw = raw;
        this.segments = segments;
    }

    public static @Nullable ModVersion parseOrNull(final @Nullable String raw) {
        if (raw == null) {
            return null;
        }
        final String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        final String normalized = (trimmed.startsWith("v") || trimmed.startsWith("V"))
                && trimmed.length() > 1 && Character.isDigit(trimmed.charAt(1))
                        ? trimmed.substring(1)
                        : trimmed;
        final List<Segment> parsed = tokenize(normalized);
        if (parsed.isEmpty()) {
            return null;
        }
        return new ModVersion(trimmed, List.copyOf(parsed));
    }

    public String raw() {
        return raw;
    }

    @Override
    public int compareTo(final ModVersion other) {
        Objects.requireNonNull(other, "other");
        final int max = Math.max(segments.size(), other.segments.size());
        for (int i = 0; i < max; i++) {
            final Segment left = i < segments.size() ? segments.get(i) : Segment.ZERO;
            final Segment right = i < other.segments.size() ? other.segments.get(i) : Segment.ZERO;
            final int cmp = left.compareTo(right);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        return obj instanceof ModVersion other && compareTo(other) == 0;
    }

    @Override
    public int hashCode() {
        int end = segments.size();
        while (end > 0 && segments.get(end - 1).equals(Segment.ZERO)) {
            end--;
        }
        int hash = 1;
        for (int i = 0; i < end; i++) {
            hash = 31 * hash + segments.get(i).hashCode();
        }
        return hash;
    }

    @Override
    public String toString() {
        return raw;
    }

    /**
     * 判断给定版本字符串是否满足版本约束表达式。
     * 约束为空或 {@code *} 时恒返回 {@code true}；约束语法非法或目标版本无法解析时返回 {@code false}。
     */
    public static boolean matchesRange(final @Nullable String versionText, final @Nullable String rangeText) {
        if (rangeText == null || rangeText.isBlank()) {
            return true;
        }
        final String trimmedRange = rangeText.trim();
        if (trimmedRange.equals("*")) {
            return true;
        }
        final ModVersion actual = parseOrNull(versionText);
        if (actual == null) {
            return false;
        }
        final String normalized = trimmedRange.replace(',', ' ').trim();
        if (normalized.isEmpty()) {
            return false;
        }
        final String[] tokens = normalized.split("\\s+");
        for (final String token : tokens) {
            if (!matchesSingleClause(actual, token)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 校验版本范围表达式语法是否合法。
     */
    public static boolean isValidRange(final @Nullable String rangeText) {
        if (rangeText == null || rangeText.isBlank()) {
            return true;
        }
        final String trimmed = rangeText.trim();
        if (trimmed.equals("*")) {
            return true;
        }
        final String normalized = trimmed.replace(',', ' ').trim();
        if (normalized.isEmpty()) {
            return false;
        }
        final String[] tokens = normalized.split("\\s+");
        for (final String token : tokens) {
            if (!isValidClause(token)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidClause(final String clause) {
        if (clause.isEmpty() || clause.equals("*")) {
            return true;
        }
        final boolean allowsWildcard = !clause.startsWith(">") && !clause.startsWith("<");
        final String operand = stripOperator(clause);
        if (operand == null || operand.isEmpty()) {
            return false;
        }
        if (operand.endsWith(".x") || operand.endsWith(".*")) {
            if (!allowsWildcard) {
                return false;
            }
            final String prefix = operand.substring(0, operand.length() - 2);
            return parseOrNull(prefix) != null;
        }
        return parseOrNull(operand) != null;
    }

    private static boolean matchesSingleClause(final ModVersion actual, final String clause) {
        if (clause.isEmpty() || clause.equals("*")) {
            return true;
        }
        if (clause.startsWith(">=")) {
            final String operand = clause.substring(2);
            if (isWildcardPattern(operand)) {
                return false;
            }
            final ModVersion bound = parseOrNull(operand);
            return bound != null && actual.compareTo(bound) >= 0;
        }
        if (clause.startsWith("<=")) {
            final String operand = clause.substring(2);
            if (isWildcardPattern(operand)) {
                return false;
            }
            final ModVersion bound = parseOrNull(operand);
            return bound != null && actual.compareTo(bound) <= 0;
        }
        if (clause.startsWith(">")) {
            final String operand = clause.substring(1);
            if (isWildcardPattern(operand)) {
                return false;
            }
            final ModVersion bound = parseOrNull(operand);
            return bound != null && actual.compareTo(bound) > 0;
        }
        if (clause.startsWith("<")) {
            final String operand = clause.substring(1);
            if (isWildcardPattern(operand)) {
                return false;
            }
            final ModVersion bound = parseOrNull(operand);
            return bound != null && actual.compareTo(bound) < 0;
        }
        if (clause.startsWith("==")) {
            return matchesExactOrWildcard(actual, clause.substring(2));
        }
        if (clause.startsWith("=")) {
            return matchesExactOrWildcard(actual, clause.substring(1));
        }
        return matchesExactOrWildcard(actual, clause);
    }

    private static boolean isWildcardPattern(final String operand) {
        return operand.endsWith(".x") || operand.endsWith(".*");
    }

    private static boolean matchesExactOrWildcard(final ModVersion actual, final String pattern) {
        if (pattern.endsWith(".x") || pattern.endsWith(".*")) {
            final ModVersion prefix = parseOrNull(pattern.substring(0, pattern.length() - 2));
            if (prefix == null) {
                return false;
            }
            for (int i = 0; i < prefix.segments.size(); i++) {
                final Segment expected = prefix.segments.get(i);
                final Segment got = i < actual.segments.size() ? actual.segments.get(i) : Segment.ZERO;
                if (expected.compareTo(got) != 0) {
                    return false;
                }
            }
            return true;
        }
        final ModVersion exact = parseOrNull(pattern);
        return exact != null && actual.compareTo(exact) == 0;
    }

    private static String stripOperator(final String clause) {
        if (clause.startsWith(">=") || clause.startsWith("<=") || clause.startsWith("==")) {
            return clause.substring(2);
        }
        if (clause.startsWith(">") || clause.startsWith("<") || clause.startsWith("=")) {
            return clause.substring(1);
        }
        return clause;
    }

    private static List<Segment> tokenize(final String input) {
        final List<Segment> result = new ArrayList<>();
        int index = 0;
        final int length = input.length();
        while (index < length) {
            final char c = input.charAt(index);
            if (c == '.' || c == '-' || c == '_' || c == '+') {
                index++;
                continue;
            }
            if (Character.isDigit(c)) {
                final int start = index;
                while (index < length && Character.isDigit(input.charAt(index))) {
                    index++;
                }
                final long value = parseClampedLong(input.substring(start, index));
                result.add(new Segment(true, value, ""));
            } else if (Character.isLetter(c)) {
                final int start = index;
                while (index < length && Character.isLetter(input.charAt(index))) {
                    index++;
                }
                result.add(new Segment(false, 0L, input.substring(start, index).toLowerCase(Locale.ROOT)));
            } else {
                return List.of();
            }
        }
        return result;
    }

    private static long parseClampedLong(final String digits) {
        try {
            return Long.parseLong(digits);
        } catch (final NumberFormatException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private record Segment(boolean numeric, long number, String text) implements Comparable<Segment> {

        private static final Segment ZERO = new Segment(true, 0L, "");

        @Override
        public int compareTo(final Segment other) {
            if (numeric && other.numeric) {
                return Long.compare(number, other.number);
            }
            if (!numeric && !other.numeric) {
                return text.compareTo(other.text);
            }
            // 数字段优先于字母后缀段（如 1.0.0 > 1.0.0-rc1，0.98.1 > 0.98a）
            return numeric ? 1 : -1;
        }

    }

}
