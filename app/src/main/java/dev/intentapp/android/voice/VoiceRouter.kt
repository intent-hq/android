package dev.intentapp.android.voice

/** Picks the engine for one draft and sends recordings to it. Use from the main thread. */
class VoiceRouter(private val services: VoiceServices, private val workspaceId: String?) {
    var server: VoiceServer? = null

    /**
     * Null when the user must choose. A saved provider that this server lacks never
     * becomes another company; without any provider only the phone's own model is left.
     */
    suspend fun resolve(saved: VoiceEngine?): VoiceEngine? {
        val device = VoiceEngine.OnDevice.takeIf { services.model != null }
        val server = server
        if (server == null || (device != null && saved == device)) return device
        val provider = saved.takeUnless { it == VoiceEngine.OnDevice }
        if (provider == null || server.options == null) server.load()
        val options = server.options
        return when {
            options == null -> provider ?: device
            options.isEmpty() -> device
            else -> provider?.takeIf { choice -> options.any { it.engine == choice } }
        }
    }

    fun isReady(engine: VoiceEngine): Boolean =
        engine != VoiceEngine.OnDevice || services.model?.state == VoiceModelState.Installed

    suspend fun transcribe(recording: VoiceRecording, engine: VoiceEngine?): String =
        when (engine) {
            null -> throw VoiceEngineUnavailable()
            VoiceEngine.OnDevice -> {
                val model = services.model?.takeIf { it.state == VoiceModelState.Installed }
                    ?: throw VoiceEngineUnavailable()
                model.transcriber.transcribe(recording)
            }
            else -> {
                val server = server ?: throw VoiceEngineUnavailable()
                server.transcribe(recording, engine, workspaceId)
            }
        }
}
