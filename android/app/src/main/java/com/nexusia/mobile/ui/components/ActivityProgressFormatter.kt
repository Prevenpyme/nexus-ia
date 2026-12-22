package com.nexusia.mobile.ui.components

/**
 * Convierte eventos técnicos crudos de herramientas del agente (p. ej. scripts largos de
 * `run_command` o `update_steps [in_progress]`) en frases breves y comprensibles en español
 * para mostrar el progreso inline dentro del chat sin bloquear la conversación.
 */
object ActivityProgressFormatter {

    fun summarizeHumanAction(rawLine: String): String? {
        val cleaned = rawLine.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return null

        val lower = cleaned.lowercase()

        // Filtrar ruido interno de gestión de checklist/foco que no aporta valor al usuario
        if (lower.startsWith("update_steps") || lower.startsWith("update_focus")) {
            return null
        }

        val toolName = cleaned.substringBefore(":").trim().lowercase()
        val detail = cleaned.substringAfter(":", "").trim()
        val detailLower = detail.lowercase()

        return when {
            toolName.contains("run_command") || toolName.contains("terminal") || toolName.contains("shell") -> {
                when {
                    detailLower.contains("gradlew") || detailLower.contains("assemble") || detailLower.contains("pytest") || detailLower.contains("unittest") || detailLower.contains("go test") ->
                        "Compilando y ejecutando pruebas en tu PC…"
                    detailLower.contains("gh release") ->
                        "Publicando actualización en GitHub…"
                    detailLower.contains("git ") ->
                        "Actualizando repositorio Git…"
                    detailLower.contains("pyinstaller") || detailLower.contains("iscc") ->
                        "Empaquetando instalador de Windows…"
                    else ->
                        "Ejecutando comando en tu PC…"
                }
            }
            toolName.contains("read_file") || toolName.contains("view_file") || toolName.contains("view_code") ->
                "Leyendo archivos del proyecto…"
            toolName.contains("edit_file") || toolName.contains("replace_file") || toolName.contains("multi_replace") ->
                "Aplicando cambios en el código…"
            toolName.contains("write_file") || toolName.contains("write_to_file") ->
                "Creando o actualizando archivo…"
            toolName.contains("grep") || toolName.contains("find_by_name") || toolName.contains("list_dir") || toolName.contains("search") ->
                "Buscando en el proyecto…"
            toolName.contains("web") ->
                "Consultando documentación…"
            else -> {
                val stripped = cleaned
                    .replace(Regex("\\[(in_progress|completed|pending|running)]", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (stripped.isEmpty()) null
                else if (stripped.length <= 72) stripped
                else stripped.take(69).trimEnd() + "…"
            }
        }
    }

    fun formatLatestHumanStatus(toolUpdates: List<String>, fallbackActivityLabel: String): String {
        for (i in toolUpdates.lastIndex downTo 0) {
            val human = summarizeHumanAction(toolUpdates[i])
            if (!human.isNullOrBlank()) return human
        }
        val cleanFallback = fallbackActivityLabel
            .trim()
            .replace(Regex("\\s+"), " ")
        return when {
            cleanFallback.isNotEmpty() && !cleanFallback.lowercase().startsWith("update_steps") ->
                if (cleanFallback.length <= 72) cleanFallback else cleanFallback.take(69).trimEnd() + "…"
            else -> "Antigravity está trabajando…"
        }
    }

    fun formatCompactDetailLine(rawLine: String): String {
        val singleLine = rawLine.trim().replace(Regex("\\s+"), " ")
        return if (singleLine.length <= 130) singleLine else singleLine.take(127).trimEnd() + "…"
    }

    fun formatElapsed(seconds: Long): String {
        val safe = seconds.coerceAtLeast(0L)
        return if (safe < 60L) {
            "${safe} s"
        } else {
            val mins = safe / 60L
            val rem = safe % 60L
            "${mins} min ${rem} s"
        }
    }
}
