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

enum class VoiceNotice { MicrophoneDenied, NoSpeech, RecordingFailed }

sealed interface VoicePhase {
    data object Idle : VoicePhase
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
    val model: VoiceModelStore,
    private val newCapture: () -> VoiceCapture,
    private val onTranscript: (String) -> Unit,
    private val scope: CoroutineScope = MainScope()
) {
    var phase by mutableStateOf<VoicePhase>(VoicePhase.Idle)
        private set
    var notice by mutableStateOf<VoiceNotice?>(null)
        private set
    var levels by mutableStateOf(emptyList<Double>())
        private set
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
        when (model.state) {
            VoiceModelState.Failed, VoiceModelState.NotInstalled ->
                phase = VoicePhase.ConfirmingDownload
            is VoiceModelState.Installing -> Unit
            VoiceModelState.Installed -> {
                phase = VoicePhase.Starting
                work = scope.launch { record(requestPermission) }
            }
        }
    }

    fun confirmDownload() {
        if (phase != VoicePhase.ConfirmingDownload) return
        phase = VoicePhase.Idle
        model.install()
    }

    fun declineDownload() {
        if (phase == VoicePhase.ConfirmingDownload) phase = VoicePhase.Idle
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
            transcribe(recording)
        }
    }

    fun retry() {
        (phase as? VoicePhase.TranscriptionFailed)?.let { transcribe(it.recording) }
    }

    fun cancel() {
        work?.cancel()
        stopCapture()
        phase = VoicePhase.Idle
    }

    private suspend fun record(requestPermission: suspend () -> Boolean) {
        if (!requestPermission()) {
            fail(VoiceNotice.MicrophoneDenied)
            return
        }
        val started = newCapture()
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
        capture = started
        phase = VoicePhase.Recording(SystemClock.elapsedRealtime())
        // Load the model while the user speaks. A failure shows when the transcription starts.
        scope.launch { runCatching { model.transcriber.prepare() } }
        delay(MAXIMUM_MILLIS)
        finish()
    }

    private fun transcribe(recording: VoiceRecording) {
        phase = VoicePhase.Transcribing
        work = scope.launch {
            try {
                val text = model.transcriber.transcribe(recording)
                ensureActive()
                phase = VoicePhase.Idle
                if (text.isEmpty()) notice = VoiceNotice.NoSpeech else onTranscript(text)
            } catch (error: IOException) {
                ensureActive()
                Log.w(TAG, "Voice transcription failed: ${error.message}")
                phase = VoicePhase.TranscriptionFailed(recording)
            }
        }
    }

    private fun stopCapture(): VoiceRecording? {
        val recording = capture?.stop()
        capture = null
        levels = emptyList()
        return recording
    }

    private fun fail(reason: VoiceNotice) {
        phase = VoicePhase.Idle
        notice = reason
    }

    companion object {
        const val LEVEL_COUNT = 24
        private const val TAG = "VoiceDictation"
        private const val MINIMUM_SECONDS = 0.3
        private const val MAXIMUM_MILLIS = 120_000L
    }
}
