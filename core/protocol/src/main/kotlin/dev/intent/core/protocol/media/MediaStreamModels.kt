package dev.intent.core.protocol.media

import dev.intent.core.protocol.MediaTlsConfig
import dev.intent.core.protocol.session.RpcException
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val MEDIA_PATH_PREFIX = "/media/"
private const val RPC_METHOD_NOT_FOUND = -32601
private const val RPC_INVALID_PARAMS = -32602
private const val HTTP_UNSUPPORTED_MEDIA_TYPE = 415

/** Parses exact integer `server.capabilities.mediaStream`, or null when absent/invalid. */
fun JsonObject.mediaStreamCapability(): Int? = (this["mediaStream"] as? JsonPrimitive)
    ?.takeUnless { it.isString }
    ?.content
    ?.toIntOrNull()

/** True when the daemon advertises `server.capabilities.mediaStream >= 1`. */
fun JsonObject.supportsMediaStream(): Boolean = (mediaStreamCapability() ?: 0) >= 1

/** Wire `source` payload for `media.mintTicket` (PROTOCOL §5.9). */
sealed class MediaTicketSource {
    abstract fun toJsonObject(): JsonObject

    internal abstract fun cacheKey(workspaceId: String): String

    data class File(val path: String, val gitRootId: String? = null) : MediaTicketSource() {
        init {
            require(path.isNotBlank()) { "Media file path is required" }
        }

        override fun toJsonObject(): JsonObject = buildJsonObject {
            put("kind", "file")
            put("path", path)
            gitRootId?.takeIf { it.isNotBlank() }?.let { put("gitRootId", it) }
        }

        override fun cacheKey(workspaceId: String): String =
            "$workspaceId\u0000file\u0000$path\u0000${gitRootId.orEmpty()}"
    }

    data class Asset(val assetId: String) : MediaTicketSource() {
        init {
            require(assetId.isNotBlank()) { "Media assetId is required" }
        }

        override fun toJsonObject(): JsonObject = buildJsonObject {
            put("kind", "asset")
            put("assetId", assetId)
        }

        override fun cacheKey(workspaceId: String): String = "$workspaceId\u0000asset\u0000$assetId"
    }
}

/** Wire request params for `media.mintTicket`. */
data class MediaMintTicketParams(val workspaceId: String, val source: MediaTicketSource) {
    init {
        require(workspaceId.isNotBlank()) { "workspaceId is required" }
    }

    fun toJsonObject(): JsonObject = buildJsonObject {
        put("workspaceId", workspaceId)
        put("source", source.toJsonObject())
    }
}

/** Wire response from `media.mintTicket` (PROTOCOL §2.8, §5.9). */
@Serializable
data class MintedMediaTicket(
    val ticket: String,
    val path: String,
    val expiresAt: String,
    val mimeType: String,
    val size: Long,
    val etag: String
) {
    init {
        require(ticket.isNotBlank()) { "Media ticket is required" }
        require(
            path.startsWith(MEDIA_PATH_PREFIX) &&
                path.length > MEDIA_PATH_PREFIX.length &&
                !path.contains("..") &&
                path.none { it.isWhitespace() || it == '?' || it == '#' }
        ) {
            "Invalid media ticket path"
        }
        require(size >= 0L) { "Invalid media size" }
    }

    /** Never expose raw ticket secrets in logs or diagnostics (PROTOCOL §1.5, §2.8). */
    override fun toString(): String = "MintedMediaTicket(path=/media/<redacted>, " +
        "mimeType=$mimeType, size=$size, etag=$etag, expiresAt=$expiresAt)"
}

/** Target HTTPS base URL and TLS posture for `/media/<ticket>` requests. */
data class MediaEndpoint(val baseUrl: String, val tlsConfig: MediaTlsConfig) {
    val normalizedBaseUrl: String = baseUrl.trimEnd('/')

    init {
        require(normalizedBaseUrl.startsWith("https://")) {
            "Only HTTPS media endpoints are supported"
        }
        val uri = URI(normalizedBaseUrl)
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "Media endpoint must not include credentials, query, or fragment"
        }
    }
}

/** Converts a `wss://<host>:<port>/ws` endpoint into its `https://<host>:<port>` media base URL. */
fun mediaBaseUrlFromWebSocketEndpoint(wsEndpoint: String): String {
    require(wsEndpoint.startsWith("wss://")) { "Only WSS endpoints can derive HTTPS media URLs" }
    val uri = URI(wsEndpoint)
    require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
        "Invalid WebSocket endpoint"
    }
    val basePath = uri.path.orEmpty().removeSuffix("/ws").trimEnd('/')
    return URI("https", null, uri.host, uri.port, basePath, null, null).toASCIIString()
}

/** Ticket paired with its resolved active endpoint. */
data class ResolvedMediaTicket(val ticket: MintedMediaTicket, val endpoint: MediaEndpoint) {
    val url: String get() = "${endpoint.normalizedBaseUrl}${ticket.path}"

    override fun toString(): String =
        "ResolvedMediaTicket(baseUrl=${endpoint.normalizedBaseUrl}, ticket=$ticket)"
}

/** Options for an HTTP `GET` or `HEAD /media/<ticket>` request. */
data class MediaStreamRequest(
    val method: String = "GET",
    val range: String? = null,
    val ifRange: String? = null,
    val ifNoneMatch: String? = null
) {
    init {
        require(method == "GET" || method == "HEAD") {
            "Only GET and HEAD media requests are supported"
        }
    }
}

/** Open HTTP response from `/media/<ticket>`. Close to release the keep-alive socket. */
@Suppress("LongParameterList")
class MediaHttpResponse(
    val statusCode: Int,
    val contentType: String?,
    val contentLength: Long,
    val contentRange: String?,
    val etag: String?,
    val cacheControl: String?,
    val acceptRanges: String?,
    val body: InputStream?,
    private val closer: Closeable
) : Closeable {
    override fun close() = closer.close()
}

/** Result of downloading a workspace file or note asset via `GET /media/<ticket>`. */
sealed class MediaDownloadResult {
    data class Downloaded(
        val file: File,
        val mimeType: String?,
        val etag: String?,
        val cacheControl: String?,
        val bytesWritten: Long
    ) : MediaDownloadResult()

    data class NotModified(val etag: String?, val cacheControl: String?) : MediaDownloadResult()
}

class MediaStreamUnavailableException(message: String = "Media streaming is unavailable") :
    IOException(message)

class MediaHttpException(val statusCode: Int) :
    IOException("Media HTTP request failed with status $statusCode")

/** True when a media streaming failure should fall back to JSON-RPC chunk reads. */
fun Throwable.isMediaStreamFallbackEligible(): Boolean =
    generateSequence(this) { it.cause }.any { current ->
        when (current) {
            is MediaStreamUnavailableException -> true
            is MediaHttpException -> current.statusCode == HTTP_UNSUPPORTED_MEDIA_TYPE
            is RpcException -> current.isFallbackRpcError()
            else -> false
        }
    }

private fun RpcException.isFallbackRpcError(): Boolean = error.code == RPC_METHOD_NOT_FOUND ||
    (
        error.code == RPC_INVALID_PARAMS &&
            (error.data as? JsonObject)?.get("code")?.jsonPrimitive?.content ==
            "unsupported-media-type"
        )
