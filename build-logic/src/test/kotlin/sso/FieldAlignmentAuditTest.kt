package sso

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class FieldAlignmentAuditTest {

    @Test
    fun reportsGapAtOrAboveThreshold() {
        val lines = listOf(
            "final class Sample {",
            "    private final int            twelveSpaces;",
            "    private final StringBuilder  builder;",
            "}"
        )

        val hitAt12 = FieldAlignmentScanner.scanLines(File("Sample.java"), lines, maxPaddingSpaces = 12)
        val missAt13 = FieldAlignmentScanner.scanLines(File("Sample.java"), lines, maxPaddingSpaces = 13)

        assertEquals(1, hitAt12.size)
        assertEquals(12, hitAt12[0].maxGapSpaces)
        assertTrue(missAt13.isEmpty())
    }

    @Test
    fun ignoresCompactAlignedFieldsAndSplitGroups() {
        val lines = listOf(
            "final class Sample {",
            "    private final String        name;",
            "    private final int           width;",
            "    private final TextureFilter minFilter;",
            "",
            "    private static final VarHandle PUBLISHED_EPOCH;",
            "    private static final VarHandle PARKED_MASK;",
            "",
            "    private static final StrideJfrEvents.StrideBatchSummaryEvent SUMMARY_PROBE = new Event();",
            "}"
        )

        val violations = FieldAlignmentScanner.scanLines(File("Sample.java"), lines, maxPaddingSpaces = 12)

        assertTrue(violations.isEmpty())
    }

    @Test
    fun supportsCommentAndAnnotationSuppression() {
        val lines = listOf(
            "final class Sample {",
            "    // sso-audit:ignore-field-alignment",
            "    private static final byte KIND_LEGACY               = 2;",
            "    private static final byte KIND_DEFERRED_LEGACY_EXIT = 21;",
            "",
            "    @SuppressWarnings(\"sso:FieldAlignment\")",
            "    private static final int                 SHORT = 1;",
            "    private static final SomeVeryLongTypeName LONG  = null;",
            "",
            "    private static final int                  UNSUPPRESSED = 1;",
            "    private static final SomeVeryLongTypeName ALSO_LONG    = null;",
            "}"
        )

        val violations = FieldAlignmentScanner.scanLines(File("Sample.java"), lines, maxPaddingSpaces = 12)

        assertEquals(1, violations.size)
        assertEquals(10, violations[0].startLine)
        assertEquals(11, violations[0].endLine)
    }

    @Test
    fun supportsClassLevelAnnotationSuppression() {
        val lines = listOf(
            "@SuppressWarnings(\"sso:FieldAlignment\")",
            "final class ConstantTable {",
            "    public static final String SHIP                         = \"a\";",
            "    public static final String VERY_LONG_CONSTANT_NAME_HERE = \"b\";",
            "}"
        )

        val violations = FieldAlignmentScanner.scanLines(File("ConstantTable.java"), lines, maxPaddingSpaces = 12)

        assertTrue(violations.isEmpty())
    }

    @Test
    fun supportsMultilineTypeHeadersAndRecordNamedFieldSuppression() {
        val lines = listOf(
            "@SuppressWarnings({",
            "        \"unused\",",
            "        \"sso:FieldAlignment\"",
            "})",
            "public record ConstantHolder(",
            "        int first,",
            "        int second",
            ") {",
            "    private static final int                  A    = 1;",
            "    private static final SomeVeryLongTypeName LONG = null;",
            "}",
            "",
            "final class Holder {",
            "    @SuppressWarnings(\"sso:FieldAlignment\")",
            "    private final int                  record;",
            "    private final SomeVeryLongTypeName other;",
            "}"
        )

        val violations = FieldAlignmentScanner.scanLines(File("Multiline.java"), lines, maxPaddingSpaces = 12)

        assertTrue(violations.isEmpty())
    }

    @Test
    fun ignoresLongSpacesInsideStringLiteralsAndComments() {
        val lines = listOf(
            "final class Sample {",
            "    private static final String BANNER = \"a                       b\";",
            "    // private final int                      notCode;",
            "    private final int value = 1; // comment                       tail",
            "}"
        )

        val violations = FieldAlignmentScanner.scanLines(File("Sample.java"), lines, maxPaddingSpaces = 12)

        assertTrue(violations.isEmpty())
    }

}
