package com.nexusia.mobile

import com.nexusia.mobile.ui.components.ActivityProgressFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityProgressFormatterTest {

    @Test
    fun `oculta eventos internos de update_steps y traduce comandos largos a frase humana`() {
        assertNull(ActivityProgressFormatter.summarizeHumanAction("update_steps: Run update_steps [in_progress]"))
        assertNull(ActivityProgressFormatter.summarizeHumanAction("update_focus: Working"))

        val longPowershell = "run_command: \$h = (Get-FileHash 'releases\\nexus.apk'); git add .; git commit -m 'fix'; git push origin main"
        assertEquals(
            "Actualizando repositorio Git…",
            ActivityProgressFormatter.summarizeHumanAction(longPowershell),
        )

        val gradleCmd = "run_command: .\\gradlew.bat testDebugUnitTest assembleRelease"
        assertEquals(
            "Compilando y ejecutando pruebas en tu PC…",
            ActivityProgressFormatter.summarizeHumanAction(gradleCmd),
        )
    }

    @Test
    fun `formatLatestHumanStatus ignora update_steps al final y conserva la ultima accion util`() {
        val updates = listOf(
            "read_file: ConversationScreen.kt",
            "edit_file: ConversationScreen.kt",
            "update_steps: Run update_steps [in_progress]",
            "update_steps: Run update_steps [completed]",
        )
        assertEquals(
            "Aplicando cambios en el código…",
            ActivityProgressFormatter.formatLatestHumanStatus(updates, ""),
        )
    }

    @Test
    fun `formatCompactDetailLine colapsa saltos de linea y recorta textos extensos`() {
        val multiline = "run_command:\n" + "a".repeat(250)
        val compact = ActivityProgressFormatter.formatCompactDetailLine(multiline)
        assertTrue(compact.length <= 130)
        assertTrue(!compact.contains("\n"))
        assertTrue(compact.endsWith("…"))
    }

    @Test
    fun `formatElapsed formatea segundos y minutos`() {
        assertEquals("14 s", ActivityProgressFormatter.formatElapsed(14))
        assertEquals("2 min 5 s", ActivityProgressFormatter.formatElapsed(125))
    }
}
