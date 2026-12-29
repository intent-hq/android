package dev.intentapp.android.attachments

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.intent.core.protocol.attachments.AttachmentDownloadService
import dev.intent.core.protocol.attachments.AttachmentInfo
import dev.intent.core.protocol.attachments.AttachmentRpc
import dev.intent.core.protocol.media.MediaDownloadResult
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketSource
import dev.intent.core.protocol.media.isMediaStreamFallbackEligible
import dev.intentapp.android.files.VideoPlaybackSource
import dev.intentapp.android.files.officeMimeTypes
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

data class MediaReference(
    val name: String,
    val image: Boolean,
    val attachmentId: String? = null,
    val path: String? = null,
    val data: String? = null,
    val mimeType: String? = null,
    val asset: WorkspaceAsset? = null
)

fun interface MediaSource {
    fun load(reference: MediaReference): CompletableFuture<File>
}

interface StreamingMediaSource : MediaSource {
    fun resolveVideoStream(
        reference: MediaReference
    ): CompletableFuture<VideoPlaybackSource.RemoteStream?>
}

/**
 * Loads remote media via pinned `/media/<ticket>` HTTP when supported, reusing ETag/Cache-Control
 * metadata on disk, and falls back cleanly to JSON-RPC chunk reads on older daemons.
 */
@Suppress("TooManyFunctions")
class AttachmentMedia(
    private val rpc: AttachmentRpc,
    private val workspaceId: String,
    directory: File,
    scope: String,
    private val mediaClient: MediaStreamClient? = null
) : StreamingMediaSource {
    private val json = Json { ignoreUnknownKeys = true }
    private val downloads = AttachmentDownloadService(
        rpc = rpc,
        workspaceId = workspaceId,
        cacheDirectory = directory,
        cacheScope = scope,
        mediaClient = mediaClient
    )
    private val directory = File(directory, digest("$scope\u0000$workspaceId\u0000media"))

    override fun resolveVideoStream(
        reference: MediaReference
    ): CompletableFuture<VideoPlaybackSource.RemoteStream?> = CompletableFuture.supplyAsync {
        val client = mediaClient?.takeIf { it.isAvailable } ?: return@supplyAsync null
        val target = resolveTicketTarget(reference) ?: return@supplyAsync null
        mintStreamOrNull(client, target.first, target.second)
    }

    override fun load(reference: MediaReference): CompletableFuture<File> {
        reference.attachmentId?.let { return downloads.download(it) }
        return CompletableFuture.supplyAsync {
            synchronized(this) {
                check(directory.isDirectory || directory.mkdirs())
                val identity = referenceIdentity(reference)
                val target = File(directory, digest(identity))
                val metaFile = File(directory, "${target.name}.meta")
                val cachedMeta = if (target.isFile) readCacheMeta(metaFile) else null
                if (canReuseCachedDirectly(reference, target, cachedMeta)) {
                    return@supplyAsync target
                }
                loadIntoCache(reference, target, metaFile, cachedMeta)
            }
        }
    }

    private fun resolveTicketTarget(reference: MediaReference): Pair<String, MediaTicketSource>? =
        reference.mediaTicketTarget(workspaceId)
            ?: reference.attachmentId?.let(::resolveAttachmentTicketTarget)

    private fun resolveAttachmentTicketTarget(
        attachmentId: String
    ): Pair<String, MediaTicketSource> {
        val response = rpc.request(
            "file.getAttachmentInfo",
            buildJsonObject {
                put("workspaceId", workspaceId)
                put("attachmentId", attachmentId)
            }
        ).join()
        val info = json.decodeFromJsonElement(AttachmentInfo.serializer(), response)
        check(info.exists) { "Attachment file is missing" }
        check(info.attachmentId == attachmentId) { "Invalid attachment metadata" }
        check(
            info.path.startsWith(".intent/attachments/") &&
                info.path.split('/').none { it == ".." }
        ) {
            "Invalid attachment path"
        }
        return workspaceId to MediaTicketSource.File(info.path)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun mintStreamOrNull(
        client: MediaStreamClient,
        targetWorkspaceId: String,
        source: MediaTicketSource
    ): VideoPlaybackSource.RemoteStream? = try {
        val resolved = client.resolveTicket(targetWorkspaceId, source)
        VideoPlaybackSource.RemoteStream(
            mediaClient = client,
            workspaceId = targetWorkspaceId,
            source = source,
            mimeType = resolved.ticket.mimeType,
            size = resolved.ticket.size
        )
    } catch (failure: Exception) {
        if (!failure.isMediaStreamFallbackEligible()) throw failure
        null
    }

    private fun referenceIdentity(reference: MediaReference): String =
        reference.asset?.let { "asset\u0000${it.workspaceId}\u0000${it.assetId}" }
            ?: reference.path?.let { "file\u0000$it" }
            ?: "data\u0000${requireNotNull(reference.data)}"

    private fun canReuseCachedDirectly(
        reference: MediaReference,
        target: File,
        cachedMeta: CacheMeta?
    ): Boolean = when {
        !target.isFile -> false
        reference.asset != null -> cachedMeta == null || cachedMeta.immutable
        reference.path == null -> true
        cachedMeta?.immutable == true -> true
        else -> mediaClient?.isAvailable != true
    }

    @Suppress("ReturnCount")
    private fun loadIntoCache(
        reference: MediaReference,
        target: File,
        metaFile: File,
        cachedMeta: CacheMeta?
    ): File {
        val limit = cacheByteLimit(reference)
        val mediaTarget = reference.mediaTicketTarget(workspaceId)
        val client = mediaClient?.takeIf { it.isAvailable }
        if (client != null && mediaTarget != null) {
            val ifNoneMatch = cachedMeta?.etag?.takeIf { target.isFile }
            val result = tryHttpDownload(
                client = client,
                targetWorkspaceId = mediaTarget.first,
                source = mediaTarget.second,
                target = target,
                metaFile = metaFile,
                limit = limit,
                ifNoneMatch = ifNoneMatch,
                defaultImmutable = reference.asset != null
            )
            if (result != null) return result
            if (target.isFile) return target
        }
        return loadViaFallback(reference, target, limit)
    }

    private fun cacheByteLimit(reference: MediaReference): Long = if (reference.asset != null) {
        MAX_ASSET_BYTES.toLong()
    } else {
        dev.intentapp.android.files.previewByteLimit(mediaPreviewKind(reference)).toLong()
    }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private fun tryHttpDownload(
        client: MediaStreamClient,
        targetWorkspaceId: String,
        source: MediaTicketSource,
        target: File,
        metaFile: File,
        limit: Long,
        ifNoneMatch: String?,
        defaultImmutable: Boolean
    ): File? {
        val temporary = File.createTempFile("media-", ".part", directory)
        return try {
            when (
                val result = client.downloadToFile(
                    workspaceId = targetWorkspaceId,
                    source = source,
                    target = temporary,
                    maxBytes = limit,
                    ifNoneMatch = ifNoneMatch
                )
            ) {
                is MediaDownloadResult.NotModified -> {
                    val immutable = isImmutableCacheControl(result.cacheControl, defaultImmutable)
                    writeCacheMeta(metaFile, CacheMeta(result.etag ?: ifNoneMatch, immutable))
                    target
                }
                is MediaDownloadResult.Downloaded -> {
                    Files.move(
                        temporary.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    val immutable = isImmutableCacheControl(result.cacheControl, defaultImmutable)
                    writeCacheMeta(metaFile, CacheMeta(result.etag, immutable))
                    target
                }
            }
        } catch (failure: Exception) {
            if (!failure.isMediaStreamFallbackEligible()) throw failure
            null
        } finally {
            temporary.delete()
        }
    }

    private fun loadViaFallback(reference: MediaReference, target: File, limit: Long): File {
        val temporary = File.createTempFile("media-", ".part", directory)
        try {
            if (reference.asset != null) {
                readAsset(reference.asset, temporary)
            } else if (reference.path != null) {
                readPath(reference.path, temporary, limit)
            } else {
                val data = requireNotNull(reference.data)
                check(data.length <= MAX_ENCODED_BYTES)
                temporary.writeBytes(Base64.getDecoder().decode(data))
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return target
        } finally {
            temporary.delete()
        }
    }

    private fun readAsset(asset: WorkspaceAsset, target: File) {
        require(asset.isSafe())
        val response = rpc.request(
            "note.readAsset",
            buildJsonObject {
                put("workspaceId", asset.workspaceId)
                put("asset", asset.assetId)
            }
        ).join()
        if (response.isTruncated()) {
            readAssetChunks(asset, target)
            return
        }
        val encoded = response.getValue("data").jsonPrimitive.content
        check(encoded.length <= MAX_ENCODED_BYTES)
        val bytes = Base64.getDecoder().decode(encoded)
        check(bytes.size <= MAX_ASSET_BYTES)
        target.writeBytes(bytes)
    }

    private fun readAssetChunks(asset: WorkspaceAsset, target: File) {
        var offset = 0L
        var expectedSize: Long? = null
        target.outputStream().use { output ->
            do {
                val chunk = rpc.request(
                    "note.readAssetChunk",
                    buildJsonObject {
                        put("workspaceId", asset.workspaceId)
                        put("asset", asset.assetId)
                        put("offset", offset)
                        put("length", READ_BYTES)
                    }
                ).join()
                val size = chunk.getValue("size").jsonPrimitive.long
                check(
                    size in 0..MAX_ASSET_BYTES.toLong() &&
                        (expectedSize == null || expectedSize == size)
                )
                expectedSize = size
                val bytes = Base64.getDecoder().decode(
                    chunk.getValue("content").jsonPrimitive.content
                )
                check(bytes.size == chunk.getValue("bytesRead").jsonPrimitive.int)
                check(bytes.size <= READ_BYTES && offset + bytes.size <= size)
                check(bytes.isNotEmpty() || offset == size)
                output.write(bytes)
                offset += bytes.size
            } while (offset < requireNotNull(expectedSize))
        }
    }

    private fun readPath(path: String, target: File, limit: Long) {
        require(safeWorkspacePath(path))
        var offset = 0L
        var expectedSize: Long? = null
        target.outputStream().use { output ->
            do {
                val chunk = rpc.request(
                    "file.readChunk",
                    buildJsonObject {
                        put("workspaceId", workspaceId)
                        put("path", path)
                        put("offset", offset)
                        put("length", READ_BYTES)
                    }
                ).join()
                val size = chunk.getValue("size").jsonPrimitive.long
                check(size in 0..limit && (expectedSize == null || expectedSize == size))
                expectedSize = size
                val bytes = Base64.getDecoder().decode(
                    chunk.getValue("content").jsonPrimitive.content
                )
                check(bytes.size == chunk.getValue("bytesRead").jsonPrimitive.int)
                check(bytes.size <= READ_BYTES && offset + bytes.size <= size)
                check(bytes.isNotEmpty() || offset == size)
                output.write(bytes)
                offset += bytes.size
            } while (offset < requireNotNull(expectedSize))
        }
    }

    private fun readCacheMeta(metaFile: File): CacheMeta? = metaFile.takeIf { it.isFile }
        ?.let { runCatching { it.readLines(Charsets.UTF_8) }.getOrNull() }
        ?.let { lines ->
            CacheMeta(
                etag = lines.getOrNull(1)?.takeIf { it.isNotBlank() },
                immutable = lines.firstOrNull() == "1"
            )
        }

    private fun writeCacheMeta(metaFile: File, meta: CacheMeta) {
        val temp = File.createTempFile("meta-", ".part", directory)
        try {
            val content = "${if (meta.immutable) "1" else "0"}\n${meta.etag.orEmpty()}"
            temp.writeText(content, Charsets.UTF_8)
            Files.move(temp.toPath(), metaFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private data class CacheMeta(val etag: String?, val immutable: Boolean)
}

private fun JsonObject.isTruncated(): Boolean =
    this["truncated"]?.jsonPrimitive?.booleanOrNull == true

private fun isImmutableCacheControl(cacheControl: String?, defaultImmutable: Boolean): Boolean {
    if (cacheControl.isNullOrBlank()) return defaultImmutable
    val lowered = cacheControl.lowercase()
    return "immutable" in lowered && "no-cache" !in lowered && "no-store" !in lowered
}

fun safeWorkspacePath(path: String): Boolean = path.isNotBlank() &&
    !path.startsWith('/') &&
    '\\' !in path &&
    '\u0000' !in path &&
    path.split('/').none { it == ".." || it == "." || it.isEmpty() }

fun openMedia(context: Context, file: File, reference: MediaReference) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mediaMimeType(reference))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Open attachment"))
}

internal fun mediaMimeType(reference: MediaReference): String {
    val name = reference.path ?: reference.name
    return reference.mimeType
        ?: officeMimeTypes[name.substringAfterLast('.', "").lowercase()]
        ?: java.net.URLConnection.guessContentTypeFromName(name)
        ?: if (reference.image) "image/*" else "application/octet-stream"
}

private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
private const val READ_BYTES = 1024 * 1024
private const val MAX_ENCODED_BYTES = 40 * 1024 * 1024

private const val MAX_ASSET_BYTES = 32 * 1024 * 1024
