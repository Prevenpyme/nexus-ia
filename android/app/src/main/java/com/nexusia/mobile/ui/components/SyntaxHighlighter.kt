package com.nexusia.mobile.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

/**
 * Resaltador de sintaxis ligero y seguro (sin WebView ni dependencias externas) para tema oscuro Nexus IA.
 */
object SyntaxHighlighter {
    private val KEYWORD_COLOR = Color(0xFFC084FC) // Violeta brillante
    private val STRING_COLOR = Color(0xFF4ADE80)  // Verde esmeralda
    private val COMMENT_COLOR = Color(0xFF64748B) // Gris pizarra
    private val NUMBER_COLOR = Color(0xFF38BDF8)  // Azul eléctrico
    private val ANNOTATION_COLOR = Color(0xFFFBBF24) // Ámbar
    private val BASE_COLOR = Color(0xFFE2E8F0)

    private val KEYWORDS_BY_LANG = mapOf(
        "kotlin" to setOf(
            "package", "import", "class", "interface", "object", "fun", "val", "var", "private", "public",
            "internal", "protected", "override", "suspend", "data", "sealed", "enum", "if", "else", "when",
            "for", "while", "return", "try", "catch", "finally", "throw", "null", "true", "false", "this",
            "super", "is", "in", "as", "companion", "by", "init", "constructor", "abstract", "open",
        ),
        "python" to setOf(
            "def", "class", "import", "from", "as", "return", "async", "await", "if", "elif", "else",
            "for", "while", "try", "except", "finally", "raise", "with", "yield", "pass", "break",
            "continue", "None", "True", "False", "and", "or", "not", "in", "is", "lambda", "nonlocal", "global",
        ),
        "javascript" to setOf(
            "const", "let", "var", "function", "return", "async", "await", "class", "extends", "import",
            "export", "default", "from", "if", "else", "for", "while", "switch", "case", "try", "catch",
            "finally", "throw", "new", "null", "undefined", "true", "false", "this",
        ),
        "typescript" to setOf(
            "const", "let", "var", "function", "return", "async", "await", "class", "interface", "type",
            "extends", "implements", "import", "export", "default", "from", "if", "else", "for", "while",
            "try", "catch", "throw", "new", "null", "undefined", "true", "false", "private", "public", "readonly",
        ),
        "java" to setOf(
            "package", "import", "class", "interface", "enum", "public", "private", "protected", "static",
            "final", "void", "return", "if", "else", "for", "while", "switch", "case", "try", "catch",
            "finally", "throw", "throws", "new", "null", "true", "false", "extends", "implements",
        ),
        "json" to setOf("true", "false", "null"),
        "yaml" to setOf("true", "false", "null", "yes", "no"),
        "sql" to setOf(
            "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE", "CREATE",
            "TABLE", "INDEX", "JOIN", "LEFT", "ON", "ORDER", "BY", "GROUP", "LIMIT", "AND", "OR", "NOT", "NULL",
            "select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create", "table",
        ),
        "shell" to setOf("if", "then", "else", "fi", "for", "do", "done", "export", "local", "return", "echo"),
        "powershell" to setOf("param", "function", "if", "else", "foreach", "return", "try", "catch", "throw"),
    )

    private val TOKEN_REGEX = Regex(
        """(//[^\n]*|#[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|@[A-Za-z_][A-Za-z0-9_]*|\b\d+(?:\.\d+)?\b|\b[A-Za-z_][A-Za-z0-9_]*\b)"""
    )

    fun highlightCode(source: String, language: String): AnnotatedString {
        val lang = language.lowercase()
        val keywords = KEYWORDS_BY_LANG[lang] ?: KEYWORDS_BY_LANG["kotlin"].orEmpty()
        val capped = if (source.length > 80_000) source.take(80_000) + "\n… [vista resaltada acotada]" else source

        return buildAnnotatedString {
            append(capped)
            addStyle(SpanStyle(color = BASE_COLOR), 0, capped.length)

            for (match in TOKEN_REGEX.findAll(capped)) {
                val value = match.value
                val start = match.range.first
                val end = match.range.last + 1
                val style = when {
                    value.startsWith("//") || value.startsWith("/*") -> SpanStyle(color = COMMENT_COLOR)
                    value.startsWith("#") && lang in setOf("python", "yaml", "shell", "powershell", "toml", "ini") ->
                        SpanStyle(color = COMMENT_COLOR)
                    value.startsWith("\"") || value.startsWith("'") -> SpanStyle(color = STRING_COLOR)
                    value.startsWith("@") -> SpanStyle(color = ANNOTATION_COLOR)
                    value[0].isDigit() -> SpanStyle(color = NUMBER_COLOR)
                    value in keywords -> SpanStyle(color = KEYWORD_COLOR, fontWeight = FontWeight.SemiBold)
                    else -> null
                }
                if (style != null) {
                    addStyle(style, start, end)
                }
            }
        }
    }

    fun highlightDiff(diffText: String): AnnotatedString {
        return buildAnnotatedString {
            val lines = diffText.lines()
            lines.forEachIndexed { idx, line ->
                val color = when {
                    line.startsWith("+++") || line.startsWith("---") -> Color(0xFFFBBF24)
                    line.startsWith("@@") -> Color(0xFF38BDF8)
                    line.startsWith("+") -> Color(0xFF4ADE80)
                    line.startsWith("-") -> Color(0xFFF87171)
                    else -> BASE_COLOR
                }
                val start = length
                append(line)
                addStyle(SpanStyle(color = color), start, length)
                if (idx < lines.lastIndex) append("\n")
            }
        }
    }
}

fun formatFileSizeEs(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
