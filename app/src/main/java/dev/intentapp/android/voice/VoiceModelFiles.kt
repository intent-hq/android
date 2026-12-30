package dev.intentapp.android.voice

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class VoiceModelFile(val name: String, val size: Long, val sha256: String)

/** Downloads pinned model files. Only a verified file gets its final name. */
internal class VoiceModelFiles(
    private val directory: File,
    private val baseUrl: String,
    private val files: List<VoiceModelFile>
) {
    private val marker = File(directory, ".installed")
    private val totalSize = files.sumOf { it.size }

    val isInstalled: Boolean
        get() = marker.exists() && files.all { file(it.name).length() == it.size }

    fun file(name: String) = File(directory, name)

    suspend fun download(onProgress: (Double) -> Unit) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        var completed = 0L
        for (file in files) {
            if (file(file.name).length() != file.size) {
                fetch(file) { onProgress((completed + it).toDouble() / totalSize) }
            }
            completed += file.size
        }
        onProgress(1.0)
    }

    fun markInstalled() {
        if (!marker.exists() && !marker.createNewFile()) throw IOException("Cannot mark the model")
    }

    fun delete() {
        marker.delete()
        if (directory.exists() && !directory.deleteRecursively()) {
            throw IOException("Cannot delete the model")
        }
    }

    private suspend fun fetch(file: VoiceModelFile, onBytes: (Long) -> Unit) {
        val partial = File(directory, "${file.name}.part")
        if (partial.length() > file.size) partial.delete()
        if (partial.length() < file.size) transfer(file, partial, onBytes)
        verify(file, partial)
        if (!partial.renameTo(file(file.name))) throw IOException("Cannot save the model")
    }

    private suspend fun verify(file: VoiceModelFile, partial: File) {
        if (partial.length() != file.size) throw IOException("Incomplete download")
        if (sha256(partial) != file.sha256) {
            partial.delete()
            throw IOException("Checksum mismatch")
        }
    }

    private suspend fun transfer(file: VoiceModelFile, partial: File, onBytes: (Long) -> Unit) {
        val connection = URL("$baseUrl/${file.name}").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept-Encoding", "identity")
            val saved = partial.length()
            if (saved > 0) connection.setRequestProperty("Range", "bytes=$saved-")
            val status = connection.responseCode
            val resumes = saved > 0 && status == HttpURLConnection.HTTP_PARTIAL
            if (!resumes && status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status")
            val offset = if (resumes) saved else 0
            FileOutputStream(partial, resumes).use { output ->
                connection.inputStream.use { input ->
                    input.forEachChunk { buffer, count, read ->
                        if (offset + read > file.size) throw IOException("Unexpected size")
                        output.write(buffer, 0, count)
                        onBytes(offset + read)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            input.forEachChunk { buffer, count, _ -> digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun InputStream.forEachChunk(action: (ByteArray, Int, Long) -> Unit) {
        val buffer = ByteArray(BUFFER_SIZE)
        var read = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = read(buffer)
            if (count < 0) return
            read += count
            action(buffer, count, read)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000
        const val BUFFER_SIZE = 64 * 1024
    }
}
