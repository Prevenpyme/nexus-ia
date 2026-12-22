package com.nexusia.mobile

import com.nexusia.mobile.data.parser.CodeBlockParser
import com.nexusia.mobile.data.parser.MessageBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockParserTest {
    @Test
    fun parsesPlainTextAndFencedCodeBlocks() {
        val input = """
            Aquí tienes el ejemplo:
            ```kotlin
            fun saludo() = "Hola Nexus IA"
            ```
            Fin del mensaje.
        """.trimIndent()

        val blocks = CodeBlockParser.parse(input)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MessageBlock.PlainText)
        val code = blocks[1] as MessageBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("fun saludo() = \"Hola Nexus IA\"", code.code)
        assertEquals("Fin del mensaje.", (blocks[2] as MessageBlock.PlainText).text)
    }

    @Test
    fun handlesPlainTextWithoutFences() {
        val blocks = CodeBlockParser.parse("Respuesta simple sin código.")
        assertEquals(1, blocks.size)
        assertEquals("Respuesta simple sin código.", (blocks[0] as MessageBlock.PlainText).text)
    }
}
