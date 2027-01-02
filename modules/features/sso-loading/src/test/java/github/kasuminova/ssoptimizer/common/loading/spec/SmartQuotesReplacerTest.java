package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

final class SmartQuotesReplacerTest {

    private static String vanillaReplaceSmartQuotes(final String input) {
        return input
                .replaceAll("[\\u201c\\u201d]+", "\"")
                .replaceAll("[\\u2018\\u2019\\ufffd]+", "'");
    }

    @Test
    void returnsSameInstanceWhenNoTargetCharsPresent() {
        final List<String> plain = List.of(
                "",
                "plain ASCII text with \"quotes\" and 'apostrophes'",
                "中文文本不包含智能引号，只包含普通标点与数字 12345"
        );
        for (final String s : plain) {
            assertSame(s, SmartQuotesReplacer.replace(s));
        }
    }

    @Test
    void matchesVanillaRegexSemanticsAcrossEdgeAndRandomInputs() {
        final List<String> edgeCases = List.of(
                "\u201c",
                "\u201d",
                "\u2018",
                "\u2019",
                "\ufffd",
                "\u201c\u201d\u201c",
                "\u2018\u2019\ufffd\u2018",
                "\u201cHello\u201d \u2018world\u2019 it\ufffds fine",
                "prefix\u201c\u201d\u2018\u2019\ufffdsuffix",
                "中文\u201c引号\u201d与\u2018单引号\u2019和损坏符\ufffd\ufffd结尾",
                "\u2017\u2018\u201a\u201b\u201c\u201d\u201e\ufffc\ufffd\ufffe"
        );
        for (final String input : edgeCases) {
            assertEquals(vanillaReplaceSmartQuotes(input), SmartQuotesReplacer.replace(input));
        }

        final Random rng = new Random(20261229L);
        final char[] alphabet = {
                'a', ' ', '"', '\'', '\n', '中', '文',
                '\u2017', '\u2018', '\u2019', '\u201a', '\u201c', '\u201d', '\u201e', '\ufffd'
        };
        for (int i = 0; i < 300; i++) {
            final int len = rng.nextInt(96);
            final StringBuilder sb = new StringBuilder(len);
            for (int j = 0; j < len; j++) {
                sb.append(alphabet[rng.nextInt(alphabet.length)]);
            }
            final String input = sb.toString();
            assertEquals(vanillaReplaceSmartQuotes(input), SmartQuotesReplacer.replace(input));
        }
    }

    @Test
    void stripCarriageReturnsMatchesVanillaReadText() {
        final List<String> cases = List.of(
                "",
                "no carriage return\nsecond line",
                "a\r\nb\r\nc",
                "a\rb\r\nc\r",
                "\r\r\n\n\r\n\r"
        );
        for (final String input : cases) {
            final String expected = input.replace("\r", "");
            final String actual = LoadingTextResourceReader.stripCarriageReturns(input);
            assertEquals(expected, actual);
            if (input.indexOf('\r') < 0) {
                assertSame(input, actual);
            }
        }
    }

}
