package dev.intentapp.android.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.concurrent.thread

internal class VoiceRecorder(context: Context) : VoiceCapture {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val chunks = mutableListOf<FloatArray>()
    private var record: AudioRecord? = null
    private var reader: Thread? = null
    private var focus: AudioFocusRequest? = null
    private var silenceCallback: AudioManager.AudioRecordingCallback? = null

    @Volatile private var recording = false

    override fun start(onLevel: (Double) -> Unit, onInterruption: () -> Unit) {
        try {
            requestFocus(onInterruption)
            val record = openMicrophone().also { this.record = it }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("Microphone is busy")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                silenceCallback = SilenceCallback(record.audioSessionId, onInterruption)
                    .also { record.registerAudioRecordingCallback(Executor(Runnable::run), it) }
            }
            recording = true
            reader = thread(name = "voice-recorder") { read(record, onLevel, onInterruption) }
        } catch (error: IOException) {
            stop()
            throw error
        }
    }

    override fun stop(): VoiceRecording {
        recording = false
        record?.run {
            silenceCallback?.let {
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.Q
                ) {
                    unregisterAudioRecordingCallback(it)
                }
            }
            if (recordingState == AudioRecord.RECORDSTATE_RECORDING) stop()
        }
        reader?.join()
        record?.release()
        focus?.let(audio::abandonAudioFocusRequest)
        record = null
        reader = null
        focus = null
        silenceCallback = null
        val samples = FloatArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(samples, offset)
            offset += chunk.size
        }
        chunks.clear()
        return VoiceRecording(samples, SAMPLE_RATE)
    }

    private fun requestFocus(onInterruption: () -> Unit) {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    onInterruption()
                }
            }
            .build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw IOException("Audio focus denied")
        }
        focus = request
    }

    // VoiceDictationController asks for the permission before it starts a capture.
    @SuppressLint("MissingPermission")
    private fun openMicrophone(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minimum <= 0) throw IOException("No microphone")
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            CHANNEL,
            ENCODING,
            maxOf(minimum, SAMPLE_RATE * Float.SIZE_BYTES)
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("Microphone is not available")
        }
        return record
    }

    private fun read(record: AudioRecord, onLevel: (Double) -> Unit, onInterruption: () -> Unit) {
        val buffer = FloatArray(CHUNK_SAMPLES)
        while (recording) {
            val count = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
            if (count < 0) {
                if (recording) onInterruption()
                return
            }
            if (count > 0) {
                chunks += buffer.copyOf(count)
                onLevel(VoiceLevel.normalized(buffer, count))
            }
        }
    }

    /** Android silences the microphone without an error when a call or another app takes it. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private class SilenceCallback(
        private val session: Int,
        private val onInterruption: () -> Unit
    ) : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            if (configs.any { it.clientAudioSessionId == session && it.isClientSilenced }) {
                onInterruption()
            }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 800
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_FLOAT
    }
}
