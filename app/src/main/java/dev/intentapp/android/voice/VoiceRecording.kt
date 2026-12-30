package dev.intentapp.android.voice

import kotlin.math.log10
import kotlin.math.sqrt

/** Mono samples. They stay in memory and are never written to disk. */
class VoiceRecording(val samples: FloatArray, val sampleRate: Int) {
    val seconds: Double get() = samples.size.toDouble() / sampleRate
}

interface VoiceCapture {
    /** Calls back on any thread. Throws when the microphone is not available. */
    fun start(onLevel: (Double) -> Unit, onInterruption: () -> Unit)

    fun stop(): VoiceRecording
}

internal object VoiceLevel {
    private const val FLOOR_DECIBELS = -50.0
    private const val CEILING_DECIBELS = -12.0
    private const val DECIBELS_PER_DECADE = 20

    fun normalized(samples: FloatArray, count: Int): Double {
        var sum = 0.0
        for (index in 0 until count) sum += samples[index] * samples[index]
        if (sum <= 0) return 0.0
        val decibels = DECIBELS_PER_DECADE * log10(sqrt(sum / count))
        return ((decibels - FLOOR_DECIBELS) / (CEILING_DECIBELS - FLOOR_DECIBELS)).coerceIn(
            0.0,
            1.0
        )
    }
}
