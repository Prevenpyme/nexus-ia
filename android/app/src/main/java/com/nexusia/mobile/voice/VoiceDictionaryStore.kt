package com.nexusia.mobile.voice

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class VoiceDictionaryEntry(
    val id: String = UUID.randomUUID().toString(),
    val spokenTerm: String,
    val canonicalTerm: String,
    val projectId: String? = null,
)

data class DictionarySuggestion(
    val originalText: String,
    val suggestedText: String,
    val matchedRules: List<VoiceDictionaryEntry>,
    val containsSensitiveTokens: Boolean,
)

interface VoiceDictionaryStore {
    fun load(): List<VoiceDictionaryEntry>
    fun save(entries: List<VoiceDictionaryEntry>)
}

class InMemoryVoiceDictionaryStore(
    private var entries: List<VoiceDictionaryEntry> = defaultEntries(),
) : VoiceDictionaryStore {
    override fun load(): List<VoiceDictionaryEntry> = entries
    override fun save(entries: List<VoiceDictionaryEntry>) {
        this.entries = entries
    }

    companion object {
        fun defaultEntries(): List<VoiceDictionaryEntry> = listOf(
            VoiceDictionaryEntry(id = "dict-1", spokenTerm = "room command", canonicalTerm = "run_command"),
            VoiceDictionaryEntry(id = "dict-2", spokenTerm = "antigrabiti", canonicalTerm = "Antigravity"),
            VoiceDictionaryEntry(id = "dict-3", spokenTerm = "tail eskeil", canonicalTerm = "Tailscale"),
            VoiceDictionaryEntry(id = "dict-4", spokenTerm = "sandbox secundario", canonicalTerm = "Sandbox Secundario", projectId = "sandbox-pruebas-2"),
        )
    }
}

class SharedPreferencesVoiceDictionaryStore(context: Context) : VoiceDictionaryStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun load(): List<VoiceDictionaryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null)
        if (raw.isNullOrBlank()) {
            val defaults = InMemoryVoiceDictionaryStore.defaultEntries()
            save(defaults)
            return defaults
        }
        return runCatching { json.decodeFromString<List<VoiceDictionaryEntry>>(raw) }
            .getOrElse { InMemoryVoiceDictionaryStore.defaultEntries() }
    }

    override fun save(entries: List<VoiceDictionaryEntry>) {
        prefs.edit().putString(KEY_ENTRIES, json.encodeToString(entries)).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexus_ia_voice_dictionary"
        private const val KEY_ENTRIES = "entries_json"
    }
}

/**
 * Motor de sugerencias del diccionario personal de voz.
 * Regla de seguridad obligatoria: NUNCA modifica silenciosamente instrucciones sensibles
 * ni comandos técnicos; siempre genera una sugerencia explícita para que el usuario la acepte.
 */
object VoiceDictionaryEngine {
    private val SENSITIVE_KEYWORDS = listOf(
        "rm ", "del ", "format", "sudo", "chmod", "chown", "drop ", "delete ",
        "elimina", "borra", "run_command", "room command", "powershell", "cmd", "git push", "git reset",
    )

    fun buildSuggestion(
        transcript: String,
        entries: List<VoiceDictionaryEntry>,
    ): DictionarySuggestion? {
        if (transcript.isBlank() || entries.isEmpty()) return null
        var candidate = transcript
        val matched = mutableListOf<VoiceDictionaryEntry>()

        for (entry in entries) {
            val spoken = entry.spokenTerm.trim()
            val canonical = entry.canonicalTerm.trim()
            if (spoken.isEmpty() || canonical.isEmpty()) continue
            val regex = Regex("\\b${Regex.escape(spoken)}\\b", RegexOption.IGNORE_CASE)
            if (regex.containsMatchIn(candidate)) {
                candidate = regex.replace(candidate, Regex.escapeReplacement(canonical))
                matched.add(entry)
            }
        }
        if (matched.isEmpty() || candidate == transcript) return null

        val lower = (transcript + " " + candidate).lowercase()
        val sensitive = SENSITIVE_KEYWORDS.any { lower.contains(it) }
        return DictionarySuggestion(
            originalText = transcript,
            suggestedText = candidate,
            matchedRules = matched,
            containsSensitiveTokens = sensitive,
        )
    }
}
