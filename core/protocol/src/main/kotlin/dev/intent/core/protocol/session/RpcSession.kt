package dev.intent.core.protocol.session

import dev.intent.core.protocol.JsonRpcMessage
import dev.intent.core.protocol.RpcError
import dev.intent.core.protocol.WebSocketUpgradeException
import dev.intent.core.protocol.WssTransport
import dev.intent.core.protocol.browser.BrowserTunnel
import dev.intent.core.protocol.browser.TunnelFrame
import dev.intent.core.protocol.browser.TunnelTransport
import dev.intent.core.protocol.errors.UserFacingErrorText
import dev.intent.core.protocol.media.MediaEndpoint
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketRpc
import dev.intent.core.protocol.media.mediaStreamCapability
import dev.intent.core.protocol.media.supportsMediaStream
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** [message] is readable; [error] keeps the wire text. */
class RpcException(val error: RpcError) : IOException(UserFacingErrorText.remote(error))

/** requestNotSent is set only before a request reaches the transport. */
class SessionDisconnectedException(val requestNotSent: Boolean = false) :
    IOException(UserFacingErrorText.DISCONNECTED)

enum class SessionState { DISCONNECTED, CONNECTING, HANDSHAKING, READY, CLOSED }

/**
 * Active state and callbacks run on one owned executor. Callbacks must not block or wait on requests.
 * Subscribing after close reports its error immediately on the calling thread.
 * Mutations are never replayed. Reconnect restores subscriptions only after a successful hello.
 */
@Suppress("TooManyFunctions", "LongParameterList")
class RpcSession(
    private val transportFactory: (WssTransport.Listener) -> SessionTransport,
    private val helloParams: JsonObject,
    private val requestTimeoutMillis: Long = 30_000,
    private val reconnectDelay: (Int) -> Long = ::recoveryDelayMillis,
    private val onState: (SessionState) -> Unit = {},
    private val verifyPrincipal: Boolean = false,
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(),
    private val browserTransportFactory: ((TunnelTransport.Listener) -> TunnelTransport)? = null,
    private val nanoTime: () -> Long = System::nanoTime,
    private val mediaEndpointProvider: (() -> MediaEndpoint?)? = null
) : Closeable {
    private val responseJson = Json { ignoreUnknownKeys = true }

    @Volatile
    var principalId: String? = null
        private set

    @Volatile
    var rejectedStatusCode: Int? = null
        private set

    @Volatile
    var serverCapabilities: JsonObject = JsonObject(emptyMap())
        private set

    val mediaStreamCapability: Int?
        get() = serverCapabilities.mediaStreamCapability()

    val supportsMediaStream: Boolean
        get() = serverCapabilities.supportsMediaStream()

    val mediaStreamClient: MediaStreamClient? = mediaEndpointProvider?.let { provider ->
        MediaStreamClient(
            rpc = MediaTicketRpc { method, params -> request(method, params) },
            supportsMediaStream = { supportsMediaStream },
            endpointProvider = provider
        )
    }
    private val closed = AtomicBoolean()
    private var state = SessionState.DISCONNECTED
    private var transport: SessionTransport? = null
    private var generation = 0L
    private var nextId = 0L
    private var reconnectAttempt = 0
    private var retry: ScheduledFuture<*>? = null
    private var readyAt: Long? = null
    private val browsers = mutableSetOf<BrowserTunnel>()
    private val pending = mutableMapOf<JsonElement, CompletableFuture<JsonElement>>()
    private val subscriptions = mutableSetOf<SubscriptionEntry>()

    init {
        require(requestTimeoutMillis > 0)
    }

    fun connect() = execute {
        if (state == SessionState.DISCONNECTED) open()
    }

    /**
     * Call when the app returns to the foreground or the network changes. A waiting retry runs
     * now, an attempt started on the old network restarts, and a ready connection must answer a
     * short probe; a silent socket reconnects at once.
     */
    fun recoverNow() = execute {
        reconnectAttempt = 0
        when (state) {
            SessionState.DISCONNECTED -> {
                retry?.cancel(false)
                open()
            }
            SessionState.CONNECTING, SessionState.HANDSHAKING -> disconnected()
            SessionState.READY -> probe()
            SessionState.CLOSED -> Unit
        }
    }

    private fun probe() {
        val current = generation
        val reply = CompletableFuture<JsonElement>()
        reply.whenComplete { _, error ->
            if (error is TimeoutException && current == generation) {
                disconnected()
            }
        }
        send("system.status", null, PROBE_TIMEOUT_MILLIS, reply)
    }

    @Synchronized
    fun request(
        method: String,
        params: JsonElement? = null,
        timeoutMillis: Long = requestTimeoutMillis
    ): CompletableFuture<JsonElement> {
        require(timeoutMillis > 0)
        val result = CompletableFuture<JsonElement>()
        if (closed.get()) {
            result.completeExceptionally(SessionDisconnectedException(requestNotSent = true))
        } else {
            execute {
                if (state != SessionState.READY) {
                    result.completeExceptionally(
                        SessionDisconnectedException(requestNotSent = true)
                    )
                } else {
                    send(method, params, timeoutMillis, result)
                }
            }
        }
        return result
    }

    /** Resolve browser access against this session generation, never stored credentials from another session. */
    @Synchronized
    fun openBrowser(): CompletableFuture<BrowserTunnel> {
        val result = CompletableFuture<BrowserTunnel>()
        if (closed.get()) {
            result.completeExceptionally(SessionDisconnectedException())
        } else {
            execute {
                val factory = browserTransportFactory
                if (state != SessionState.READY || factory == null) {
                    result.completeExceptionally(SessionDisconnectedException())
                } else {
                    val current = generation
                    request("system.status").whenComplete { status, error ->
                        val available =
                            current == generation && state == SessionState.READY && !closed.get()
                        if (error != null || !available) {
                            result.completeExceptionally(error ?: SessionDisconnectedException())
                        } else {
                            val browser =
                                BrowserTunnel(
                                    factory,
                                    TunnelFrame.creditSupported(status.string("protocolVersion"))
                                )
                            browsers.add(browser)
                            if (!result.complete(browser)) {
                                browsers.remove(browser)
                                browser.close()
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    fun closeBrowser(browser: BrowserTunnel) {
        browser.close()
        execute { browsers.remove(browser) }
    }

    fun <T> request(
        method: String,
        params: JsonElement?,
        deserializer: DeserializationStrategy<T>
    ): CompletableFuture<T> = request(method, params).thenApply {
        responseJson.decodeFromJsonElement(deserializer, it)
    }

    @Synchronized
    fun subscribe(
        spec: SubscriptionSpec,
        onMessage: (JsonObject) -> Unit,
        onSubscribed: (String) -> Unit = {},
        onError: (Throwable) -> Unit = {}
    ): SessionSubscription {
        val entry = SubscriptionEntry(spec, onMessage, onSubscribed, onError)
        // A UI snapshot can outlive its connection during a switch. Reject its lease like
        // a disconnected request instead of throwing from a Compose lifecycle effect.
        if (closed.get()) {
            val error = SessionDisconnectedException()
            entry.ready.completeExceptionally(error)
            safely { onError(error) }
        } else {
            execute {
                subscriptions.add(entry)
                if (state == SessionState.READY) admit(entry)
            }
        }
        return object : SessionSubscription {
            override val ready = entry.ready
            override fun close() = execute { retire(entry) }
        }
    }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute {
            generation++
            browsers.forEach { it.close() }
            browsers.clear()
            mediaStreamClient?.close()
            transport?.close()
            transport = null
            failPending(SessionDisconnectedException())
            subscriptions.forEach { it.ready.completeExceptionally(SessionDisconnectedException()) }
            subscriptions.clear()
            changeState(SessionState.CLOSED)
            executor.shutdownNow()
        }
    }

    @Synchronized
    private fun execute(action: () -> Unit) {
        if (!closed.get()) executor.execute(action)
    }

    private fun open() {
        val current = ++generation
        changeState(SessionState.CONNECTING)
        val listener = object : WssTransport.Listener {
            override fun onOpen() = dispatch(current) { handshake() }
            override fun onMessage(message: JsonRpcMessage) = dispatch(current) { receive(message) }
            override fun onClosed(code: Int, reason: String) = dispatch(current) { disconnected() }
            override fun onFailure(error: Throwable) = dispatch(current) {
                val code = (error as? WebSocketUpgradeException)?.statusCode
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED ||
                    code == HttpURLConnection.HTTP_FORBIDDEN
                ) {
                    rejectedStatusCode = code
                    close()
                } else {
                    disconnected()
                }
            }
        }
        try {
            transport = transportFactory(listener)
            transport?.connect()
        } catch (_: Exception) {
            disconnected()
        }
    }

    private fun dispatch(current: Long, action: () -> Unit) = execute {
        if (current == generation) action()
    }

    private fun handshake() {
        changeState(SessionState.HANDSHAKING)
        val reply = CompletableFuture<JsonElement>()
        val current = generation
        reply.whenComplete { result, error ->
            if (current == generation) {
                if (error != null) {
                    // Includes startup-not-ready: never hydrate or replay while hello is gated.
                    disconnected()
                } else {
                    serverCapabilities = ((result as? JsonObject)?.get("server") as? JsonObject)
                        ?.get("capabilities") as? JsonObject ?: JsonObject(emptyMap())
                    if (verifyPrincipal) verifyIdentity(current) else ready()
                }
            }
        }
        send("client.hello", helloParams, requestTimeoutMillis, reply)
    }

    private fun ready() {
        readyAt = nanoTime()
        changeState(SessionState.READY)
        subscriptions.toList().forEach { admit(it) }
    }

    /** Check identity before replaying subscriptions or exposing a retained cache. */
    private fun verifyIdentity(current: Long) {
        val reply = CompletableFuture<JsonElement>()
        reply.whenComplete { result, error ->
            if (current == generation) {
                val id = result?.string("id")?.takeIf { it.isNotBlank() }
                val samePrincipal = principalId == null || principalId == id
                if (error != null || id == null || !samePrincipal) {
                    close()
                } else {
                    principalId = id
                    ready()
                }
            }
        }
        send("principal.me", null, requestTimeoutMillis, reply)
    }

    private fun send(
        method: String,
        params: JsonElement?,
        timeoutMillis: Long,
        result: CompletableFuture<JsonElement>
    ) {
        val id = JsonPrimitive((++nextId).toString())
        val message = try {
            JsonRpcMessage.Request(id, method, params)
        } catch (error: IllegalArgumentException) {
            result.completeExceptionally(error)
            return
        }
        pending[id] = result
        val timeout = executor.schedule({
            pending.remove(
                id
            )?.completeExceptionally(TimeoutException(UserFacingErrorText.TIMED_OUT))
        }, timeoutMillis, TimeUnit.MILLISECONDS)
        result.whenComplete { _, _ ->
            timeout.cancel(false)
            execute { pending.remove(id) }
        }
        try {
            if (transport?.send(message) != true) disconnected()
        } catch (_: Exception) {
            disconnected()
        }
    }

    private fun receive(message: JsonRpcMessage) {
        when (message) {
            is JsonRpcMessage.Success -> pending.remove(message.id)?.complete(message.result)
            is JsonRpcMessage.Failure -> pending.remove(
                message.id
            )?.completeExceptionally(RpcException(message.error))
            is JsonRpcMessage.Notification -> route(message)
            is JsonRpcMessage.Request -> Unit
        }
    }

    private fun disconnected() {
        val lifetime = readyAt?.let { TimeUnit.NANOSECONDS.toMillis(nanoTime() - it) }
        reconnectAttempt = recoveryAttempt(lifetime, reconnectAttempt)
        readyAt = null
        generation++
        browsers.forEach { it.close() }
        browsers.clear()
        mediaStreamClient?.clearTickets()
        transport?.close()
        transport = null
        subscriptions.forEach {
            it.serverId = null
            it.sequence = -1
        }
        failPending(SessionDisconnectedException())
        changeState(SessionState.DISCONNECTED)
        val current = generation
        retry = executor.schedule({
            if (!closed.get() && current == generation) open()
        }, reconnectDelay(reconnectAttempt++), TimeUnit.MILLISECONDS)
    }

    private fun failPending(error: Throwable) {
        val requests = pending.values.toList()
        pending.clear()
        requests.forEach { it.completeExceptionally(error) }
    }

    private fun admit(entry: SubscriptionEntry) {
        val current = generation
        val reply = CompletableFuture<JsonElement>()
        reply.whenComplete { result, error ->
            if (current == generation) {
                if (error != null) {
                    entry.ready.completeExceptionally(error)
                    safely { entry.onError(error) }
                    if (error is TimeoutException) disconnected()
                } else {
                    val id = result.string("subscriptionId")
                    if (id == null) {
                        val malformed = IOException("Subscription reply has no subscriptionId")
                        entry.ready.completeExceptionally(malformed)
                        safely { entry.onError(malformed) }
                        disconnected()
                    } else {
                        entry.serverId = id
                        if (!entry.active) {
                            unsubscribe(entry)
                        } else {
                            entry.ready.complete(id)
                            safely { entry.onSubscribed(id) }
                        }
                    }
                }
            }
        }
        send(entry.spec.method, entry.spec.params, requestTimeoutMillis, reply)
    }

    private fun retire(entry: SubscriptionEntry) {
        entry.active = false
        subscriptions.remove(entry)
        entry.ready.cancel(false)
        unsubscribe(entry)
    }

    private fun unsubscribe(entry: SubscriptionEntry) {
        val id = entry.serverId ?: return
        entry.serverId = null
        val params = mutableMapOf<String, JsonElement>("subscriptionId" to JsonPrimitive(id))
        entry.spec.params["workspaceId"]?.let { params["workspaceId"] = it }
        send(
            entry.spec.unsubscribeMethod,
            JsonObject(params),
            requestTimeoutMillis,
            CompletableFuture()
        )
    }

    @Suppress("ReturnCount")
    private fun route(message: JsonRpcMessage.Notification) {
        val params = message.params as? JsonObject ?: return
        val id = params.string("subscriptionId") ?: return
        val entry = subscriptions.firstOrNull {
            it.active && it.serverId == id && it.spec.notificationMethod == message.method
        } ?: return
        if (message.method != "subscription.push" || acceptSequence(entry, params)) {
            safely { entry.onMessage(params) }
        }
    }

    @Suppress("ReturnCount")
    private fun acceptSequence(entry: SubscriptionEntry, params: JsonObject): Boolean {
        val value = params["seq"] as? JsonPrimitive ?: return false
        val seq = value.takeUnless { it.isString }?.longOrNull ?: return false
        if (seq < 0 || seq <= entry.sequence) return false
        val kind = params.string("kind")
        if (kind !in setOf("snapshot", "delta", "history", "timeline_delta")) return false
        if (kind != "snapshot" && (seq != entry.sequence + 1 || entry.sequence < 0)) {
            unsubscribe(entry)
            entry.sequence = -1
            admit(entry)
            return false
        }
        entry.sequence = seq
        return true
    }

    private fun changeState(value: SessionState) {
        state = value
        safely { onState(value) }
    }

    private fun safely(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) { /* A consumer cannot stop the receive pump. */ }
    }
}

private fun JsonElement.string(key: String): String? =
    ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf {
        it.isString &&
            it.content.isNotEmpty()
    }?.content

private const val PROBE_TIMEOUT_MILLIS = 5_000L
