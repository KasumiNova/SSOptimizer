package sso

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

internal data class FieldAlignmentViolation(
    val file: File,
    val startLine: Int,
    val endLine: Int,
    val peakLine: Int,
    val maxGapSpaces: Int,
    val sampleLine: String,
)

internal object FieldAlignmentScanner {

    const val IGNORE_COMMENT_TOKEN = "sso-audit:ignore-field-alignment"
    const val SUPPRESS_WARNING_TOKEN = "sso:FieldAlignment"

    private val FIELD_MODIFIER_PREFIX =
        Regex("""^[ \t]+(?:(?:private|protected|public|static|final|volatile|transient)[ \t]+)+""")
    private val LARGE_GAP = Regex("""(?<=\S)( {2,})(?=\S)""")
    private val TYPE_DECLARATION = Regex("""\b(?:class|interface|enum|record)\b""")

    fun scanFile(file: File, maxPaddingSpaces: Int): List<FieldAlignmentViolation> {
        val lines = file.readLines(Charsets.UTF_8)
        return scanLines(file, lines, maxPaddingSpaces)
    }

    fun scanLines(file: File, lines: List<String>, maxPaddingSpaces: Int): List<FieldAlignmentViolation> {
        val violations = mutableListOf<FieldAlignmentViolation>()
        var inBlockComment = false
        var inTextBlock = false
        var groupStart = -1
        var groupEnd = -1
        var groupPeakLine = -1
        var groupMaxGap = 0
        var groupSample = ""
        var groupIgnored = false
        var pendingIgnoreNextGroup = false
        var pendingSuppress = false
        var inSuppressAnnotation = false
        var suppressParenDepth = 0
        var awaitingSuppressedTypeBrace = false
        var braceDepth = 0
        var suppressedTypeDepth = Int.MAX_VALUE

        fun flushGroup() {
            if (groupStart != -1 && !groupIgnored && groupMaxGap >= maxPaddingSpaces) {
                violations.add(
                    FieldAlignmentViolation(
                        file = file,
                        startLine = groupStart,
                        endLine = groupEnd,
                        peakLine = groupPeakLine,
                        maxGapSpaces = groupMaxGap,
                        sampleLine = groupSample
                    )
                )
            }
            groupStart = -1
            groupEnd = -1
            groupPeakLine = -1
            groupMaxGap = 0
            groupSample = ""
            groupIgnored = false
        }

        for (index in lines.indices) {
            val lineNo = index + 1
            val raw = lines[index]
            val trimmedRaw = raw.trim()

            if (trimmedRaw.contains(IGNORE_COMMENT_TOKEN)) {
                pendingIgnoreNextGroup = true
            }
            if (!inSuppressAnnotation && trimmedRaw.contains("@SuppressWarnings")) {
                inSuppressAnnotation = true
                suppressParenDepth = 0
            }
            val lineInSuppressAnnotation = inSuppressAnnotation
            if (inSuppressAnnotation) {
                if (trimmedRaw.contains(SUPPRESS_WARNING_TOKEN)) {
                    pendingSuppress = true
                }
                suppressParenDepth += trimmedRaw.count { it == '(' } - trimmedRaw.count { it == ')' }
                if (suppressParenDepth <= 0) {
                    inSuppressAnnotation = false
                    suppressParenDepth = 0
                }
            }

            val code = stripCommentsAndStrings(raw, inBlockComment, inTextBlock)
            inBlockComment = code.inBlockComment
            inTextBlock = code.inTextBlock

            val text = code.codeOnly
            val openBraces = text.count { it == '{' }
            val closeBraces = text.count { it == '}' }

            if (text.isBlank()) {
                flushGroup()
                if (!trimmedRaw.startsWith("//") && !trimmedRaw.startsWith("/*") && !trimmedRaw.startsWith("*")) {
                    pendingIgnoreNextGroup = false
                    if (!inSuppressAnnotation) {
                        pendingSuppress = false
                    }
                }
                continue
            }

            if (awaitingSuppressedTypeBrace) {
                if (openBraces > 0) {
                    suppressedTypeDepth = minOf(suppressedTypeDepth, braceDepth + 1)
                    awaitingSuppressedTypeBrace = false
                }
            } else if (pendingSuppress && !isFieldDeclarationLine(text) && TYPE_DECLARATION.containsMatchIn(text)) {
                pendingSuppress = false
                if (openBraces > 0) {
                    suppressedTypeDepth = minOf(suppressedTypeDepth, braceDepth + 1)
                } else {
                    awaitingSuppressedTypeBrace = true
                }
            }

            val insideSuppressedType = braceDepth >= suppressedTypeDepth

            if (isFieldDeclarationLine(text)) {
                val gap = maxFieldAlignmentGap(text)
                if (groupStart == -1) {
                    groupStart = lineNo
                    groupIgnored = insideSuppressedType || pendingIgnoreNextGroup || pendingSuppress
                    pendingIgnoreNextGroup = false
                    pendingSuppress = false
                } else if (pendingIgnoreNextGroup || pendingSuppress) {
                    groupIgnored = true
                    pendingIgnoreNextGroup = false
                    pendingSuppress = false
                }
                groupEnd = lineNo
                if (gap > groupMaxGap) {
                    groupMaxGap = gap
                    groupPeakLine = lineNo
                    groupSample = trimmedRaw
                }
            } else if (text.trimStart().startsWith("@") || lineInSuppressAnnotation || awaitingSuppressedTypeBrace) {
                // 注解行与等待左花括号的多行类头不打断当前状态。
            } else {
                flushGroup()
                pendingIgnoreNextGroup = false
                pendingSuppress = false
            }

            braceDepth += openBraces - closeBraces
            if (braceDepth < suppressedTypeDepth) {
                suppressedTypeDepth = Int.MAX_VALUE
            }
        }
        flushGroup()
        return violations
    }

    private fun isFieldDeclarationLine(code: String): Boolean {
        val trimmedEnd = code.trimEnd()
        if (!trimmedEnd.endsWith(";")) {
            return false
        }
        val match = FIELD_MODIFIER_PREFIX.find(code) ?: return false
        val afterModifiers = code.substring(match.range.last + 1)
        val head = afterModifiers.substringBefore('=')
        if ('(' in head || '{' in head || '}' in head) {
            return false
        }
        val trimmedHead = head.trim()
        if (trimmedHead.startsWith("class ") ||
            trimmedHead.startsWith("interface ") ||
            trimmedHead.startsWith("enum ") ||
            trimmedHead.startsWith("record ") ||
            trimmedHead.startsWith("return ")
        ) {
            return false
        }
        return true
    }

    private fun maxFieldAlignmentGap(code: String): Int {
        val leadingEnd = code.indexOfFirst { it != ' ' && it != '\t' }
        if (leadingEnd < 0) {
            return 0
        }
        val eqIdx = code.indexOf('=', leadingEnd)
        val targetSlice =
            if (eqIdx >= 0) {
                // 同时覆盖“类型到字段名”与“字段名到等号”两段对齐空白，忽略等号右侧表达式。
                code.substring(leadingEnd, eqIdx + 1)
            } else {
                code.substring(leadingEnd)
            }
        var maxGap = 0
        for (m in LARGE_GAP.findAll(targetSlice)) {
            val len = m.groupValues[1].length
            if (len > maxGap) {
                maxGap = len
            }
        }
        return maxGap
    }

    private data class StripResult(
        val codeOnly: String,
        val inBlockComment: Boolean,
        val inTextBlock: Boolean
    )

    private fun stripCommentsAndStrings(line: String, startBlockComment: Boolean, startTextBlock: Boolean): StripResult {
        val out = StringBuilder(line.length)
        var i = 0
        var inBlock = startBlockComment
        var inText = startTextBlock
        var inString = false
        var inChar = false

        while (i < line.length) {
            if (inBlock) {
                if (i + 1 < line.length && line[i] == '*' && line[i + 1] == '/') {
                    inBlock = false
                    i += 2
                } else {
                    i++
                }
                continue
            }
            if (inText) {
                if (line[i] == '\\' && i + 1 < line.length) {
                    i += 2
                } else if (i + 2 < line.length && line[i] == '"' && line[i + 1] == '"' && line[i + 2] == '"') {
                    inText = false
                    i += 3
                } else {
                    i++
                }
                continue
            }
            if (inString) {
                if (line[i] == '\\' && i + 1 < line.length) {
                    i += 2
                } else if (line[i] == '"') {
                    inString = false
                    i++
                } else {
                    i++
                }
                continue
            }
            if (inChar) {
                if (line[i] == '\\' && i + 1 < line.length) {
                    i += 2
                } else if (line[i] == '\'') {
                    inChar = false
                    i++
                } else {
                    i++
                }
                continue
            }

            if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '/') {
                break
            }
            if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '*') {
                inBlock = true
                i += 2
                continue
            }
            if (i + 2 < line.length && line[i] == '"' && line[i + 1] == '"' && line[i + 2] == '"') {
                inText = true
                i += 3
                continue
            }
            if (line[i] == '"') {
                inString = true
                i++
                continue
            }
            if (line[i] == '\'') {
                inChar = true
                i++
                continue
            }
            out.append(line[i])
            i++
        }

        return StripResult(out.toString(), inBlock, inText)
    }

}

abstract class AuditFieldAlignmentTask : DefaultTask() {

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection

    @get:Input
    abstract val maxPaddingSpaces: Property<Int>

    @get:Input
    @get:Optional
    abstract val failOnWarning: Property<Boolean>

    @TaskAction
    fun audit() {
        val threshold = maxPaddingSpaces.get()
        val fail = failOnWarning.getOrElse(true)
        val rootDir = rootDirectory.get().asFile
        val files = sourceFiles.files.sortedBy { it.invariantSeparatorsPath }
        val violations = mutableListOf<FieldAlignmentViolation>()

        for (file in files) {
            if (!file.isFile) {
                continue
            }
            violations.addAll(FieldAlignmentScanner.scanFile(file, threshold))
        }

        if (violations.isEmpty()) {
            logger.lifecycle(
                "auditFieldAlignment: scanned {} Java files, 0 oversized field alignment groups (threshold={} spaces).",
                files.size,
                threshold,
            )
            return
        }

        val summary =
            buildString {
                appendLine(
                    "auditFieldAlignment: found ${violations.size} oversized field alignment group(s) " +
                        "(padding >= $threshold spaces). Split unrelated or long-typed fields with blank lines, " +
                        "or suppress intentional constant tables with '// ${FieldAlignmentScanner.IGNORE_COMMENT_TOKEN}' " +
                        "or '@SuppressWarnings(\"${FieldAlignmentScanner.SUPPRESS_WARNING_TOKEN}\")':"
                )
                val tag = if (fail) "ERROR" else "WARN"
                for (v in violations) {
                    val rel = v.file.relativeToOrSelf(rootDir).invariantSeparatorsPath
                    appendLine(
                        "  [$tag] $rel:${v.startLine}-${v.endLine} " +
                            "(peak line ${v.peakLine}, gap=${v.maxGapSpaces} spaces): ${v.sampleLine}"
                    )
                }
            }
        if (fail) {
            logger.error(summary.trimEnd())
            throw GradleException(
                "auditFieldAlignment failed: ${violations.size} oversized field alignment group(s) reached >= $threshold spaces."
            )
        }
        logger.warn(summary.trimEnd())
    }

}
