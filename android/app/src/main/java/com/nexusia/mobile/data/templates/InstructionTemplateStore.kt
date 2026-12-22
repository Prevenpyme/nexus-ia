package com.nexusia.mobile.data.templates

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class InstructionTemplate(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val prompt: String,
    val favorite: Boolean = false,
)

interface InstructionTemplateStore {
    fun load(): List<InstructionTemplate>
    fun save(templates: List<InstructionTemplate>)
}

class InMemoryInstructionTemplateStore(
    private var items: List<InstructionTemplate> = defaultTemplates(),
) : InstructionTemplateStore {
    override fun load(): List<InstructionTemplate> = items
    override fun save(templates: List<InstructionTemplate>) {
        items = templates
    }

    companion object {
        fun defaultTemplates(): List<InstructionTemplate> = listOf(
            InstructionTemplate(
                id = "tpl-1",
                title = "Revisar errores del proyecto",
                prompt = "Revisa los posibles errores de compilación, lógica o configuración en este proyecto y dame un resumen claro antes de aplicar cambios.",
                favorite = true,
            ),
            InstructionTemplate(
                id = "tpl-2",
                title = "Ejecutar las pruebas",
                prompt = "Ejecuta la suite de pruebas del proyecto e indícame qué pruebas pasaron y cuáles fallaron.",
                favorite = true,
            ),
            InstructionTemplate(
                id = "tpl-3",
                title = "Revisar la seguridad",
                prompt = "Realiza una revisión de seguridad del proyecto comprobando credenciales, permisos, validaciones y dependencias sin modificar archivos todavía.",
                favorite = false,
            ),
            InstructionTemplate(
                id = "tpl-4",
                title = "Actualizar la documentación",
                prompt = "Propón los cambios necesarios para actualizar la documentación del proyecto acorde al estado actual del código.",
                favorite = false,
            ),
            InstructionTemplate(
                id = "tpl-5",
                title = "Analizar cambios pendientes",
                prompt = "Analiza los cambios pendientes o archivos modificados recientemente en este proyecto y resume su impacto.",
                favorite = false,
            ),
            InstructionTemplate(
                id = "tpl-6",
                title = "Generar un informe de estado",
                prompt = "Genera un informe conciso del estado actual del proyecto, tareas completadas y próximos pasos recomendados.",
                favorite = false,
            ),
            InstructionTemplate(
                id = "tpl-7",
                title = "Continuar con el trabajo pendiente",
                prompt = "Revisa el último estado del proyecto y propón cómo continuar con el trabajo pendiente paso a paso.",
                favorite = false,
            ),
        )
    }
}

class SharedPreferencesInstructionTemplateStore(context: Context) : InstructionTemplateStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun load(): List<InstructionTemplate> {
        val raw = prefs.getString(KEY_TEMPLATES, null)
        if (raw.isNullOrBlank()) {
            val defaults = InMemoryInstructionTemplateStore.defaultTemplates()
            save(defaults)
            return defaults
        }
        return runCatching { json.decodeFromString<List<InstructionTemplate>>(raw) }
            .getOrElse { InMemoryInstructionTemplateStore.defaultTemplates() }
    }

    override fun save(templates: List<InstructionTemplate>) {
        prefs.edit().putString(KEY_TEMPLATES, json.encodeToString(templates)).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexus_ia_instruction_templates"
        private const val KEY_TEMPLATES = "templates_json"
    }
}
