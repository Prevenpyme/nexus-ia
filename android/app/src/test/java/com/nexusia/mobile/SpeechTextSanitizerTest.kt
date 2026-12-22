package com.nexusia.mobile

import com.nexusia.mobile.voice.SpeechTextSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextSanitizerTest {

    @Test
    fun omitsFencedCodeBlocksHonestlyWithoutInventingSummaries() {
        val raw = """
            He comprobado el proyecto y todo funciona correctamente.

            ```kotlin
            fun secretImplementation() {
                println("código técnico extenso")
            }
            ```

            Puedes revisar los detalles cuando quieras.
        """.trimIndent()

        val spoken = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(spoken.contains("He comprobado el proyecto y todo funciona correctamente."))
        assertTrue(spoken.contains("Se ha omitido un bloque de código, disponible en pantalla."))
        assertTrue(spoken.contains("Puedes revisar los detalles cuando quieras."))
        assertFalse(spoken.contains("secretImplementation"))
        assertFalse(spoken.contains("```"))
    }

    @Test
    fun handlesCodeOnlyResponseCleanly() {
        val raw = "```python\nprint('hola')\n```"
        val spoken = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(spoken.contains("bloque de código"))
        assertFalse(spoken.contains("print"))
    }

    @Test
    fun replacesRawUrlsAndLongTechnicalInlinePaths() {
        val raw = "Consulta [la guía](https://desktop-j9dm6jh.tailfe2bd9.ts.net/docs) o https://example.com/a/b/c y revisa `C:\\Users\\emilio\\Desktop\\PROYECTOS\\NEXUS IA\\server\\main.py`."
        val spoken = SpeechTextSanitizer.sanitizeForSpeech(raw)
        assertTrue(spoken.contains("la guía"))
        assertTrue(spoken.contains("enlace en pantalla"))
        assertTrue(spoken.contains("referencia técnica en pantalla"))
        assertFalse(spoken.contains("https://"))
        assertFalse(spoken.contains("C:\\Users"))
    }

    @Test
    fun truncatesVeryLongResponsesWithExplicitScreenNotice() {
        val longText = "Esta es una frase de prueba bastante clara. ".repeat(60)
        val spoken = SpeechTextSanitizer.sanitizeForSpeech(longText)
        assertTrue(spoken.length <= SpeechTextSanitizer.MAX_SPOKEN_CHARS + 80)
        assertTrue(spoken.endsWith("El resto de la respuesta está disponible en pantalla."))
    }

    @Test
    fun returnsEmptyForBlankInput() {
        assertEquals("", SpeechTextSanitizer.sanitizeForSpeech("   \n\t  "))
    }
}
