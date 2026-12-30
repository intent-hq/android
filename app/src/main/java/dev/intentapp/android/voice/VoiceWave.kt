package dev.intentapp.android.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val HEADER_SIZE = 44
private const val HEADER_SIZE_AFTER_RIFF = 36
private const val FORMAT_SIZE = 16
private const val LINEAR_PCM: Short = 1
private const val CHANNELS: Short = 1

/** 16-bit mono WAV, the only format that Whisper on the server accepts. */
internal fun VoiceRecording.toWave(): ByteArray {
    val size = samples.size * Short.SIZE_BYTES
    val wave = ByteBuffer.allocate(HEADER_SIZE + size).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray())
        .putInt(HEADER_SIZE_AFTER_RIFF + size)
        .put("WAVEfmt ".toByteArray())
        .putInt(FORMAT_SIZE)
        .putShort(LINEAR_PCM)
        .putShort(CHANNELS)
        .putInt(sampleRate)
        .putInt(sampleRate * Short.SIZE_BYTES)
        .putShort(Short.SIZE_BYTES.toShort())
        .putShort(Short.SIZE_BITS.toShort())
        .put("data".toByteArray())
        .putInt(size)
    for (sample in samples) {
        wave.putShort((sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
    }
    return wave.array()
}
