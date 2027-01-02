package github.kasuminova.ssoptimizer.util.text;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class JsonCommentStripperTest {

    @Test
    void stripsHashCommentsOutsideStringsAndNormalizesNewlines() {
        final String input = "{\r\n"
                + "  \"color\": \"#ff00aa\", # inline comment\r\n"
                + "  # whole line comment\n"
                + "  \"unclosed\": \"abc\r\n"
                + "  # comment after newline resets string state\n"
                + "  \"ok\": true\n"
                + "}";
        final String expected = "{\n"
                + "  \"color\": \"#ff00aa\", \n"
                + "  \n"
                + "  \"unclosed\": \"abc\n"
                + "  \n"
                + "  \"ok\": true\n"
                + "}";
        assertEquals(expected, JsonCommentStripper.strip(input));
    }

    @Test
    void carriageReturnsAreDroppedAndNewlinesResetStringState() {
        assertEquals("a\nbc\n\nd", JsonCommentStripper.strip("a\r\nb\rc\n#x\r\nd"));
        assertEquals("\"ab\ncd\n1", JsonCommentStripper.strip("\"ab\ncd#ef\"\n1"));
        assertEquals("\"a\\\" \nb", JsonCommentStripper.strip("\"a\\\" # c\nb"));
    }

    @Test
    void escapesJsonSpecialAndControlCharacters() {
        assertEquals("", JsonCommentStripper.escapeJsonString(null));
        assertEquals("", JsonCommentStripper.escapeJsonString(""));
        assertEquals("a\\\\b\\\"c\\n\\r\\t\\b\\f\\u0000\\u001f中文",
                JsonCommentStripper.escapeJsonString("a\\b\"c\n\r\t\b\f\u0000\u001f中文"));
    }

    @Test
    void stripsLenientCommentsAndTrailingCommasPreservingQuotedStrings() {
        final String input = "{\n"
                + "  # hash comment\n"
                + "  // slash comment\n"
                + "  \"a\": \"keep # // /* */ ,]\",\n"
                + "  'b': 'quote\\'#', /* block\n"
                + "  comment */\n"
                + "  \"arr\": [1, 2, /* tail */ ],\n"
                + "}";
        final String expected = "{\n"
                + "                \n"
                + "                  \n"
                + "  \"a\": \"keep # // /* */ ,]\",\n"
                + "  'b': 'quote\\'#',         \n"
                + "            \n"
                + "  \"arr\": [1, 2             ] \n"
                + "}";
        assertEquals(expected, JsonCommentStripper.stripCommentsAndTrailingCommas(input));
    }

}
