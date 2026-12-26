package dev.intentapp.android.voice

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

sealed interface VoiceModelState {
    data object NotInstalled : VoiceModelState
    data class Installing(val fraction: Double) : VoiceModelState
    data object Installed : VoiceModelState
    data object Failed : VoiceModelState
}

/** Use from the main thread. */
class VoiceModelStore(
    val transcriber: VoiceTranscriber,
    private val scope: CoroutineScope = MainScope()
) {
    var state by mutableStateOf(
        if (transcriber.isInstalled) VoiceModelState.Installed else VoiceModelState.NotInstalled
    )
        private set
    private var installation: Job? = null

    fun install() {
        if (state != VoiceModelState.NotInstalled && state != VoiceModelState.Failed) return
        state = VoiceModelState.Installing(0.0)
        val previous = installation
        installation = scope.launch {
            previous?.cancelAndJoin()
            var reported = 0.0
            try {
                transcriber.install { fraction ->
                    if (fraction - reported >= PROGRESS_STEP || fraction >= 1) {
                        reported = fraction
                        scope.launch { report(fraction) }
                    }
                }
                state = VoiceModelState.Installed
            } catch (error: IOException) {
                ensureActive()
                Log.w(TAG, "Voice model install failed: ${error.message}")
                state = VoiceModelState.Failed
            }
        }
    }

    fun cancelInstall() {
        if (state !is VoiceModelState.Installing) return
        installation?.cancel()
        state = VoiceModelState.NotInstalled
    }

    fun uninstall() {
        if (state != VoiceModelState.Installed) return
        state = VoiceModelState.NotInstalled
        installation = scope.launch {
            try {
                transcriber.uninstall()
            } catch (error: IOException) {
                Log.w(TAG, "Voice model removal failed: ${error.message}")
            }
        }
    }

    fun unload() {
        scope.launch { transcriber.unload() }
    }

    private fun report(fraction: Double) {
        val current = state as? VoiceModelState.Installing ?: return
        if (fraction > current.fraction) state = VoiceModelState.Installing(fraction)
    }

    private companion object {
        const val TAG = "VoiceModel"
        const val PROGRESS_STEP = 0.005
    }
}
