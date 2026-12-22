package com.nexusia.mobile.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.ui.theme.NexusColors

/**
 * Formatea texto Markdown de Antigravity en un AnnotatedString limpio y legible
 * como una conversación humana (sin símbolos **, ###, `, ni rutas file:///C:/... crudas).
 * Conserva íntegramente el contenido original de la IA sin resumir ni alterar datos.
 */
object MarkdownFormatter {

    // Orden de prioridad en línea: enlace [texto](url), código `...`, negrita **...**, cursiva *...*
    private val INLINE_TOKEN_REGEX = Regex(
        """\[([^\]]+)\]\(([^)]+)\)|`([^`]+)`|\*\*([^*]+)\*\*|__([^_]+)__|\*([^*\n]+)\*"""
    )

    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+)$""")
    private val BULLET_REGEX = Regex("""^(\s*)[-*]\s+(.+)$""")
    private val HR_REGEX = Regex("""^\s*([-*_]){3,}\s*$""")

    fun format(raw: String): AnnotatedString {
        val lines = raw.replace("\r\n", "\n").split("\n")
        return buildAnnotatedString {
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                when {
                    HR_REGEX.matches(trimmed) -> {
                        // Separador limpio sin guiones crudos
                    }
                    HEADING_REGEX.matches(trimmed) -> {
                        val m = HEADING_REGEX.matchEntire(trimmed)!!
                        val level = m.groupValues[1].length
                        val titleText = m.groupValues[2].trim()
                        val start = length
                        appendInlineFormatted(titleText)
                        addStyle(
                            style = SpanStyle(
                                fontWeight = FontWeight.Bold,
                                fontSize = if (level <= 2) 16.sp else 15.sp,
                                color = NexusColors.ElectricBlue,
                            ),
                            start = start,
                            end = length,
                        )
                    }
                    BULLET_REGEX.matches(line) -> {
                        val m = BULLET_REGEX.matchEntire(line)!!
                        val indentSpaces = m.groupValues[1].length
                        val bullet = if (indentSpaces >= 2) "   ◦ " else "• "
                        val startBullet = length
                        append(bullet)
                        addStyle(
                            style = SpanStyle(color = NexusColors.VioletBright, fontWeight = FontWeight.Bold),
                            start = startBullet,
                            end = length,
                        )
                        appendInlineFormatted(m.groupValues[2])
                    }
                    trimmed.startsWith("> ") -> {
                        val start = length
                        append("│ ")
                        appendInlineFormatted(trimmed.removePrefix("> ").trim())
                        addStyle(
                            style = SpanStyle(fontStyle = FontStyle.Italic, color = NexusColors.TextMuted),
                            start = start,
                            end = length,
                        )
                    }
                    else -> {
                        appendInlineFormatted(line)
                    }
                }
                if (idx < lines.lastIndex) {
                    append("\n")
                }
            }
        }
    }

    private fun AnnotatedString.Builder.appendInlineFormatted(text: String) {
        var cursor = 0
        for (match in INLINE_TOKEN_REGEX.findAll(text)) {
            if (match.range.first > cursor) {
                append(text.substring(cursor, match.range.first))
            }
            val linkLabel = match.groups[1]?.value
            val inlineCode = match.groups[3]?.value
            val boldStar = match.groups[4]?.value
            val boldUnder = match.groups[5]?.value
            val italicStar = match.groups[6]?.value

            when {
                linkLabel != null -> {
                    // Oculta rutas gigantes (file:///C:/...) y deja solo el nombre legible
                    val cleanLabel = linkLabel.trim().removeSurrounding("`")
                    val s = length
                    append(cleanLabel)
                    addStyle(
                        style = SpanStyle(
                            color = NexusColors.ElectricBlue,
                            fontWeight = FontWeight.Medium,
                        ),
                        start = s,
                        end = length,
                    )
                }
                inlineCode != null -> {
                    val s = length
                    append(inlineCode)
                    addStyle(
                        style = SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = Color(0xFFBAE6FD),
                            background = NexusColors.CodeBg,
                        ),
                        start = s,
                        end = length,
                    )
                }
                boldStar != null || boldUnder != null -> {
                    val content = boldStar ?: boldUnder.orEmpty()
                    val s = length
                    appendInlineFormatted(content)
                    addStyle(
                        style = SpanStyle(fontWeight = FontWeight.Bold, color = NexusColors.TextPrimary),
                        start = s,
                        end = length,
                    )
                }
                italicStar != null -> {
                    val s = length
                    append(italicStar)
                    addStyle(
                        style = SpanStyle(fontStyle = FontStyle.Italic),
                        start = s,
                        end = length,
                    )
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}
