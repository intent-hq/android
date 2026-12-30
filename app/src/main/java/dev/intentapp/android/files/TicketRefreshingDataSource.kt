package dev.intentapp.android.files

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketSource
import dev.intent.core.protocol.media.ResolvedMediaTicket
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CompletionException

internal const val STREAM_PLACEHOLDER_URI = "intent-media://stream"

/** Playback source for ExoPlayer: a local file or a live `/media/<ticket>` stream. */
sealed interface VideoPlaybackSource {
    data class LocalFile(val file: File) : VideoPlaybackSource

    data class RemoteStream(
        val mediaClient: MediaStreamClient,
        val workspaceId: String,
        val source: MediaTicketSource,
        val mimeType: String,
        val size: Long
    ) : VideoPlaybackSource
}

/**
 * Media3 [DataSource] backed by [OkHttpDataSource] and the pinned/system-CA [MediaStreamClient].
 * Resolves cached or freshly minted `/media/<ticket>` URLs on each [open] (including seeks) and
 * retries once with a newly minted ticket on HTTP 401 or 403.
 */
@OptIn(UnstableApi::class)
internal class TicketRefreshingDataSource(private val stream: VideoPlaybackSource.RemoteStream) :
    DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var delegate: OkHttpDataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val first = resolveTicket(forceRefresh = false)
        return try {
            openResolved(first, dataSpec)
        } catch (failure: HttpDataSource.InvalidResponseCodeException) {
            if (failure.responseCode != HttpURLConnection.HTTP_UNAUTHORIZED &&
                failure.responseCode != HttpURLConnection.HTTP_FORBIDDEN
            ) {
                throw failure
            }
            closeDelegate()
            val refreshed = resolveTicket(forceRefresh = true)
            openResolved(refreshed, dataSpec)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val active = delegate ?: throw IOException("Media data source is not open")
        return active.read(buffer, offset, length)
    }

    override fun getUri(): Uri = Uri.parse(STREAM_PLACEHOLDER_URI)

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        closeDelegate()
    }

    private fun resolveTicket(forceRefresh: Boolean): ResolvedMediaTicket = try {
        stream.mediaClient.resolveTicket(
            workspaceId = stream.workspaceId,
            source = stream.source,
            forceRefresh = forceRefresh
        )
    } catch (failure: IOException) {
        throw failure
    } catch (failure: CompletionException) {
        throw IOException("Cannot mint media streaming ticket", failure.cause ?: failure)
    } catch (failure: IllegalStateException) {
        throw IOException("Cannot mint media streaming ticket", failure)
    } catch (failure: IllegalArgumentException) {
        throw IOException("Cannot mint media streaming ticket", failure)
    }

    private fun openResolved(resolved: ResolvedMediaTicket, dataSpec: DataSpec): Long {
        closeDelegate()
        val client = stream.mediaClient.streamingHttpClient(resolved.endpoint.tlsConfig)
        val okHttpSource = OkHttpDataSource.Factory(client).createDataSource()
        listeners.forEach { okHttpSource.addTransferListener(it) }
        delegate = okHttpSource
        val targetSpec = dataSpec.buildUpon()
            .setUri(Uri.parse(resolved.url))
            .build()
        return okHttpSource.open(targetSpec)
    }

    private fun closeDelegate() {
        val active = delegate
        delegate = null
        if (active != null) {
            runCatching { active.close() }
        }
    }

    class Factory(private val stream: VideoPlaybackSource.RemoteStream) : DataSource.Factory {
        override fun createDataSource(): TicketRefreshingDataSource =
            TicketRefreshingDataSource(stream)
    }
}
