package dev.intentapp.android.attachments

import dev.intentapp.android.files.VideoPlaybackSource
import dev.intentapp.android.files.WorkspacePreviewKind
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MediaLoadState(
    val file: File? = null,
    val stream: VideoPlaybackSource.RemoteStream? = null,
    val loading: Boolean = false,
    val error: String? = null
) {
    val ready: Boolean get() = file != null || stream != null
}

class MediaLoadStore(private val source: MediaSource, private val reference: MediaReference) :
    Closeable {
    private val mutableState = MutableStateFlow(MediaLoadState())
    val state = mutableState.asStateFlow()
    private var closed = false

    @Synchronized
    fun load() {
        if (closed || state.value.loading) return
        mutableState.value = MediaLoadState(loading = true)
        if (mediaPreviewKind(reference) == WorkspacePreviewKind.VIDEO &&
            source is StreamingMediaSource
        ) {
            source.resolveVideoStream(reference).whenComplete { stream, error ->
                if (error != null) {
                    publish(MediaLoadState(error = LOAD_ERROR_MESSAGE))
                } else if (stream != null) {
                    publish(MediaLoadState(stream = stream))
                } else {
                    loadFile()
                }
            }
        } else {
            loadFile()
        }
    }

    private fun loadFile() {
        source.load(reference).whenComplete { file, error ->
            publish(
                if (error != null) {
                    MediaLoadState(error = LOAD_ERROR_MESSAGE)
                } else {
                    MediaLoadState(file = file)
                }
            )
        }
    }

    @Synchronized
    private fun publish(next: MediaLoadState) {
        if (!closed) mutableState.value = next
    }

    @Synchronized
    override fun close() {
        closed = true
    }

    private companion object {
        const val LOAD_ERROR_MESSAGE = "Cannot load attachment. Retry."
    }
}
