package com.nexusia.mobile.voice

/**
 * Limpia respuestas Markdown/técnicas para lectura natural en Android TextToSpeech.
 * Nunca inventa resúmenes ni altera el contenido real: cuando omite bloques extensos
 * de código o URLs técnicas, lo indica explícitamente al usuario.
 */
object SpeechTextSanitizer {
    private val FENCED_CODE_REGEX = Regex("```[\\s\\S]*?```")
    private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
    private val RAW_URL_REGEX = Regex("(https?|file)://\\S+", RegexOption.IGNORE_CASE)
    private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
    private val HEADING_OR_QUOTE_REGEX = Regex("(?m)^\\s{0,3}(#{1,6}|>|[-*+])\\s+")
    private val BOLD_ITALIC_REGEX = Regex("(\\*\\*|__|\\*|~~)")
    private val MULTISPACE_REGEX = Regex("\\s+")

    const val MAX_SPOKEN_CHARS = 1600

    fun sanitizeForSpeech(rawText: String): String {
        if (rawText.isBlank()) return ""

        var text = rawText
        var omittedCodeCount = 0
        text = FENCED_CODE_REGEX.replace(text) {
            omittedCodeCount += 1
            " Se ha omitido un bloque de código, disponible en pantalla. "
        }

        // Conservar el texto visible de enlaces Markdown y omitir URLs largas
        text = MARKDOWN_LINK_REGEX.replace(text) { match ->
            match.groupValues[1]
        }
        text = RAW_URL_REGEX.replace(text, "enlace en pantalla")
        text = INLINE_CODE_REGEX.replace(text) { match ->
            val inner = match.groupValues[1]
            if (inner.length > 48 || inner.contains("/") || inner.contains("\\")) {
                "referencia técnica en pantalla"
            } else {
                inner
            }
        }
        text = HEADING_OR_QUOTE_REGEX.replace(text, "")
        text = BOLD_ITALIC_REGEX.replace(text, "")
        text = MULTISPACE_REGEX.replace(text, " ").trim()

        if (text.isBlank() && omittedCodeCount > 0) {
            return "La respuesta contiene únicamente bloques de código. Puedes consultarlos en pantalla."
        }

        if (text.length > MAX_SPOKEN_CHARS) {
            val cut = text.substring(0, MAX_SPOKEN_CHARS)
            val lastSentence = cut.lastIndexOf('.').takeIf { it > MAX_SPOKEN_CHARS / 2 } ?: MAX_SPOKEN_CHARS
            return cut.substring(0, lastSentence).trimEnd('.', ' ') +
                ". El resto de la respuesta está disponible en pantalla."
        }
        return text
    }
}
