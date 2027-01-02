package github.kasuminova.ssoptimizer.common.font;

import java.util.Arrays;
import java.util.Objects;

public final class BitmapFontLineScanner {

    private static final int INITIAL_TOKEN_CAPACITY = 32;
    private static final int INITIAL_STRIP_CAPACITY = 64;

    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    private BitmapFontLineScanner() {
    }

    public static void tokenizeLine(final String line) {
        STATE.get().tokenize(line);
    }

    public static int nextTokenInt() {
        return STATE.get().nextInt();
    }

    public static String nextTokenString(final boolean stripQuotes) {
        return STATE.get().nextString(stripQuotes);
    }

    private static boolean isRegexWhitespace(final char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B';
    }

    private static int parseDecimalInt(final String s, final int start, final int end) {
        if (start >= end) {
            throw new NumberFormatException("Empty integer token");
        }
        int index = start;
        boolean negative = false;
        int limit = -Integer.MAX_VALUE;
        final char first = s.charAt(index);
        if (first < '0') {
            if (first == '-') {
                negative = true;
                limit = Integer.MIN_VALUE;
            } else if (first != '+') {
                throw new NumberFormatException(s.substring(start, end));
            }
            index++;
            if (index == end) {
                throw new NumberFormatException(s.substring(start, end));
            }
        }
        final int multmin = limit / 10;
        int result = 0;
        while (index < end) {
            final char c = s.charAt(index++);
            final int digit = c - '0';
            if (digit < 0 || digit > 9) {
                throw new NumberFormatException(s.substring(start, end));
            }
            if (result < multmin) {
                throw new NumberFormatException(s.substring(start, end));
            }
            result *= 10;
            if (result < limit + digit) {
                throw new NumberFormatException(s.substring(start, end));
            }
            result -= digit;
        }
        return negative ? result : -result;
    }

    private static final class State {

        private String line         = "";
        private int[]  valStarts    = new int[INITIAL_TOKEN_CAPACITY];
        private int[]  valEnds      = new int[INITIAL_TOKEN_CAPACITY];
        private int    tokenCount;
        private int    tokenIndex;
        private char[] stripScratch = new char[INITIAL_STRIP_CAPACITY];

        private void tokenize(final String input) {
            this.line = Objects.requireNonNull(input, "line");
            this.tokenIndex = 0;
            this.tokenCount = 0;

            final int len = input.length();
            final int firstSpace = input.indexOf(' ');
            int i = firstSpace + 1;

            if (i == len) {
                addToken(-1, -1);
                return;
            }

            final boolean leadingWhitespace = isRegexWhitespace(input.charAt(i));
            while (i < len && isRegexWhitespace(input.charAt(i))) {
                i++;
            }
            if (i == len) {
                return;
            }
            if (leadingWhitespace) {
                addToken(-1, -1);
            }

            while (i < len) {
                int eq1 = -1;
                int eq2 = -1;
                boolean hasNonEqAfterEq1 = false;
                while (i < len && !isRegexWhitespace(input.charAt(i))) {
                    final char c = input.charAt(i);
                    if (c == '=') {
                        if (eq1 < 0) {
                            eq1 = i;
                        } else if (eq2 < 0) {
                            eq2 = i;
                        }
                    } else if (eq1 >= 0) {
                        hasNonEqAfterEq1 = true;
                    }
                    i++;
                }
                final int tokEnd = i;
                if (eq1 >= 0) {
                    final int valStart = eq1 + 1;
                    final int valEnd = eq2 >= 0 ? eq2 : tokEnd;
                    if (valStart < valEnd || hasNonEqAfterEq1) {
                        addToken(valStart, valEnd);
                    } else {
                        addToken(-1, -1);
                    }
                } else {
                    addToken(-1, -1);
                }
                while (i < len && isRegexWhitespace(input.charAt(i))) {
                    i++;
                }
            }
        }

        private void addToken(final int valStart, final int valEnd) {
            final int idx = this.tokenCount;
            if (idx == this.valStarts.length) {
                final int newCapacity = this.valStarts.length << 1;
                this.valStarts = Arrays.copyOf(this.valStarts, newCapacity);
                this.valEnds = Arrays.copyOf(this.valEnds, newCapacity);
            }
            this.valStarts[idx] = valStart;
            this.valEnds[idx] = valEnd;
            this.tokenCount = idx + 1;
        }

        private int nextInt() {
            final int idx = advanceTokenIndex();
            final int start = this.valStarts[idx];
            if (start < 0) {
                throw new ArrayIndexOutOfBoundsException("Index 1 out of bounds for token without value");
            }
            return parseDecimalInt(this.line, start, this.valEnds[idx]);
        }

        private String nextString(final boolean stripQuotes) {
            final int idx = advanceTokenIndex();
            final int start = this.valStarts[idx];
            if (start < 0) {
                throw new ArrayIndexOutOfBoundsException("Index 1 out of bounds for token without value");
            }
            final int end = this.valEnds[idx];
            if (start == end) {
                return "";
            }
            if (!stripQuotes) {
                return this.line.substring(start, end);
            }
            return sliceWithoutQuotes(this.line, start, end);
        }

        private int advanceTokenIndex() {
            final int idx = this.tokenIndex++;
            if (idx >= this.tokenCount) {
                throw new ArrayIndexOutOfBoundsException(idx);
            }
            return idx;
        }

        private String sliceWithoutQuotes(final String s, final int start, final int end) {
            int firstQuote = -1;
            for (int i = start; i < end; i++) {
                if (s.charAt(i) == '"') {
                    firstQuote = i;
                    break;
                }
            }
            if (firstQuote < 0) {
                return s.substring(start, end);
            }

            if (firstQuote == start && s.charAt(end - 1) == '"') {
                if (end - start == 2) {
                    return "";
                }
                boolean hasInnerQuote = false;
                for (int i = start + 1; i < end - 1; i++) {
                    if (s.charAt(i) == '"') {
                        hasInnerQuote = true;
                        break;
                    }
                }
                if (!hasInnerQuote) {
                    return s.substring(start + 1, end - 1);
                }
            }

            final int maxLen = end - start;
            if (this.stripScratch.length < maxLen) {
                this.stripScratch = new char[Math.max(maxLen, this.stripScratch.length << 1)];
            }
            int out = 0;
            for (int i = start; i < end; i++) {
                final char c = s.charAt(i);
                if (c != '"') {
                    this.stripScratch[out++] = c;
                }
            }
            return out == 0 ? "" : new String(this.stripScratch, 0, out);
        }

    }

}
