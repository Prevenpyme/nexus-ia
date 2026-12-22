package com.nexusia.mobile.voice

import java.text.Normalizer

/**
 * Comandos internos de control de Nexus IA Mobile invocados explícitamente con el prefijo "Nexus".
 * No implica escucha permanente ni activación por palabra clave: solo se evalúa cuando el usuario
 * pulsa manualmente el botón de micrófono.
 */
sealed class AppVoiceCommand {
    data class SelectProject(val query: String) : AppVoiceCommand()
    data object OpenLastConversation : AppVoiceCommand()
    data class CreateNewConversation(val title: String? = null) : AppVoiceCommand()
    data object ListActiveJobs : AppVoiceCommand()
    data object ReadLastResponse : AppVoiceCommand()
    data object ShowPendingApprovals : AppVoiceCommand()
    data object OpenNotifications : AppVoiceCommand()
    data object ReadNotifications : AppVoiceCommand()
    data object OpenSettings : AppVoiceCommand()

    /** Cualquier orden destructiva, cancelación o autorización sensible exige confirmación manual. */
    data class RequiresManualConfirmation(val actionSummaryEs: String, val rawText: String) : AppVoiceCommand()
}

object VoiceCommandParser {
    private val PREFIX_REGEX = Regex("^\\s*nexus\\b[,:\\s-]+(.+)$", RegexOption.IGNORE_CASE)

    fun parse(rawTranscript: String): AppVoiceCommand? {
        val trimmed = rawTranscript.trim()
        val match = PREFIX_REGEX.find(trimmed) ?: return null
        val bodyRaw = match.groupValues[1].trim()
        if (bodyRaw.isBlank()) return null

        val norm = normalize(bodyRaw)

        // Seguridad obligatoria: jamás ejecutar por voz autorizaciones, cancelaciones ni borrados
        if (Regex("\\b(autoriza|autorizar|aprueba|aprobar|rechaza|rechazar)\\b").containsMatchIn(norm)) {
            return AppVoiceCommand.RequiresManualConfirmation(
                actionSummaryEs = "Las autorizaciones sensibles no se ejecutan por voz. Abre Actividad para confirmar manualmente.",
                rawText = trimmed,
            )
        }
        if (norm.contains("cancela") || norm.contains("deten el trabajo") || norm.contains("elimina") || norm.contains("borra")) {
            return AppVoiceCommand.RequiresManualConfirmation(
                actionSummaryEs = "Las cancelaciones y eliminaciones requieren confirmación manual en pantalla.",
                rawText = trimmed,
            )
        }

        // Selección / cambio de proyecto
        val projectRegex = Regex(
            "^(?:selecciona|cambia(?:\\s+al)?|abre|usa|elige)\\s+(?:el\\s+)?proyecto\\s+(.+)$"
        )
        projectRegex.find(norm)?.let { m ->
            val target = m.groupValues[1].trim().trimEnd('.', ',', '?', '!')
            if (target.isNotEmpty()) {
                return AppVoiceCommand.SelectProject(target)
            }
        }

        // Abrir última conversación
        if ((norm.contains("abre") || norm.contains("ir a") || norm.contains("muestra")) &&
            norm.contains("ultima") && norm.contains("conversacion")
        ) {
            return AppVoiceCommand.OpenLastConversation
        }

        // Crear nueva conversación
        if ((norm.contains("crea") || norm.contains("nueva") || norm.contains("inicia")) &&
            norm.contains("conversacion")
        ) {
            val titled = Regex("conversacion(?:\\s+nueva)?\\s+(?:llamada|titulada|sobre)\\s+(.+)$").find(norm)
            val title = titled?.groupValues?.getOrNull(1)?.trim()?.replaceFirstChar { it.uppercase() }
            return AppVoiceCommand.CreateNewConversation(title = title)
        }

        // Consultar trabajos activos
        if ((norm.contains("trabajo") || norm.contains("trabajos") || norm.contains("cola") || norm.contains("actividad")) &&
            (norm.contains("activo") || norm.contains("dime") || norm.contains("muestra") || norm.contains("estado") || norm.contains("cuales"))
        ) {
            return AppVoiceCommand.ListActiveJobs
        }

        // Leer última respuesta
        if ((norm.contains("lee") || norm.contains("reproduce") || norm.contains("escucha")) &&
            norm.contains("ultima") && norm.contains("respuesta")
        ) {
            return AppVoiceCommand.ReadLastResponse
        }

        // Mostrar autorizaciones pendientes
        if ((norm.contains("muestra") || norm.contains("abre") || norm.contains("ver") || norm.contains("dime")) &&
            norm.contains("autorizacion")
        ) {
            return AppVoiceCommand.ShowPendingApprovals
        }

        // Notificaciones (abrir o leer resumen por voz)
        if (norm.contains("notificacion")) {
            if (norm.contains("lee") || norm.contains("cuanta") || norm.contains("dime")) {
                return AppVoiceCommand.ReadNotifications
            }
            return AppVoiceCommand.OpenNotifications
        }

        // Abrir configuración / ajustes
        if ((norm.contains("abre") || norm.contains("ir a") || norm.contains("muestra")) &&
            (norm.contains("configuracion") || norm.contains("ajustes"))
        ) {
            return AppVoiceCommand.OpenSettings
        }

        return null
    }

    fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase().trim(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("\\s+"), " ")
    }
}
