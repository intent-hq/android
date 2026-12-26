package dev.intentapp.android.voice

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

enum class VoiceNotice { EngineUnavailable, MicrophoneDenied, NoSpeech, RecordingFailed }

sealed interface VoicePhase {
    data object Idle : VoicePhase
    data object ChoosingEngine : VoicePhase
    data object ConfirmingDownload : VoicePhase
    data object Starting : VoicePhase
    data class Recording(val startedAt: Long) : VoicePhase
    data object Transcribing : VoicePhase
    data class TranscriptionFailed(val recording: VoiceRecording) : VoicePhase
}

/**
 * One dictation session for one draft. It outlives the composer, so leaving the chat
 * does not lose the recording. Use from the main thread.
 */
class VoiceDictationController(
    val services: VoiceServices,
    val router: VoiceRouter,
    private val onTranscript: (String) -> Unit,
    private val scope: CoroutineScope = MainScope()
) {
    var phase by mutableStateOf<VoicePhase>(VoicePhase.Idle)
        private set
    var notice by mutableStateOf<VoiceNotice?>(null)
        private set
    var levels by mutableStateOf(emptyList<Double>())
        private set
    private val model = services.model
    private var engine: VoiceEngine? = null
    private var capture: VoiceCapture? = null
    private var work: Job? = null

    val isBusy: Boolean
        get() = phase is VoicePhase.Recording ||
            phase == VoicePhase.Starting ||
            phase == VoicePhase.Transcribing

    /** True while the session holds audio that has not become text yet. */
    val holdsRecording: Boolean get() = isBusy || phase is VoicePhase.TranscriptionFailed

    fun start(requestPermission: suspend () -> Boolean) {
        if (phase != VoicePhase.Idle) return
        notice = null
        phase = VoicePhase.Starting
        work = scope.launch {
            val engine = router.resolve(services.engine.value)
            when {
                engine == null && router.server?.options.isNullOrEmpty() ->
                    fail(VoiceNotice.EngineUnavailable)
                engine == null -> phase = VoicePhase.ChoosingEngine
                router.isReady(engine) -> record(engine, requestPermission)
                model?.state is VoiceModelState.Installing -> phase = VoicePhase.Idle
                else -> phase = VoicePhase.ConfirmingDownload
            }
        }
    }

    /** Answers the model question or the download question. The phone's model may download first. */
    fun choose(engine: VoiceEngine, requestPermission: suspend () -> Boolean) {
        if (phase != VoicePhase.ChoosingEngine && phase != VoicePhase.ConfirmingDownload) return
        services.engine.value = engine
        if (router.isReady(engine)) {
            phase = VoicePhase.Starting
            work = scope.launch { record(engine, requestPermission) }
        } else {
            phase = VoicePhase.Idle
            model?.install()
        }
    }

    fun dismissQuestion() {
        if (phase == VoicePhase.ChoosingEngine || phase == VoicePhase.ConfirmingDownload) {
            phase = VoicePhase.Idle
        }
    }

    /** Ends the recording and transcribes it. A capture that has not started is cancelled. */
    fun finish() {
        if (phase == VoicePhase.Starting) cancel()
        if (phase !is VoicePhase.Recording) return
        work?.cancel()
        val recording = stopCapture() ?: return
        if (recording.seconds < MINIMUM_SECONDS) {
            phase = VoicePhase.Idle
        } else {
            transcribe(recording) { engine }
        }
    }

    /** Uses the model saved now, so the user can change it after a failure. */
    fun retry() {
        val recording = (phase as? VoicePhase.TranscriptionFailed)?.recording ?: return
        transcribe(recording) { router.resolve(services.engine.value ?: engine) }
    }

    fun cancel() {
        work?.cancel()
        stopCapture()
        notice = null
        phase = VoicePhase.Idle
    }

    private suspend fun record(engine: VoiceEngine, requestPermission: suspend () -> Boolean) {
        if (!requestPermission()) {
            fail(VoiceNotice.MicrophoneDenied)
            return
        }
        val started = services.newCapture()
        try {
            started.start(
                onLevel = { level ->
                    scope.launch {
                        if (capture === started) levels = (levels + level).takeLast(LEVEL_COUNT)
                    }
                },
                onInterruption = { scope.launch { if (capture === started) finish() } }
            )
        } catch (error: IOException) {
            Log.w(TAG, "Voice recording failed: ${error.message}")
            fail(VoiceNotice.RecordingFailed)
            return
        }
        this.engine = engine
        capture = started
        phase = VoicePhase.Recording(SystemClock.elapsedRealtime())
        // Load the model while the user speaks. A failure shows when the transcription starts.
        if (engine == VoiceEngine.OnDevice) {
            scope.launch { runCatching { model?.transcriber?.prepare() } }
        }
        delay(MAXIMUM_MILLIS)
        finish()
    }

    private fun transcribe(recording: VoiceRecording, engine: suspend () -> VoiceEngine?) {
        phase = VoicePhase.Transcribing
        notice = null
        work = scope.launch {
            try {
                val text = router.transcribe(recording, engine())
                ensureActive()
                phase = VoicePhase.Idle
                if (text.isEmpty()) notice = VoiceNotice.NoSpeech else onTranscript(text)
            } catch (_: VoiceEngineUnavailable) {
                ensureActive()
                fail(VoiceNotice.EngineUnavailable, VoicePhase.TranscriptionFailed(recording))
            } catch (error: IOException) {
                ensureActive()
                // A provider's message can quote what the user said, so log only the type.
                Log.w(TAG, "Voice transcription failed: ${error.javaClass.simpleName}")
                fail(null, VoicePhase.TranscriptionFailed(recording))
            }
        }
    }

    private fun stopCapture(): VoiceRecording? {
        val recording = capture?.stop()
        capture = null
        levels = emptyList()
        return recording
    }

    private fun fail(reason: VoiceNotice?, next: VoicePhase = VoicePhase.Idle) {
        phase = next
        notice = reason
    }

    companion object {
        const val LEVEL_COUNT = 24
        private const val TAG = "VoiceDictation"
        private const val MINIMUM_SECONDS = 0.3
        private const val MAXIMUM_MILLIS = 120_000L
    }
}
