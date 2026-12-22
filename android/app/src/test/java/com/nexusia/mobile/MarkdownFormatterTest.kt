package com.nexusia.mobile

import com.nexusia.mobile.ui.components.MarkdownFormatter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownFormatterTest {

    @Test
    fun `MarkdownFormatter elimina simbolos crudos y rutas file largas conservando el contenido`() {
        val raw = """
            ### Detalles a tener en cuenta
            - **Windows (`Nexus IA para Windows`)** en [desktop_gui.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/desktop_gui.py#L46-L75)
            - Comprueba `releases/latest` en *segundo plano*.
        """.trimIndent()

        val rendered = MarkdownFormatter.format(raw).text
        assertTrue(rendered.contains("Detalles a tener en cuenta"))
        assertTrue(rendered.contains("• Windows (Nexus IA para Windows) en desktop_gui.py"))
        assertTrue(rendered.contains("• Comprueba releases/latest en segundo plano."))
        assertFalse(rendered.contains("**"))
        assertFalse(rendered.contains("###"))
        assertFalse(rendered.contains("`"))
        assertFalse(rendered.contains("file:///"))
    }
}
