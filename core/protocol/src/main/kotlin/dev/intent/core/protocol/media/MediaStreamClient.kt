package dev.intent.core.protocol.media

import dev.intent.core.protocol.MediaTlsConfig
import dev.intent.core.protocol.createMediaOkHttpClient
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

fun interface MediaTicketRpc {
    fun request(method: String, params: JsonObject): CompletableFuture<JsonElement>
}

/**
 * Reusable pure-JVM client for `media.mintTicket` and `GET`/`HEAD /media/<ticket>`
 * (PROTOCOL §1.5, §2.8, §5.9). Pools pinned/CA OkHttpClients for HTTP/1.1 keep-alive,
 * caches tickets with a proactive expiry safety margin, and refreshes once on HTTP 401/403.
 */
@Suppress("LongParameterList")
class MediaStreamClient(
    private val rpc: MediaTicketRpc,
    private val supportsMediaStream: () -> Boolean,
    private val endpointProvider: () -> MediaEndpoint?,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val maxCachedTickets: Int = DEFAULT_MAX_CACHED_TICKETS,
    private val safetyMarginMillis: Long = DEFAULT_SAFETY_MARGIN_MILLIS,
    private val connectTimeoutMillis: Long = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Long = DEFAULT_READ_TIMEOUT_MILLIS
) : Closeable {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val tickets = LinkedHashMap<String, CachedTicket>(
        INITIAL_CACHE_CAPACITY,
        LOAD_FACTOR,
        true
    )
    private val clients = mutableMapOf<String, OkHttpClient>()

    @Volatile
    private var closed = false

    val isAvailable: Boolean
        get() = !closed && supportsMediaStream() && endpointProvider() != null

    /** Resolves a valid cached ticket or mints a fresh one over JSON-RPC. */
    fun resolveTicket(
        workspaceId: String,
        source: MediaTicketSource,
        forceRefresh: Boolean = false
    ): ResolvedMediaTicket {
        if (closed || !supportsMediaStream()) {
            throw MediaStreamUnavailableException()
        }
        val endpoint = endpointProvider()
            ?: throw MediaStreamUnavailableException("No active media endpoint")
        val key = source.cacheKey(workspaceId)
        val now = clockMillis()
        if (!forceRefresh) {
            val cached = synchronized(lock) { tickets[key] }
            if (cached != null &&
                cached.matches(endpoint) &&
                now < cached.expiresAtMillis - safetyMarginMillis
            ) {
                return ResolvedMediaTicket(cached.ticket, endpoint)
            }
        }
        synchronized(lock) { tickets.remove(key) }
        val minted = mintTicket(workspaceId, source)
        val expiresAtMillis = parseExpiryMillis(minted.expiresAt, now)
        synchronized(lock) {
            if (!closed) {
                while (tickets.size >= maxCachedTickets && tickets.isNotEmpty()) {
                    val oldest = tickets.keys.iterator().next()
                    tickets.remove(oldest)
                }
                tickets[key] = CachedTicket(
                    ticket = minted,
                    baseUrl = endpoint.normalizedBaseUrl,
                    tlsCacheKey = endpoint.tlsConfig.cacheKey,
                    expiresAtMillis = expiresAtMillis
                )
            }
        }
        return ResolvedMediaTicket(minted, endpoint)
    }

    fun invalidateTicket(workspaceId: String, source: MediaTicketSource) {
        synchronized(lock) { tickets.remove(source.cacheKey(workspaceId)) }
    }

    fun clearTickets() {
        val owned = synchronized(lock) {
            tickets.clear()
            clients.values.toList()
        }
        owned.forEach { it.connectionPool.evictAll() }
    }

    /** Returns a pooled OkHttpClient for [tlsConfig] with keep-alive enabled. */
    fun httpClient(tlsConfig: MediaTlsConfig): OkHttpClient = synchronized(lock) {
        check(!closed) { "MediaStreamClient is closed" }
        clients.getOrPut(tlsConfig.cacheKey) {
            createMediaOkHttpClient(tlsConfig) {
                connectTimeout(connectTimeoutMillis, TimeUnit.MILLISECONDS)
                readTimeout(readTimeoutMillis, TimeUnit.MILLISECONDS)
                connectionPool(
                    ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)
                )
            }
        }
    }

    /**
     * Shares the pinned TLS and connection pool of [httpClient] with no read timeout so
     * paused video streams are never terminated by an idle read timer.
     */
    fun streamingHttpClient(tlsConfig: MediaTlsConfig): OkHttpClient =
        httpClient(tlsConfig).newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

    /**
     * Opens a streaming HTTP response from `/media/<ticket>`, refreshing an expired or
     * rejected ticket once on HTTP 401/403.
     */
    fun openStream(
        workspaceId: String,
        source: MediaTicketSource,
        request: MediaStreamRequest = MediaStreamRequest()
    ): MediaHttpResponse {
        val firstTicket = resolveTicket(workspaceId, source, forceRefresh = false)
        val firstResponse = executeHttp(firstTicket, request)
        if (firstResponse.code != HttpURLConnection.HTTP_UNAUTHORIZED &&
            firstResponse.code != HttpURLConnection.HTTP_FORBIDDEN
        ) {
            return firstResponse.toMediaResponse()
        }
        firstResponse.close()
        val refreshed = resolveTicket(workspaceId, source, forceRefresh = true)
        return executeHttp(refreshed, request).toMediaResponse()
    }

    /**
     * Downloads a media resource to [target] with optional `If-None-Match` revalidation and
     * strict [maxBytes] enforcement. Deletes [target] on any failure.
     */
    @Suppress("TooGenericExceptionCaught")
    fun downloadToFile(
        workspaceId: String,
        source: MediaTicketSource,
        target: File,
        maxBytes: Long,
        ifNoneMatch: String? = null
    ): MediaDownloadResult {
        require(maxBytes >= 0L)
        val request = MediaStreamRequest(method = "GET", ifNoneMatch = ifNoneMatch)
        return openStream(workspaceId, source, request).use { response ->
            when (response.statusCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> MediaDownloadResult.NotModified(
                    etag = response.etag,
                    cacheControl = response.cacheControl
                )
                HttpURLConnection.HTTP_OK -> writeBoundedFile(response, target, maxBytes)
                else -> throw MediaHttpException(response.statusCode)
            }
        }
    }

    override fun close() {
        val owned = synchronized(lock) {
            if (closed) return
            closed = true
            tickets.clear()
            clients.values.toList().also { clients.clear() }
        }
        owned.forEach { client ->
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    private fun mintTicket(workspaceId: String, source: MediaTicketSource): MintedMediaTicket {
        val params = MediaMintTicketParams(workspaceId, source).toJsonObject()
        val raw = rpc.request("media.mintTicket", params).join()
        return json.decodeFromJsonElement(MintedMediaTicket.serializer(), raw)
    }

    private fun executeHttp(resolved: ResolvedMediaTicket, request: MediaStreamRequest): Response {
        val builder = Request.Builder().url(resolved.url)
        if (request.method == "HEAD") {
            builder.head()
        } else {
            builder.get()
        }
        request.range?.let { builder.header("Range", it) }
        request.ifRange?.let { builder.header("If-Range", it) }
        request.ifNoneMatch?.let { builder.header("If-None-Match", it) }
        return httpClient(resolved.endpoint.tlsConfig).newCall(builder.build()).execute()
    }

    private data class CachedTicket(
        val ticket: MintedMediaTicket,
        val baseUrl: String,
        val tlsCacheKey: String,
        val expiresAtMillis: Long
    ) {
        fun matches(endpoint: MediaEndpoint): Boolean =
            baseUrl == endpoint.normalizedBaseUrl && tlsCacheKey == endpoint.tlsConfig.cacheKey
    }

    private companion object {
        const val DEFAULT_MAX_CACHED_TICKETS = 256
        const val DEFAULT_SAFETY_MARGIN_MILLIS = 60_000L
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS = 15_000L
        const val DEFAULT_READ_TIMEOUT_MILLIS = 30_000L
        const val INITIAL_CACHE_CAPACITY = 16
        const val LOAD_FACTOR = 0.75f
        const val MAX_IDLE_CONNECTIONS = 5
        const val KEEP_ALIVE_SECONDS = 25L
    }
}

private const val DEFAULT_TICKET_TTL_MILLIS = 15 * 60_000L
private const val STREAM_BUFFER_BYTES = 16 * 1024

@Suppress("TooGenericExceptionCaught")
private fun writeBoundedFile(
    response: MediaHttpResponse,
    target: File,
    maxBytes: Long
): MediaDownloadResult.Downloaded = try {
    val written = copyBounded(response, target, maxBytes)
    MediaDownloadResult.Downloaded(
        file = target,
        mimeType = response.contentType,
        etag = response.etag,
        cacheControl = response.cacheControl,
        bytesWritten = written
    )
} catch (failure: Exception) {
    target.delete()
    throw failure
}

private fun copyBounded(response: MediaHttpResponse, target: File, maxBytes: Long): Long {
    if (response.contentLength > maxBytes) {
        throw IOException("Media exceeds size limit")
    }
    val body = response.body ?: throw IOException("Missing media response body")
    return writeStreamBounded(body, target, maxBytes)
}

private fun writeStreamBounded(body: InputStream, target: File, maxBytes: Long): Long {
    var written = 0L
    val buffer = ByteArray(STREAM_BUFFER_BYTES)
    target.outputStream().use { output ->
        var count = body.read(buffer)
        while (count >= 0) {
            written += count
            if (written > maxBytes) {
                throw IOException("Media exceeds size limit")
            }
            output.write(buffer, 0, count)
            count = body.read(buffer)
        }
    }
    return written
}

private fun Response.toMediaResponse(): MediaHttpResponse = MediaHttpResponse(
    statusCode = code,
    contentType = header("Content-Type"),
    contentLength = body?.contentLength() ?: -1L,
    contentRange = header("Content-Range"),
    etag = header("ETag"),
    cacheControl = header("Cache-Control"),
    acceptRanges = header("Accept-Ranges"),
    body = body?.byteStream(),
    closer = this
)

private fun parseExpiryMillis(expiresAt: String, nowMillis: Long): Long = try {
    Instant.parse(expiresAt).toEpochMilli()
} catch (_: DateTimeParseException) {
    nowMillis + DEFAULT_TICKET_TTL_MILLIS
}
