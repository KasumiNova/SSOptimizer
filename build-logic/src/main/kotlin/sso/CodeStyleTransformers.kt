package sso

import com.diffplug.spotless.FormatterFunc
import java.io.Serializable

internal object CodeStyleTransformers {

    private val JAVA_METHOD_HEADER_LINE =
        Regex(
            """^[ \t]*(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp)[ \t]+)+""" +
                """(?:<[^;{}()]+>[ \t]+)?""" +
                """(?:[A-Za-z_$][\w$.<>, ?\[\]]*[ \t]+)?""" +
                """[A-Za-z_$][\w$]*\($"""
        )

    private val KOTLIN_TYPE_HEADER =
        Regex("""\b(?:class|interface|object)\b""")

    /**
     * 将方法或构造器声明中左括号后直接换行的首个参数拉回到左括号同行，
     * 避免 Eclipse JDT 启用首参列对齐（INDENT_ON_COLUMN）时在下一行产生大块冗余空格。
     * 显式跳过 record 声明、注解、控制流关键字、字段赋值以及 @formatter:off 区域。
     */
    fun joinJavaMethodOpeningParen(source: String): String {
        val lineEnding = if ("\r\n" in source) "\r\n" else "\n"
        val endsWithNewline = source.endsWith("\n")
        val lines = source.replace("\r\n", "\n").split("\n").let {
            if (endsWithNewline && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it
        }

        val out = ArrayList<String>(lines.size)
        var inBlockComment = false
        var inTextBlock = false
        var formatterOff = false
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.contains("@formatter:off")) {
                formatterOff = true
            }
            if (trimmed.contains("@formatter:on")) {
                formatterOff = false
            }

            val stripped = stripJavaCommentsAndStrings(raw, inBlockComment, inTextBlock)
            val wasNormal = !inBlockComment && !inTextBlock
            inBlockComment = stripped.inBlockComment
            inTextBlock = stripped.inTextBlock

            if (!formatterOff &&
                wasNormal &&
                !inBlockComment &&
                !inTextBlock &&
                i + 1 < lines.size &&
                isJoinableMethodHeader(stripped.codeOnly, raw)
            ) {
                val nextRaw = lines[i + 1]
                val nextTrimmed = nextRaw.trim()
                if (nextTrimmed.isNotEmpty() &&
                    !nextTrimmed.startsWith(")") &&
                    !nextTrimmed.startsWith("//") &&
                    !nextTrimmed.startsWith("/*") &&
                    !nextTrimmed.contains("@formatter:") &&
                    shouldJoinMethodOpeningParen(raw, lines, i)
                ) {
                    val nextStripped = stripJavaCommentsAndStrings(nextRaw, false, false)
                    inBlockComment = nextStripped.inBlockComment
                    inTextBlock = nextStripped.inTextBlock
                    out.add(raw.trimEnd() + nextTrimmed)
                    i += 2
                    continue
                }
            }

            out.add(raw)
            i++
        }

        val joined = out.joinToString(lineEnding)
        return if (endsWithNewline) joined + lineEnding else joined
    }

    private fun isJoinableMethodHeader(codeOnly: String, raw: String): Boolean {
        if (codeOnly.trimEnd() != raw.trimEnd()) {
            // 行尾带注释时不动，避免把注释拼进参数列表。
            return false
        }
        val trimmed = codeOnly.trim()
        if (!trimmed.endsWith("(")) {
            return false
        }
        if ('=' in trimmed ||
            trimmed.startsWith("@") ||
            trimmed.contains(" record ") ||
            trimmed.startsWith("record ") ||
            trimmed.contains(" new ") ||
            trimmed.startsWith("return ")
        ) {
            return false
        }
        return JAVA_METHOD_HEADER_LINE.matches(codeOnly)
    }

    /**
     * 仅在合并首参数不会制造超长行或大块前置空白时才将首参数拉回左括号同行：
     * - 整份参数表在下一行已经结束且拼回第一行后不超过 150 列时，直接合并成单行（避免短签名无意义换行）；
     * - 多行参数表仅在方法头足够紧凑（首参起始列 <= 36）且所有参数行按首参列对齐都不超 150 列时合并。
     */
    private fun shouldJoinMethodOpeningParen(headerLine: String, lines: List<String>, headerIdx: Int): Boolean {
        val trimmedHeader = headerLine.trimEnd()
        val firstParamCol = trimmedHeader.length
        val nextTrimmed = lines[headerIdx + 1].trim()
        if (nextTrimmed.contains(")")) {
            return firstParamCol + nextTrimmed.length <= 150
        }
        if (firstParamCol > 36) {
            return false
        }
        var j = headerIdx + 1
        while (j < lines.size) {
            val t = lines[j].trim()
            if (firstParamCol + t.length > 150) {
                return false
            }
            if (t.contains(")")) {
                break
            }
            j++
        }
        return true
    }

    /**
     * 当方法或构造器声明保留了左括号后直接换行的多行参数（如超长泛型签名）时，
     * 将 Eclipse JDT 按左括号列推齐的超大缩进规整为方法缩进 + 8 空格，保持紧凑与幂等。
     */
    fun normalizeWrappedJavaMethodParams(source: String): String {
        val lineEnding = if ("\r\n" in source) "\r\n" else "\n"
        val endsWithNewline = source.endsWith("\n")
        val lines = source.replace("\r\n", "\n").split("\n").let {
            if (endsWithNewline && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it
        }

        val out = ArrayList<String>(lines.size)
        var inBlockComment = false
        var inTextBlock = false
        var formatterOff = false
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.contains("@formatter:off")) {
                formatterOff = true
            }
            if (trimmed.contains("@formatter:on")) {
                formatterOff = false
            }

            val stripped = stripJavaCommentsAndStrings(raw, inBlockComment, inTextBlock)
            val wasNormal = !inBlockComment && !inTextBlock
            inBlockComment = stripped.inBlockComment
            inTextBlock = stripped.inTextBlock

            out.add(raw)
            if (!formatterOff &&
                wasNormal &&
                !inBlockComment &&
                !inTextBlock &&
                isJoinableMethodHeader(stripped.codeOnly, raw)
            ) {
                val baseIndent = raw.takeWhile { it == ' ' || it == '\t' }
                val targetIndent = "$baseIndent        "
                var parenDepth = 1
                var j = i + 1
                while (j < lines.size && parenDepth > 0) {
                    val paramRaw = lines[j]
                    val paramStripped = stripJavaCommentsAndStrings(paramRaw, inBlockComment, inTextBlock)
                    inBlockComment = paramStripped.inBlockComment
                    inTextBlock = paramStripped.inTextBlock

                    val paramTrimmed = paramRaw.trimStart()
                    if (paramTrimmed.isEmpty() || paramTrimmed.startsWith("//") || paramTrimmed.startsWith("/*") || paramTrimmed.startsWith("*")) {
                        out.add(paramRaw)
                    } else if (paramTrimmed.startsWith(")")) {
                        out.add(baseIndent + paramTrimmed)
                    } else {
                        out.add(targetIndent + paramTrimmed)
                    }

                    for (ch in paramStripped.codeOnly) {
                        if (ch == '(') {
                            parenDepth++
                        } else if (ch == ')') {
                            parenDepth--
                        }
                    }
                    j++
                }
                i = j
                continue
            }

            i++
        }

        val joined = out.joinToString(lineEnding)
        return if (endsWithNewline) joined + lineEnding else joined
    }

    /**
     * 确保 Kotlin 中每个非空类、接口或 object 体的起始 `{` 之后与闭合 `}` 之前各保留恰好一个空行。
     * 跳过空类体 `{}`、单行类体、字符串/原始字符串、注释以及 @formatter:off 区域。
     */
    fun ensureKotlinClassBodyBlankLines(source: String): String {
        val lineEnding = if ("\r\n" in source) "\r\n" else "\n"
        val endsWithNewline = source.endsWith("\n")
        val lines = source.replace("\r\n", "\n").split("\n").let {
            if (endsWithNewline && it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it
        }

        val openClassLines = HashSet<Int>()
        val closeClassLines = HashSet<Int>()
        val braceStack = ArrayDeque<Boolean>()

        var inBlockComment = false
        var inRawString = false
        var formatterOff = false
        var awaitingTypeBrace = false
        var typeHeaderParenDepth = 0
        var typeHeaderContinues = false

        for (idx in lines.indices) {
            val raw = lines[idx]
            val trimmed = raw.trim()
            if (trimmed.contains("@formatter:off")) {
                formatterOff = true
            }
            if (trimmed.contains("@formatter:on")) {
                formatterOff = false
            }

            val stripped = stripKotlinCommentsAndStrings(raw, inBlockComment, inRawString)
            inBlockComment = stripped.inBlockComment
            inRawString = stripped.inRawString

            val code = stripped.codeOnly
            if (code.isBlank()) {
                if (awaitingTypeBrace && typeHeaderParenDepth == 0 && !typeHeaderContinues) {
                    awaitingTypeBrace = false
                }
                continue
            }

            val trimmedCode = code.trim()
            if (awaitingTypeBrace &&
                typeHeaderParenDepth == 0 &&
                !typeHeaderContinues &&
                !isKotlinTypeHeaderContinuation(trimmedCode)
            ) {
                awaitingTypeBrace = false
            }

            if (!awaitingTypeBrace && isKotlinTypeDeclarationStart(code)) {
                awaitingTypeBrace = true
                typeHeaderParenDepth = 0
                typeHeaderContinues = false
            }

            for (ch in code) {
                when (ch) {
                    '(' -> if (awaitingTypeBrace) {
                        typeHeaderParenDepth++
                    }

                    ')' -> if (awaitingTypeBrace && typeHeaderParenDepth > 0) {
                        typeHeaderParenDepth--
                    }

                    '{' -> {
                        val isClassBody = awaitingTypeBrace && typeHeaderParenDepth == 0
                        if (isClassBody) {
                            awaitingTypeBrace = false
                            typeHeaderContinues = false
                            if (!formatterOff && code.trimEnd().endsWith("{")) {
                                openClassLines.add(idx)
                            }
                        }
                        braceStack.addLast(isClassBody)
                    }

                    '}' -> {
                        if (typeHeaderParenDepth == 0) {
                            awaitingTypeBrace = false
                            typeHeaderContinues = false
                        }
                        val wasClassBody = if (braceStack.isNotEmpty()) braceStack.removeLast() else false
                        if (wasClassBody && !formatterOff && code.trimStart().startsWith("}")) {
                            closeClassLines.add(idx)
                        }
                    }
                }
            }

            if (awaitingTypeBrace && typeHeaderParenDepth == 0) {
                if (trimmedCode.endsWith(";")) {
                    awaitingTypeBrace = false
                    typeHeaderContinues = false
                } else {
                    typeHeaderContinues = endsWithKotlinTypeHeaderContinuation(trimmedCode)
                }
            }
        }

        // 排除空类体（起止花括号之间没有任何非空行）
        val validOpen = HashSet<Int>()
        val validClose = HashSet<Int>()
        val result = ArrayList<String>(lines.size + openClassLines.size + closeClassLines.size)

        // 先配对识别哪些类体包含至少一行实质内容
        run {
            val stack = ArrayDeque<Pair<Boolean, Int>>()
            var blk = false
            var rawStr = false
            for (idx in lines.indices) {
                val s = stripKotlinCommentsAndStrings(lines[idx], blk, rawStr)
                blk = s.inBlockComment
                rawStr = s.inRawString
                for (ch in s.codeOnly) {
                    if (ch == '{') {
                        stack.addLast((idx in openClassLines) to idx)
                    } else if (ch == '}' && stack.isNotEmpty()) {
                        val (isClass, openIdx) = stack.removeLast()
                        if (isClass && idx in closeClassLines && idx > openIdx) {
                            val hasContent = ((openIdx + 1) until idx).any { lines[it].isNotBlank() }
                            if (hasContent) {
                                validOpen.add(openIdx)
                                validClose.add(idx)
                            }
                        }
                    }
                }
            }
        }

        for (idx in lines.indices) {
            if (idx in validClose && result.isNotEmpty() && result.last().isNotBlank()) {
                result.add("")
            }
            result.add(lines[idx])
            if (idx in validOpen && idx + 1 < lines.size && lines[idx + 1].isNotBlank()) {
                result.add("")
            }
        }

        val joined = result.joinToString(lineEnding)
        return if (endsWithNewline) joined + lineEnding else joined
    }

    private fun isKotlinTypeDeclarationStart(code: String): Boolean {
        val trimmed = code.trim()
        if (trimmed.startsWith("import ") || trimmed.startsWith("package ") || trimmed.startsWith("return ")) {
            return false
        }
        // 排除 object : Foo 表达式中的匿名对象以外的普通字段引用（如 Foo::class）
        val cleaned = trimmed.replace("::class", "")
        if (!KOTLIN_TYPE_HEADER.containsMatchIn(cleaned)) {
            return false
        }
        // 避免将 "val object = ..." 或方法调用参数中的变量名误判为类型声明
        val beforeBrace = cleaned.substringBefore('{')
        return Regex(
            """(?:^|\s)(?:(?:public|private|protected|internal|open|final|abstract|sealed|data|inner|enum|value|annotation|companion|fun)\s+)*(?:class|interface|object)\b"""
        )
            .containsMatchIn(beforeBrace) && !beforeBrace.trimStart().startsWith("val ") && !beforeBrace.trimStart().startsWith("var ")
    }

    private fun isKotlinTypeHeaderContinuation(trimmedCode: String): Boolean = trimmedCode.startsWith("{") ||
        trimmedCode.startsWith(":") ||
        trimmedCode.startsWith(",") ||
        trimmedCode.startsWith(")") ||
        trimmedCode.startsWith("where ") ||
        trimmedCode == "where" ||
        trimmedCode.startsWith("constructor")

    private fun endsWithKotlinTypeHeaderContinuation(trimmedCode: String): Boolean = trimmedCode.endsWith(":") ||
        trimmedCode.endsWith(",") ||
        trimmedCode.endsWith("(") ||
        trimmedCode.endsWith("<") ||
        trimmedCode.endsWith(" where") ||
        trimmedCode == "where" ||
        trimmedCode.endsWith(" by")

    private data class JavaStripResult(
        val codeOnly: String,
        val inBlockComment: Boolean,
        val inTextBlock: Boolean
    )

    private fun stripJavaCommentsAndStrings(line: String, startBlockComment: Boolean, startTextBlock: Boolean): JavaStripResult {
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

        return JavaStripResult(out.toString(), inBlock, inText)
    }

    private data class KotlinStripResult(
        val codeOnly: String,
        val inBlockComment: Boolean,
        val inRawString: Boolean
    )

    private fun stripKotlinCommentsAndStrings(line: String, startBlockComment: Boolean, startRawString: Boolean): KotlinStripResult {
        val out = StringBuilder(line.length)
        var i = 0
        var inBlock = startBlockComment
        var inRaw = startRawString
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
            if (inRaw) {
                if (i + 2 < line.length && line[i] == '"' && line[i + 1] == '"' && line[i + 2] == '"') {
                    inRaw = false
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
                inRaw = true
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

        return KotlinStripResult(out.toString(), inBlock, inRaw)
    }

    class JoinJavaMethodOpeningParenStep :
        FormatterFunc,
        Serializable {

        override fun apply(input: String): String = joinJavaMethodOpeningParen(input)

    }

    class NormalizeWrappedJavaMethodParamsStep :
        FormatterFunc,
        Serializable {

        override fun apply(input: String): String = normalizeWrappedJavaMethodParams(input)

    }

    class EnsureKotlinClassBodyBlankLinesStep :
        FormatterFunc,
        Serializable {

        override fun apply(input: String): String = ensureKotlinClassBodyBlankLines(input)

    }

}
