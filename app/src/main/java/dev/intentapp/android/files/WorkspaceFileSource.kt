package dev.intentapp.android.files

import dev.intent.core.protocol.media.MediaDownloadResult
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketSource
import dev.intent.core.protocol.media.isMediaStreamFallbackEligible
import dev.intentapp.android.attachments.safeWorkspacePath
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

internal const val FILE_CHUNK_BYTES = 4 * 1024 * 1024
internal const val TEXT_MAX_BYTES = 5 * 1024 * 1024
internal const val IMAGE_MAX_BYTES = 32 * 1024 * 1024
internal const val IMAGE_MAX_EDGE = 2048

enum class WorkspacePreviewKind { TEXT, IMAGE, PDF, VIDEO, HTML, DOCUMENT, UNSUPPORTED }

internal const val DOCUMENT_MAX_BYTES = 200 * 1024 * 1024

internal fun previewByteLimit(kind: WorkspacePreviewKind): Int = when (kind) {
    WorkspacePreviewKind.TEXT, WorkspacePreviewKind.HTML -> TEXT_MAX_BYTES
    WorkspacePreviewKind.PDF, WorkspacePreviewKind.VIDEO, WorkspacePreviewKind.DOCUMENT ->
        DOCUMENT_MAX_BYTES
    else -> IMAGE_MAX_BYTES
}

fun workspacePreviewKind(path: String): WorkspacePreviewKind =
    when (path.substringAfterLast('.', "").lowercase()) {
        "png", "jpg", "jpeg", "gif", "webp" -> WorkspacePreviewKind.IMAGE
        "pdf" -> WorkspacePreviewKind.PDF
        "html", "htm" -> WorkspacePreviewKind.HTML
        "mp4", "webm", "mov", "m4v" -> WorkspacePreviewKind.VIDEO
        in officeMimeTypes -> WorkspacePreviewKind.DOCUMENT
        "zip", "gz", "tar",
        "woff", "woff2", "ttf", "exe", "so", "aar" ->
            WorkspacePreviewKind.UNSUPPORTED
        else -> WorkspacePreviewKind.TEXT
    }

private const val OPEN_XML = "application/vnd.openxmlformats-officedocument"

internal val officeMimeTypes = mapOf(
    "doc" to "application/msword",
    "docx" to "$OPEN_XML.wordprocessingml.document",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "$OPEN_XML.spreadsheetml.sheet",
    "ppt" to "application/vnd.ms-powerpoint",
    "pptx" to "$OPEN_XML.presentationml.presentation",
    "key" to "application/vnd.apple.keynote",
    "numbers" to "application/vnd.apple.numbers",
    "pages" to "application/vnd.apple.pages"
)

fun interface WorkspaceFileRpc {
    fun request(method: String, params: JsonObject): CompletableFuture<JsonElement>
}

/** Uses the paired RPC session and, when supported, pinned HTTP `/media/<ticket>` streaming. */
class WorkspaceFileSource(
    private val rpc: WorkspaceFileRpc,
    private val workspaceId: String,
    private val mediaClient: MediaStreamClient? = null
) {
    fun list(path: String): CompletableFuture<List<WorkspaceFileEntry>> = rpc.request(
        "file.list",
        params(path)
    ).thenApply { parseFileList(it, path) }

    /**
     * Prepares a direct `/media/<ticket>` ExoPlayer stream when the daemon advertises
     * `server.capabilities.mediaStream >= 1` and accepts the file's MIME type.
     * Returns null when the caller should fall back to JSON-RPC chunk downloads.
     */
    @Suppress("TooGenericExceptionCaught")
    fun prepareVideoStream(path: String): VideoPlaybackSource.RemoteStream? {
        require(safeWorkspacePath(path))
        val client = mediaClient?.takeIf { it.isAvailable } ?: return null
        val source = MediaTicketSource.File(path)
        return try {
            val resolved = client.resolveTicket(workspaceId, source)
            VideoPlaybackSource.RemoteStream(
                mediaClient = client,
                workspaceId = workspaceId,
                source = source,
                mimeType = resolved.ticket.mimeType,
                size = resolved.ticket.size
            )
        } catch (failure: Exception) {
            if (!failure.isMediaStreamFallbackEligible()) throw failure
            null
        }
    }

    @Suppress("TooGenericExceptionCaught") // Always remove incomplete downloads.
    fun download(path: String, directory: File, limit: Int): File {
        require(safeWorkspacePath(path))
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, path.substringAfterLast('/'))
        if (tryMediaHttpDownload(path, file, limit.toLong())) {
            return file
        }
        try {
            file.outputStream().use { output ->
                var offset = 0L
                var expected: Long? = null
                do {
                    val result = rpc.request(
                        "file.readChunk",
                        params(path, offset)
                    ).get().jsonObject
                    val size = result.getValue("size").jsonPrimitive.long
                    check(size in 0..limit.toLong()) { "File exceeds the preview size limit." }
                    check(expected == null || expected == size) {
                        "File changed during download. Retry."
                    }
                    expected = size
                    val content = result.getValue("content").jsonPrimitive.content
                    check(content.length <= MAX_ENCODED_CHUNK)
                    val bytes = Base64.getDecoder().decode(content)
                    check(bytes.size == result.getValue("bytesRead").jsonPrimitive.int)
                    check(bytes.size <= FILE_CHUNK_BYTES && bytes.size <= size - offset)
                    check(bytes.isNotEmpty() || offset == size)
                    output.write(bytes)
                    offset += bytes.size
                } while (offset < size)
            }
            return file
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun tryMediaHttpDownload(path: String, target: File, limit: Long): Boolean {
        val kind = workspacePreviewKind(path)
        val client = mediaClient?.takeIf {
            it.isAvailable &&
                (kind == WorkspacePreviewKind.IMAGE || kind == WorkspacePreviewKind.VIDEO)
        }
        return if (client == null) {
            false
        } else {
            try {
                client.downloadToFile(
                    workspaceId = workspaceId,
                    source = MediaTicketSource.File(path),
                    target = target,
                    maxBytes = limit
                ) is MediaDownloadResult.Downloaded
            } catch (failure: Exception) {
                target.delete()
                if (!failure.isMediaStreamFallbackEligible()) throw failure
                false
            }
        }
    }

    private fun params(path: String, offset: Long? = null) = buildJsonObject {
        put("workspaceId", workspaceId)
        put("path", path)
        offset?.let {
            put("offset", it)
            put("length", FILE_CHUNK_BYTES)
        }
    }
}

internal fun readWorkspaceText(file: File): String {
    check(file.length() <= TEXT_MAX_BYTES)
    val bytes = file.readBytes()
    check(0.toByte() !in bytes) { "This file contains binary data." }
    return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
}

private const val MAX_ENCODED_CHUNK = (FILE_CHUNK_BYTES + 2) / 3 * 4
