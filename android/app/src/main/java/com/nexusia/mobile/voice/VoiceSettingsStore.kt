package com.nexusia.mobile.voice

import android.content.Context
import android.content.SharedPreferences

interface VoiceSettingsStore {
    fun load(): VoiceSettings
    fun save(settings: VoiceSettings)
}

class SharedPreferencesVoiceSettingsStore(context: Context) : VoiceSettingsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): VoiceSettings {
        return VoiceSettings(
            languageTag = prefs.getString(KEY_LANGUAGE, "es-ES") ?: "es-ES",
            sendMode = VoiceSendMode.fromKey(prefs.getString(KEY_SEND_MODE, null)),
            autoSpeakResponses = prefs.getBoolean(KEY_AUTO_SPEAK, false),
            selectedVoiceName = prefs.getString(KEY_VOICE_NAME, null),
            speechRate = prefs.getFloat(KEY_RATE, 1.0f).coerceIn(0.6f, 1.8f),
            speechPitch = prefs.getFloat(KEY_PITCH, 1.0f).coerceIn(0.7f, 1.5f),
            hapticEnabled = prefs.getBoolean(KEY_HAPTIC, true),
            soundFeedbackEnabled = prefs.getBoolean(KEY_SOUND, true),
        )
    }

    override fun save(settings: VoiceSettings) {
        prefs.edit()
            .putString(KEY_LANGUAGE, settings.languageTag)
            .putString(KEY_SEND_MODE, settings.sendMode.storageKey)
            .putBoolean(KEY_AUTO_SPEAK, settings.autoSpeakResponses)
            .putString(KEY_VOICE_NAME, settings.selectedVoiceName)
            .putFloat(KEY_RATE, settings.speechRate.coerceIn(0.6f, 1.8f))
            .putFloat(KEY_PITCH, settings.speechPitch.coerceIn(0.7f, 1.5f))
            .putBoolean(KEY_HAPTIC, settings.hapticEnabled)
            .putBoolean(KEY_SOUND, settings.soundFeedbackEnabled)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "nexus_ia_voice_settings"
        private const val KEY_LANGUAGE = "language_tag"
        private const val KEY_SEND_MODE = "send_mode"
        private const val KEY_AUTO_SPEAK = "auto_speak"
        private const val KEY_VOICE_NAME = "voice_name"
        private const val KEY_RATE = "speech_rate"
        private const val KEY_PITCH = "speech_pitch"
        private const val KEY_HAPTIC = "haptic_enabled"
        private const val KEY_SOUND = "sound_feedback_enabled"
    }
}
