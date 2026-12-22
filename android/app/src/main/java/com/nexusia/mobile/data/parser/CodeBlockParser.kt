package com.nexusia.mobile.data.parser

sealed class MessageBlock {
    data class PlainText(val text: String) : MessageBlock()
    data class CodeBlock(val language: String, val code: String) : MessageBlock()
}

/** Divide respuestas Markdown en texto normal y bloques de código delimitados por ```. */
object CodeBlockParser {
    private val FENCE_REGEX = Regex("```([a-zA-Z0-9_+\\-#.]*)\\s*\\n([\\s\\S]*?)```")

    fun parse(content: String): List<MessageBlock> {
        if (content.isEmpty()) return emptyList()
        val blocks = mutableListOf<MessageBlock>()
        var cursor = 0

        for (match in FENCE_REGEX.findAll(content)) {
            val start = match.range.first
            if (start > cursor) {
                val plain = content.substring(cursor, start).trim()
                if (plain.isNotEmpty()) {
                    blocks.add(MessageBlock.PlainText(plain))
                }
            }
            val lang = match.groupValues[1].trim()
            val code = match.groupValues[2].trimEnd('\n', '\r')
            blocks.add(MessageBlock.CodeBlock(language = lang, code = code))
            cursor = match.range.last + 1
        }

        if (cursor < content.length) {
            val tail = content.substring(cursor).trim()
            if (tail.isNotEmpty()) {
                blocks.add(MessageBlock.PlainText(tail))
            }
        }
        return blocks
    }
}
