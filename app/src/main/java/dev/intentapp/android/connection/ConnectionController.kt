package dev.intentapp.android.connection

import dev.intent.core.protocol.CertificateFingerprint
import dev.intent.core.protocol.pairing.ManualPairingInput
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SessionState
import dev.intent.tailcat.Tailcat
import dev.intent.tailcat.TunnelClientFactory
import dev.intent.tailcat.TunnelUnavailableException
import java.io.Closeable
import java.net.HttpURLConnection
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val INVALID_PAIRING_LINK_ERROR =
    "This QR code isn\u2019t a valid Intent pairing link. " +
        "Scan the code from Settings \u2192 Mobile or intentd pair."
internal const val NODE_INVITE_QR_ERROR =
    "That\u2019s a node invite code, not a mobile pairing code. " +
        "Run intentd pair without --node."

/** UI snapshots never expose a bearer token as a label or error. */
data class ConnectionState(
    val connections: List<SavedConnection> = emptyList(),
    val activeId: String? = null,
    val status: String = "Not connected",
    val pending: PairingPayload? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val session: RpcSession? = null,
    val cacheScope: String? = null,
    val activePath: ConnectionPath? = null,
    val phase: SessionState? = null,
    val attempt: Int = 0,
    val connectingSince: Long = 0L,
    val newPairing: Boolean = false
) {
    /** No session is admitted yet; a new pairing stays here through transport retries. */
    val connecting: Boolean
        get() = session == null && activeId != null && (status == "Connecting" || newPairing)
}

private fun ConnectionState.attemptAfter(status: SessionState): Int =
    if (status == SessionState.CONNECTING) attempt + 1 else attempt

/** Serializes storage, pairing, and session replacement; stale callbacks cannot admit another server. */
@Suppress("TooManyFunctions")
class ConnectionController(
    private val repository: ConnectionRepository,
    private val sessionFactory: ((SavedConnection, (SessionState) -> Unit) -> RpcSession)? = null,
    private val tunnels: TunnelClientFactory = Tailcat,
    private val probe: (
        String,
        Int
    ) -> String = { host, port -> CertificateFingerprint.probe(host, port) },
    private val deviceName: () -> String? = { readAndroidDeviceName() }
) : Closeable {
    private val executor = Executors.newSingleThreadExecutor()
    private val closed = AtomicBoolean()
    private val mutableState = MutableStateFlow(ConnectionState())
    val state: StateFlow<ConnectionState> = mutableState.asStateFlow()
    private var current: RpcSession? = null
    private var generation = 0L
    private var admission = 0L
    private var selectedPath: ConnectionPath? = null
    private var namedAdmission = -1L
    val diagnostics = ConnectionDiagnostics()
    val tunnelAvailable: Boolean get() = tunnels.available

    fun restore() = submit {
        val rows = repository.list()
        mutableState.value = state.value.copy(connections = rows)
        rows.firstOrNull { it.id == repository.activeId() }?.let(::activate)
    }

    fun prepareLink(code: String) = submit {
        val trimmed = code.trim()
        val payload = PairingPayload.parse(trimmed)
        if (payload != null) {
            prepare(payload)
        } else if (trimmed.startsWith("intent://node", ignoreCase = true)) {
            actionFailed(NODE_INVITE_QR_ERROR)
        } else {
            actionFailed(INVALID_PAIRING_LINK_ERROR)
        }
    }

    fun prepareManual(input: ManualPairingInput) = submit {
        val payload = input.toPayload()
        mutableState.value = state.value.copy(pending = null, busy = true, error = null)
        checkTunnelSupport(payload)
        val fingerprint = payload.certFingerprint?.let(CertificateFingerprint::normalize)
            ?: CertificateFingerprint.normalize(probePairingCertificate(payload, tunnels, probe))
        mutableState.value = state.value.copy(
            pending = payload.copy(certFingerprint = fingerprint),
            busy = false
        )
    }

    private fun prepare(payload: PairingPayload) {
        mutableState.value = state.value.copy(pending = null, busy = true, error = null)
        checkTunnelSupport(payload)
        val fingerprint = payload.certFingerprint?.let(CertificateFingerprint::normalize)
        mutableState.value = state.value.copy(
            pending = payload.copy(certFingerprint = fingerprint),
            busy = false
        )
    }

    fun probeCertificate() = submit {
        val payload = state.value.pending ?: return@submit
        mutableState.value = state.value.copy(busy = true)
        val fingerprint = probePairingCertificate(payload, tunnels, probe)
        mutableState.value = state.value.copy(
            pending = payload.copy(certFingerprint = fingerprint),
            busy = false
        )
    }

    fun cancelPairing() = submit {
        mutableState.value =
            state.value.copy(pending = null, error = null)
    }

    fun confirmPairing() = submit {
        val payload = state.value.pending ?: return@submit
        requireNotNull(payload.certFingerprint)
        val connection = repository.add(payload)
        mutableState.value = state.value.copy(pending = null, connections = repository.list())
        activate(connection, newPairing = true)
    }

    fun select(id: String) = submit {
        activate(repository.list().first { it.id == id })
    }

    /** Replaces a stalled first connection attempt with a fresh one. */
    fun retry() = submit {
        val id = state.value.activeId ?: return@submit
        if (state.value.session != null) return@submit
        val pairing = state.value.newPairing
        repository.list().firstOrNull { it.id == id }?.let { activate(it, pairing) }
    }

    fun disconnect() = submit {
        repository.select(null)
        stopSession()
    }

    /** Reconnect without backoff when the app returns or the network changes. */
    fun recoverNow() = submit { current?.recoverNow() }

    fun forget(id: String) = submit {
        if (state.value.activeId == id) stopSession()
        repository.remove(id)
        mutableState.value = state.value.copy(connections = repository.list())
    }

    private fun activate(connection: SavedConnection, newPairing: Boolean = false) {
        checkTunnelSupport(connection.payload)
        repository.select(connection.id)
        stopSession()
        val ticket = generation
        mutableState.value = state.value.copy(
            activeId = connection.id,
            status = "Connecting",
            error = null,
            connectingSince = System.nanoTime(),
            newPairing = newPairing
        )
        val callback: (SessionState) -> Unit = { status ->
            submit {
                if (ticket == generation) sessionChanged(connection, status, ticket)
            }
        }
        current = sessionFactory?.invoke(connection, callback) ?: createConnectionSession(
            connection,
            callback,
            latestPayload = {
                repository.list().firstOrNull { it.id == connection.id }?.payload
                    ?: connection.payload
            },
            tunnels = tunnels,
            onRoute = { path -> submit { if (ticket == generation) selectedPath = path } },
            deviceName = deviceName
        )
        current?.connect()
    }

    private fun sessionChanged(connection: SavedConnection, status: SessionState, ticket: Long) {
        if (ticket != generation) return
        admission++
        if (status == SessionState.CONNECTING ||
            status == SessionState.DISCONNECTED
        ) {
            selectedPath = null
        }
        diagnostics.record(ConnectionEvent.valueOf(status.name))
        if (status == SessionState.CLOSED) {
            val message = when (current?.rejectedStatusCode) {
                HttpURLConnection.HTTP_UNAUTHORIZED ->
                    "Pairing token rejected. Pair again with the desktop's current details."
                HttpURLConnection.HTTP_FORBIDDEN ->
                    "Connection refused. Enable Mobile access in desktop Settings."
                else -> "Cannot verify identity. Reconnect to try again."
            }
            stopSession()
            mutableState.value = state.value.copy(error = message)
            return
        }
        // Preserve the admitted session and Compose ownership during a transport retry.
        // RpcSession validates the same principal before restoring subscriptions.
        mutableState.value = state.value.copy(
            activePath = selectedPath.takeIf { status == SessionState.READY },
            phase = status,
            attempt = state.value.attemptAfter(status),
            status = when (status) {
                SessionState.READY -> "Connected"
                SessionState.CONNECTING, SessionState.HANDSHAKING -> "Connecting"
                else -> "Connection lost. Retrying."
            }
        )
        if (status == SessionState.READY) {
            val principal = current?.principalId
            if (principal.isNullOrBlank()) {
                stopSession()
            } else {
                mutableState.value = state.value.copy(
                    session = current,
                    cacheScope = connectionCacheScope(connection.payload, principal),
                    error = null
                )
                val saved = repository.list().firstOrNull { it.id == connection.id }
                if (saved != null) {
                    repository.updateMetadata(
                        saved,
                        saved.metadata.copy(lastConnectedAt = System.currentTimeMillis())
                    )
                }
                mutableState.value = state.value.copy(connections = repository.list())
                refreshName(connection.id, ticket, admission)
                refreshHosts(connection.id, ticket, admission)
            }
        }
    }

    private fun refreshName(id: String, ticket: Long, admitted: Long) {
        val session = current ?: return
        session.request("host.status").whenComplete { result, _ ->
            submit {
                if (ticket == generation && admitted == admission && current === session) {
                    val saved = repository.list().firstOrNull { it.id == id } ?: return@submit
                    val name = reportedConnectionName(result) ?: return@submit
                    if (repository.updateMetadata(saved, saved.metadata.copy(name = name))) {
                        namedAdmission = admitted
                        mutableState.value = state.value.copy(connections = repository.list())
                    }
                }
            }
        }
    }

    private fun refreshHosts(id: String, ticket: Long, admitted: Long) {
        val session = current ?: return
        val saved = repository.list().firstOrNull { it.id == id } ?: return
        session.request("system.status").whenComplete { result, error ->
            submit {
                if (ticket == generation && admitted == admission && current === session) {
                    if (error != null) {
                        diagnostics.record(ConnectionEvent.HOST_REFRESH_FAILED)
                    } else if (repository.refresh(saved, refreshedPayload(saved.payload, result))) {
                        val updated = repository.list().firstOrNull { it.id == id }
                        val name = reportedConnectionName(result, shared = true)
                        if (updated != null && namedAdmission != admitted && name != null) {
                            repository.updateMetadata(updated, updated.metadata.copy(name = name))
                        }
                        mutableState.value = state.value.copy(connections = repository.list())
                        diagnostics.record(ConnectionEvent.HOSTS_REFRESHED)
                    }
                }
            }
        }
    }

    private fun stopSession() {
        generation++
        selectedPath = null
        current?.close()
        current = null
        mutableState.value = state.value.copy(
            activeId = null,
            session = null,
            cacheScope = null,
            activePath = null,
            phase = null,
            attempt = 0,
            status = "Not connected"
        )
    }

    private fun checkTunnelSupport(payload: PairingPayload) {
        if (payload.hosts.isEmpty() && !tunnels.available) throw TunnelUnavailableException()
    }

    @Synchronized
    private fun submit(action: () -> Unit) {
        if (closed.get()) return
        executor.execute {
            try {
                action()
            } catch (_: TunnelUnavailableException) {
                actionFailed(TUNNEL_UNAVAILABLE_MESSAGE)
            } catch (_: Exception) {
                actionFailed("Cannot complete this action. Check the connection details.")
            }
        }
    }

    private fun actionFailed(message: String) {
        mutableState.value = state.value.copy(busy = false, pending = null, error = message)
    }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute { stopSession() }
        executor.shutdown()
    }
}
