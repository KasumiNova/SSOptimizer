package sso

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CodeStyleTransformersTest {

    @Test
    fun joinsMethodAndConstructorOpeningParenOnly() {
        val input = """
            public final class Sample {
                public RosterPools(
                        List<String> capitals,
                        List<String> cruisers) {
                }

                private static boolean isEligibleCombatVariant(
                        ShipVariantAPI variant, boolean includeRestricted, int maxFleetPoints) {
                    return true;
                }

                public record ViewportSizing(
                        int rttWidth,
                        int rttHeight
                ) {
                }

                public synchronized MutableStat.StatMod compute(
                        final String key,
                        final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> fn) {
                    return null;
                }
            }
        """.trimIndent() + "\n"

        val expected = """
            public final class Sample {
                public RosterPools(List<String> capitals,
                        List<String> cruisers) {
                }

                private static boolean isEligibleCombatVariant(ShipVariantAPI variant, boolean includeRestricted, int maxFleetPoints) {
                    return true;
                }

                public record ViewportSizing(
                        int rttWidth,
                        int rttHeight
                ) {
                }

                public synchronized MutableStat.StatMod compute(
                        final String key,
                        final BiFunction<? super String, ? super MutableStat.StatMod, ? extends MutableStat.StatMod> fn) {
                    return null;
                }
            }
        """.trimIndent() + "\n"

        assertEquals(expected, CodeStyleTransformers.joinJavaMethodOpeningParen(input))
    }

    @Test
    fun normalizesWrappedLongMethodParamsToContinuationIndent() {
        val input = """
            public final class Sample {
                public synchronized MutableStat.StatMod compute(
                                                                final String key,
                                                                final BiFunction<String, Object, Object> fn) {
                    return null;
                }
            }
        """.trimIndent() + "\n"

        val expected = """
            public final class Sample {
                public synchronized MutableStat.StatMod compute(
                        final String key,
                        final BiFunction<String, Object, Object> fn) {
                    return null;
                }
            }
        """.trimIndent() + "\n"

        assertEquals(expected, CodeStyleTransformers.normalizeWrappedJavaMethodParams(input))
    }

    @Test
    fun respectsFormatterOffInJavaMethodJoin() {
        val input = """
            public final class Sample {
                // @formatter:off
                public void keepWrapped(
                        int a,
                        int b) {
                }
                // @formatter:on
            }
        """.trimIndent() + "\n"

        assertEquals(input, CodeStyleTransformers.joinJavaMethodOpeningParen(input))
    }

    @Test
    fun ensuresBlankLinesAroundKotlinClassAndObjectBodies() {
        val input = """
            data class GlCallSite(
                val sourceClass: String,
                val sourceMethod: String
            ) : Comparable<GlCallSite> {
                override fun compareTo(other: GlCallSite): Int = 0

                companion object {
                    const val TAG = "x"
                }
            }

            class Empty {}
        """.trimIndent() + "\n"

        val expected = """
            data class GlCallSite(
                val sourceClass: String,
                val sourceMethod: String
            ) : Comparable<GlCallSite> {

                override fun compareTo(other: GlCallSite): Int = 0

                companion object {

                    const val TAG = "x"

                }

            }

            class Empty {}
        """.trimIndent() + "\n"

        assertEquals(expected, CodeStyleTransformers.ensureKotlinClassBodyBlankLines(input))
    }

    @Test
    fun doesNotInsertBlankLinesIntoFunctionsAfterBodylessKotlinTypes() {
        val input = """
            class Outer {

                private data class PairData(
                    val a: Int,
                    val b: Int
                )

                private fun helper(): Int {
                    return 42
                }

                interface Marker

            }

            fun topLevel(): Int {
                return 1
            }
        """.trimIndent() + "\n"

        assertEquals(input, CodeStyleTransformers.ensureKotlinClassBodyBlankLines(input))
    }

}
