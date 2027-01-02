package github.kasuminova.ssoptimizer.common.loading.spec;

import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.RuleException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class RuleTokenizerTest {

    @Test
    void tokenizesStandardExpressionsAndOperators() {
        assertTokens("$a == true", List.of(
                token("$a", Misc.TokenType.VARIABLE),
                token("==", Misc.TokenType.OPERATOR),
                token("true", Misc.TokenType.LITERAL)
        ));
        assertTokens("$hp>=10", List.of(
                token("$hp", Misc.TokenType.VARIABLE),
                token(">=", Misc.TokenType.OPERATOR),
                token("10", Misc.TokenType.LITERAL)
        ));
        assertTokens("$x!=0", List.of(
                token("$x", Misc.TokenType.VARIABLE),
                token("!=", Misc.TokenType.OPERATOR),
                token("0", Misc.TokenType.LITERAL)
        ));
        assertTokens("$credits += 5000", List.of(
                token("$credits", Misc.TokenType.VARIABLE),
                token("+=", Misc.TokenType.OPERATOR),
                token("5000", Misc.TokenType.LITERAL)
        ));
        assertTokens("   \t  ", List.of());
        assertTokens("", List.of());
    }

    @Test
    void handlesNegativeNumbersAndMinusOperators() {
        assertTokens("-123", List.of(
                token("-123", Misc.TokenType.LITERAL)
        ));
        assertTokens("-0", List.of(
                token("-0", Misc.TokenType.LITERAL)
        ));
        assertTokens("$val = -123", List.of(
                token("$val", Misc.TokenType.VARIABLE),
                token("=", Misc.TokenType.OPERATOR),
                token("-123", Misc.TokenType.LITERAL)
        ));
        assertTokens("-$x", List.of(
                token("-", Misc.TokenType.OPERATOR),
                token("$x", Misc.TokenType.VARIABLE)
        ));
        assertTokens("a - b", List.of(
                token("a", Misc.TokenType.LITERAL),
                token("-", Misc.TokenType.OPERATOR),
                token("b", Misc.TokenType.LITERAL)
        ));
        assertTokens("a-5", List.of(
                token("a-5", Misc.TokenType.LITERAL)
        ));
        assertTokens("a--5", List.of(
                token("a", Misc.TokenType.LITERAL),
                token("--", Misc.TokenType.OPERATOR),
                token("5", Misc.TokenType.LITERAL)
        ));
        assertTokens("-", List.of(
                token("-", Misc.TokenType.OPERATOR)
        ));
    }

    @Test
    void handlesQuotesAdjacentTokensAndEmptyQuotes() {
        assertTokens("\"\"", List.of(
                token("", Misc.TokenType.LITERAL)
        ));
        assertTokens("foo\"bar\"", List.of(
                token("foo", Misc.TokenType.LITERAL),
                token("bar", Misc.TokenType.LITERAL)
        ));
        assertTokens("$var\"bar\"", List.of(
                token("$var", Misc.TokenType.VARIABLE),
                token("bar", Misc.TokenType.LITERAL)
        ));
        assertTokens("=\"bar\"", List.of(
                token("=", Misc.TokenType.OPERATOR),
                token("bar", Misc.TokenType.LITERAL)
        ));
        assertTokens("\"$notVar\"", List.of(
                token("$notVar", Misc.TokenType.LITERAL)
        ));
        assertTokens("\"a == b\tc\"", List.of(
                token("a == b\tc", Misc.TokenType.LITERAL)
        ));
        assertTokens("\"a\"\"b\"", List.of(
                token("a", Misc.TokenType.LITERAL),
                token("b", Misc.TokenType.LITERAL)
        ));
    }

    @Test
    void handlesEscapesInsideAndOutsideQuotes() {
        assertTokens("\"hello \\\"world\\\"\"", List.of(
                token("hello \"world\"", Misc.TokenType.LITERAL)
        ));
        assertTokens("\"back\\\\slash\"", List.of(
                token("back\\slash", Misc.TokenType.LITERAL)
        ));
        assertTokens("\"line1\\nline2\"", List.of(
                token("line1\nline2", Misc.TokenType.LITERAL)
        ));
        assertTokens("\"tab\\tstays\"", List.of(
                token("tabtstays", Misc.TokenType.LITERAL)
        ));
        assertTokens("a\\=b", List.of(
                token("a", Misc.TokenType.LITERAL),
                token("=", Misc.TokenType.OPERATOR),
                token("b", Misc.TokenType.LITERAL)
        ));
        assertTokens("\\n", List.of(
                token("\n", Misc.TokenType.LITERAL)
        ));
        assertTokens("==\\n", List.of(
                token("==", Misc.TokenType.OPERATOR),
                token("\n", Misc.TokenType.LITERAL)
        ));
        assertTokens("a\\-5", List.of(
                token("a-5", Misc.TokenType.LITERAL)
        ));
        assertTokens("\\-", List.of(
                token("-", Misc.TokenType.OPERATOR)
        ));
    }

    @Test
    void throwsMatchingRuleExceptionsOnMalformedInput() {
        final List<String> malformed = List.of(
                "\\",
                "abc\\",
                "\"unterminated\\",
                "\"",
                "\"unclosed",
                "foo \"bar",
                "\"escaped \\\" quote"
        );
        for (final String input : malformed) {
            final RuleException expected = assertThrows(RuleException.class, () -> referenceVanillaTokenize(input));
            final RuleException actual = assertThrows(RuleException.class, () -> RuleTokenizer.tokenize(input));
            assertEquals(expected.getMessage(), actual.getMessage(), "input=[" + input + "]");
        }
    }

    @Test
    void returnedListIsMutable() {
        final List<Misc.Token> empty = RuleTokenizer.tokenize("");
        empty.add(new Misc.Token("x", Misc.TokenType.LITERAL));
        assertEquals(1, empty.size());
    }

    @Test
    void matchesVanillaOnRandomizedDifferentialInputs() {
        final Random rng = new Random(20261229L);
        final String[] fragments = {
                " ", "\t", "\"", "\\\"", "\\\\", "\\n", "\\t", "\\=", "\\-", "\\ ",
                "$a", "$var", "foo", "0", "9", "-", "-5", "-0", "=", "==", "!=", ">=", "<=", "+=", "+", "!", "<", ">"
        };

        for (int i = 0; i < 600; i++) {
            final int count = rng.nextInt(14);
            final StringBuilder sb = new StringBuilder();
            for (int j = 0; j < count; j++) {
                sb.append(fragments[rng.nextInt(fragments.length)]);
            }
            if (rng.nextInt(15) == 0) {
                sb.append('\\');
            }
            assertMatchesVanilla(sb.toString(), "random #" + i);
        }
    }

    private static void assertTokens(final String input, final List<ExpectedToken> expected) {
        assertMatchesVanilla(input, "vanilla check [" + input + "]");
        final List<Misc.Token> actual = RuleTokenizer.tokenize(input);
        assertEquals(expected.size(), actual.size(), "token count for [" + input + "]");
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i).text, actual.get(i).string, "text[" + i + "] for [" + input + "]");
            assertEquals(expected.get(i).type, actual.get(i).type, "type[" + i + "] for [" + input + "]");
        }
    }

    private static void assertMatchesVanilla(final String input, final String label) {
        List<Misc.Token> vanilla = null;
        RuleException vanillaEx = null;
        try {
            vanilla = referenceVanillaTokenize(input);
        } catch (final RuleException e) {
            vanillaEx = e;
        }

        if (vanillaEx != null) {
            final RuleException actualEx = assertThrows(RuleException.class, () -> RuleTokenizer.tokenize(input), label);
            assertEquals(vanillaEx.getMessage(), actualEx.getMessage(), label);
            return;
        }

        assertNotNull(vanilla);
        final List<Misc.Token> actual = RuleTokenizer.tokenize(input);
        assertEquals(vanilla.size(), actual.size(), label + " size");
        for (int i = 0; i < vanilla.size(); i++) {
            assertEquals(vanilla.get(i).string, actual.get(i).string, label + " text[" + i + "]");
            assertEquals(vanilla.get(i).type, actual.get(i).type, label + " type[" + i + "]");
        }
    }

    private static List<Misc.Token> referenceVanillaTokenize(final String str) {
        final List<Misc.Token> result = new ArrayList<>();
        boolean inQuotes = false;
        boolean inOperator = false;
        final StringBuffer buf = new StringBuffer();
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            char next = i + 1 < str.length() ? str.charAt(i + 1) : 0;
            boolean escaped = false;
            if (c == '\\') {
                i++;
                if (i >= str.length()) {
                    throw new RuleException("Escape character at end of string in: [" + str + "]");
                }
                c = str.charAt(i);
                next = i + 1 < str.length() ? str.charAt(i + 1) : 0;
                escaped = true;
            }
            if (c == '"' && !escaped) {
                inQuotes = !inQuotes;
                if (!inQuotes && buf.length() <= 0) {
                    result.add(new Misc.Token("", Misc.TokenType.LITERAL));
                } else if (buf.length() > 0) {
                    final String tok = buf.toString();
                    if (!inQuotes) {
                        result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
                    } else if (tok.startsWith("$")) {
                        result.add(new Misc.Token(tok, Misc.TokenType.VARIABLE));
                    } else if (inOperator) {
                        result.add(new Misc.Token(tok, Misc.TokenType.OPERATOR));
                    } else {
                        result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
                    }
                }
                inOperator = false;
                buf.delete(0, 1000000);
            } else if (!inQuotes && (c == ' ' || c == '\t')) {
                if (buf.length() > 0) {
                    final String tok = buf.toString();
                    if (tok.startsWith("$")) {
                        result.add(new Misc.Token(tok, Misc.TokenType.VARIABLE));
                    } else if (inOperator) {
                        result.add(new Misc.Token(tok, Misc.TokenType.OPERATOR));
                    } else {
                        result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
                    }
                }
                inOperator = false;
                buf.delete(0, 1000000);
            } else if (!inQuotes && !inOperator && "=<>!+-".contains("" + c)
                    && !(c == '-' && next != 0 && "1234567890".contains("" + next))) {
                if (buf.length() > 0) {
                    final String tok = buf.toString();
                    if (tok.startsWith("$")) {
                        result.add(new Misc.Token(tok, Misc.TokenType.VARIABLE));
                    } else {
                        result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
                    }
                }
                buf.delete(0, 1000000);
                inOperator = true;
                if (escaped && c == 'n') {
                    buf.append("\n");
                } else {
                    buf.append(c);
                }
            } else if (!inQuotes && inOperator && !"=<>!+-".contains("" + c)) {
                if (buf.length() > 0) {
                    result.add(new Misc.Token(buf.toString(), Misc.TokenType.OPERATOR));
                }
                buf.delete(0, 1000000);
                inOperator = false;
                if (escaped && c == 'n') {
                    buf.append("\n");
                } else {
                    buf.append(c);
                }
            } else if (escaped && c == 'n') {
                buf.append("\n");
            } else {
                buf.append(c);
            }
        }
        if (inQuotes) {
            throw new RuleException("Unmatched quotes in string:" + str + "]");
        }
        if (buf.length() > 0) {
            final String tok = buf.toString();
            if (tok.startsWith("$")) {
                result.add(new Misc.Token(tok, Misc.TokenType.VARIABLE));
            } else if (inOperator) {
                result.add(new Misc.Token(tok, Misc.TokenType.OPERATOR));
            } else {
                result.add(new Misc.Token(tok, Misc.TokenType.LITERAL));
            }
        }
        return result;
    }

    private static ExpectedToken token(final String text, final Misc.TokenType type) {
        return new ExpectedToken(text, type);
    }

    private record ExpectedToken(String text, Misc.TokenType type) {
    }

}
