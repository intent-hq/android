package dev.intentapp.android.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Operations fail with [IOException]. */
interface VoiceTranscriber {
    val isInstalled: Boolean

    suspend fun install(onProgress: (Double) -> Unit)

    suspend fun prepare()

    suspend fun transcribe(recording: VoiceRecording): String

    suspend fun unload()

    suspend fun uninstall()
}

/** Runs NVIDIA Nemotron Speech Streaming English 0.6B on the CPU through sherpa-onnx. */
internal class NemotronTranscriber(context: Context) : VoiceTranscriber {
    private val files = VoiceModelFiles(
        File(context.noBackupFilesDir, "voice-model-${REVISION.take(REVISION_NAME_LENGTH)}"),
        "https://huggingface.co/$REPOSITORY/resolve/$REVISION",
        listOf(ENCODER, DECODER, JOINER, TOKENS)
    )
    private val mutex = Mutex()
    private var recognizer: OnlineRecognizer? = null

    // An unload during a transcription takes effect when the transcription ends.
    @Volatile private var keepsLoaded = false

    override val isInstalled get() = files.isInstalled

    override suspend fun install(onProgress: (Double) -> Unit) {
        try {
            files.download(onProgress)
            keepsLoaded = true
            useRecognizer { files.markInstalled() }
        } catch (error: CancellationException) {
            withContext(NonCancellable) { uninstall() }
            throw error
        }
    }

    override suspend fun prepare() {
        keepsLoaded = true
        useRecognizer {}
    }

    override suspend fun transcribe(recording: VoiceRecording): String = useRecognizer {
        val stream = it.createStream()
        try {
            stream.acceptWaveform(recording.samples, recording.sampleRate)
            // The decoder drops an unfinished 1120 ms chunk, so pad past the last word.
            val silence = (recording.sampleRate * TRAILING_SILENCE_SECONDS).toInt()
            stream.acceptWaveform(FloatArray(silence), recording.sampleRate)
            stream.inputFinished()
            while (it.isReady(stream)) {
                currentCoroutineContext().ensureActive()
                it.decode(stream)
            }
            it.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override suspend fun unload() {
        keepsLoaded = false
        mutex.withLock { release() }
    }

    override suspend fun uninstall() {
        keepsLoaded = false
        mutex.withLock {
            release()
            withContext(Dispatchers.IO) { files.delete() }
        }
    }

    private suspend fun <T> useRecognizer(action: suspend (OnlineRecognizer) -> T): T =
        withContext(Dispatchers.Default) {
            mutex.withLock {
                try {
                    currentCoroutineContext().ensureActive()
                    action(recognizer ?: load().also { recognizer = it })
                } finally {
                    if (!keepsLoaded) release()
                }
            }
        }

    private fun load(): OnlineRecognizer = try {
        OnlineRecognizer(
            config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURES),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = files.file(ENCODER.name).path,
                        decoder = files.file(DECODER.name).path,
                        joiner = files.file(JOINER.name).path
                    ),
                    tokens = files.file(TOKENS.name).path,
                    numThreads = THREADS,
                    debug = false
                ),
                enableEndpoint = false
            )
        )
    } catch (error: LinkageError) {
        throw IOException("The speech library is not available", error)
    } catch (error: IllegalArgumentException) {
        throw IOException("The speech model cannot be loaded", error)
    } catch (error: IllegalStateException) {
        throw IOException("The speech model cannot be loaded", error)
    }

    private fun release() {
        recognizer?.release()
        recognizer = null
    }

    private companion object {
        const val REPOSITORY =
            "csukuangfj2/sherpa-onnx-nemotron-speech-streaming-en-0.6b-1120ms-int8-2026-04-25"
        const val REVISION = "b0b6bae3da99ea3d81b315ba018e951501850c2c"
        const val REVISION_NAME_LENGTH = 8
        const val SAMPLE_RATE = 16_000
        const val FEATURES = 80
        const val THREADS = 4
        const val TRAILING_SILENCE_SECONDS = 1.2

        val ENCODER = VoiceModelFile(
            "encoder.int8.onnx",
            652_916_852,
            "7d2246da3c077e8b57698d398e09d8ca67f50de73b3468af397b22213ce72117"
        )
        val DECODER = VoiceModelFile(
            "decoder.int8.onnx",
            7_257_753,
            "0be9702c2f427a2b6bb241d298e0d3836a558de1f5b9fd3018f1cce6e2b3fa98"
        )
        val JOINER = VoiceModelFile(
            "joiner.int8.onnx",
            1_735_862,
            "a35eac38a22ebceb04d230ed7afe0d68f446ba6914a036b97f14fece95967e23"
        )
        val TOKENS = VoiceModelFile(
            "tokens.txt",
            8_952,
            "dc0b4584ab2e4ddbf888425c076c61b736e7356a015250db7d307e6f1a8188ff"
        )
    }
}
