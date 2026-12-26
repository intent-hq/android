package dev.intentapp.android.voice

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.intent.core.protocol.RpcErrorCode
import dev.intent.core.protocol.session.RpcException
import dev.intent.core.protocol.session.RpcSession
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The connected server, or null without a connection. */
val LocalVoiceServer = staticCompositionLocalOf<VoiceServer?> { null }

data class VoiceServerOption(val engine: VoiceEngine, val model: String?)

/** The engine is not set up where the recording was sent. */
class VoiceEngineUnavailable(cause: Throwable? = null) :
    IOException("The voice model is not set up", cause)

/** Fails with [IOException]. */
fun interface VoiceRequests {
    suspend fun request(method: String, params: JsonObject, timeoutMillis: Long): JsonObject
}

/** The speech-to-text providers of one connected server. Use from the main thread. */
class VoiceServer(private val requests: VoiceRequests, private val runsWhisper: () -> Boolean) {
    constructor(session: RpcSession) : this(
        VoiceRequests { method, params, timeout ->
            try {
                session.request(method, params, timeout).await() as? JsonObject
                    ?: throw IOException("Invalid host response")
            } catch (error: TimeoutException) {
                throw IOException("The host did not answer", error)
            }
        },
        { session.serverCapabilities["localWhisper"] == JsonPrimitive(1) }
    )

    /** The models that are set up, the server's own choice first. Null when that is not known. */
    var options by mutableStateOf<List<VoiceServerOption>?>(null)
        private set

    suspend fun load() {
        options = try {
            coroutineScope {
                val selected = async { setting("voice.provider") }
                val found = listOf(
                    async { keyed(VoiceEngine.ElevenLabs) { "Scribe v2" } },
                    async { keyed(VoiceEngine.Fal, ::falModel) },
                    async { keyed(VoiceEngine.OpenAi) { setting("voice.openai.model") } },
                    async { if (runsWhisper()) whisper() else null }
                ).awaitAll().filterNotNull()
                val first = selected.await()
                found.sortedByDescending { it.engine.id == first }
            }
        } catch (error: IOException) {
            Log.w(TAG, "Voice providers could not be read: ${error.message}")
            null
        }
    }

    suspend fun transcribe(
        recording: VoiceRecording,
        engine: VoiceEngine,
        workspaceId: String?
    ): String {
        val audio = withContext(Dispatchers.Default) {
            Base64.getEncoder().encodeToString(recording.toWave())
        }
        val params = buildJsonObject {
            put("audio", audio)
            put("mimeType", "audio/wav")
            put("provider", engine.id)
            workspaceId?.let { put("workspaceId", it) }
        }
        val result = try {
            requests.request("voice.transcribe", params, TRANSCRIPTION_TIMEOUT)
        } catch (error: RpcException) {
            if (error.error.dataCode !in MISSING_SETUP) throw error
            options = null
            throw VoiceEngineUnavailable(error)
        }
        return result.transcript()
    }

    /** A set key comes back redacted. */
    private suspend fun keyed(
        engine: VoiceEngine,
        model: suspend () -> String?
    ): VoiceServerOption? = setting("voice.${engine.id}.apiKey")
        ?.takeIf { it.isNotEmpty() }
        ?.let { VoiceServerOption(engine, model()) }

    private suspend fun falModel(): String {
        val model = setting("voice.fal.model") ?: DEFAULT_FAL_MODEL
        return FAL_MODEL_NAMES[model] ?: model
    }

    private suspend fun whisper(): VoiceServerOption? {
        val catalog = try {
            requests.request("voice.whisperModels.list", JsonObject(emptyMap()), READ_TIMEOUT)
        } catch (_: RpcException) {
            return null
        }
        val selected = catalog.text("selected")
        val ready = (catalog["models"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .any { it.text("id") == selected && it.text("state") == "ready" }
        return VoiceServerOption(VoiceEngine.Whisper, selected).takeIf { ready }
    }

    /** Null also for a path that an older server does not know. */
    private suspend fun setting(path: String): String? = try {
        requests.request("settings.get", buildJsonObject { put("path", path) }, READ_TIMEOUT)
            .text("value")
    } catch (error: RpcException) {
        if (error.error.code != RpcErrorCode.INVALID_PARAMS) throw error
        null
    }

    private companion object {
        const val TAG = "VoiceServer"
        const val READ_TIMEOUT = 30_000L
        const val TRANSCRIPTION_TIMEOUT = 120_000L
        const val DEFAULT_FAL_MODEL = "fal-ai/elevenlabs/speech-to-text/scribe-v2"
        val MISSING_SETUP = setOf("voice-no-api-key", "voice-whisper-model-missing")
        val FAL_MODEL_NAMES = mapOf(
            DEFAULT_FAL_MODEL to "ElevenLabs Scribe v2",
            "fal-ai/elevenlabs/speech-to-text" to "ElevenLabs Scribe v1",
            "fal-ai/cohere-transcribe" to "Cohere Transcribe",
            "fal-ai/speech-to-text" to "NVIDIA Canary",
            "fal-ai/speech-to-text/turbo" to "NVIDIA Canary Turbo",
            "fal-ai/wizper" to "Wizper"
        )
    }
}

private fun JsonObject.transcript(): String =
    text("text")?.trim() ?: throw IOException("Invalid host response")

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
