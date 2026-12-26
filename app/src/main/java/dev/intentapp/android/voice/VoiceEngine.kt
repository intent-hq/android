package dev.intentapp.android.voice

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Where a recording becomes text. Server ids are the provider values of voice.transcribe. */
enum class VoiceEngine(val id: String, val title: String, val destination: String) {
    OnDevice("onDevice", "On this device", "English only. Your voice never leaves this device."),
    ElevenLabs("elevenlabs", "ElevenLabs", "Audio goes through your server to ElevenLabs."),
    Fal("fal", "fal.ai", "Audio goes through your server to fal.ai."),
    OpenAi("openai", "OpenAI", "Audio goes through your server to OpenAI."),
    Whisper("whisper", "Whisper on your server", "Audio goes to your server and stays there.")
}

/** The user's saved model for all connections. Null until the user chooses. */
class VoiceEngineChoice(context: Context) {
    private val preferences = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private var current by mutableStateOf(
        preferences.getString(KEY, null)?.let { id -> VoiceEngine.entries.find { it.id == id } }
    )

    var value: VoiceEngine?
        get() = current
        set(engine) {
            preferences.edit().putString(KEY, engine?.id).apply()
            current = engine
        }

    private companion object {
        const val KEY = "engine"
    }
}
