package dev.intent.core.protocol.media

import dev.intent.core.protocol.CertificateFingerprint
import dev.intent.core.protocol.JsonRpcMessage
import dev.intent.core.protocol.MediaTlsConfig
import dev.intent.core.protocol.RpcError
import dev.intent.core.protocol.WssTransport
import dev.intent.core.protocol.session.RpcException
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SessionState
import dev.intent.core.protocol.session.SessionTransport
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStreamClientTest {
    private val certificate = HeldCertificate.Builder().commonName("test daemon").build()
    private val fingerprint = CertificateFingerprint.of(certificate.certificate)

    @Test
    fun `capability gate requires integer mediaStream at least one`() {
        assertNull(JsonObject(emptyMap()).mediaStreamCapability())
        assertFalse(JsonObject(emptyMap()).supportsMediaStream())
        assertFalse(buildJsonObject { put("mediaStream", 0) }.supportsMediaStream())
        assertFalse(buildJsonObject { put("mediaStream", -1) }.supportsMediaStream())
        assertFalse(buildJsonObject { put("mediaStream", "1") }.supportsMediaStream())
        assertFalse(buildJsonObject { put("mediaStream", true) }.supportsMediaStream())
        assertFalse(buildJsonObject { put("mediaStream", 1.5) }.supportsMediaStream())
        assertEquals(1, buildJsonObject { put("mediaStream", 1) }.mediaStreamCapability())
        assertTrue(buildJsonObject { put("mediaStream", 1) }.supportsMediaStream())
        assertTrue(buildJsonObject { put("mediaStream", 2) }.supportsMediaStream())
    }

    @Test
    fun `unavailable capability never calls media mintTicket`() {
        server().use { server ->
            val mints = AtomicInteger()
            MediaStreamClient(
                rpc = MediaTicketRpc { _, _ ->
                    mints.incrementAndGet()
                    error("mintTicket must not be called without mediaStream capability")
                },
                supportsMediaStream = { false },
                endpointProvider = { pinnedEndpoint(server, fingerprint) }
            ).use { client ->
                assertFalse(client.isAvailable)
                assertThrows(MediaStreamUnavailableException::class.java) {
                    client.resolveTicket("ws-1", MediaTicketSource.File("video.mp4"))
                }
                assertEquals(0, mints.get())
                assertEquals(0, server.requestCount)
            }
        }
    }

    @Test
    fun `ticket requests serialize file and asset sources and redact toString`() {
        val fileParams = MediaMintTicketParams(
            "ws-1",
            MediaTicketSource.File("clips/demo.mp4", gitRootId = "root-2")
        ).toJsonObject()
        assertEquals("ws-1", fileParams.getValue("workspaceId").jsonPrimitive.content)
        val fileSource = fileParams.getValue("source").jsonObject
        assertEquals("file", fileSource.getValue("kind").jsonPrimitive.content)
        assertEquals("clips/demo.mp4", fileSource.getValue("path").jsonPrimitive.content)
        assertEquals("root-2", fileSource.getValue("gitRootId").jsonPrimitive.content)

        val assetParams = MediaMintTicketParams(
            "ws-2",
            MediaTicketSource.Asset("chart.png")
        ).toJsonObject()
        val assetSource = assetParams.getValue("source").jsonObject
        assertEquals("asset", assetSource.getValue("kind").jsonPrimitive.content)
        assertEquals("chart.png", assetSource.getValue("assetId").jsonPrimitive.content)

        val minted = MintedMediaTicket(
            ticket = "super-secret-ticket",
            path = "/media/super-secret-ticket",
            expiresAt = "2026-12-29T02:00:00Z",
            mimeType = "video/mp4",
            size = 1024L,
            etag = "\"v1\""
        )
        assertFalse(minted.toString().contains("super-secret-ticket"))
        assertTrue(minted.toString().contains("/media/<redacted>"))
    }

    @Test
    fun `tickets are cached until safety margin and refreshed once on 401 or 403`() {
        server().use { server ->
            val now = AtomicLong(1_700_000_000_000L)
            val mints = AtomicInteger()
            MediaStreamClient(
                rpc = MediaTicketRpc { method, params ->
                    assertEquals("media.mintTicket", method)
                    assertEquals("ws-1", params.getValue("workspaceId").jsonPrimitive.content)
                    val id = mints.incrementAndGet()
                    val exp = Instant.ofEpochMilli(now.get() + 15 * 60_000L).toString()
                    CompletableFuture.completedFuture(ticketJson("t-$id", exp))
                },
                supportsMediaStream = { true },
                endpointProvider = { pinnedEndpoint(server, fingerprint) },
                clockMillis = { now.get() }
            ).use { client ->
                val first = client.resolveTicket("ws-1", MediaTicketSource.Asset("a.png"))
                val cached = client.resolveTicket("ws-1", MediaTicketSource.Asset("a.png"))
                assertEquals(first.ticket.ticket, cached.ticket.ticket)
                assertEquals(1, mints.get())

                // Advance inside the 60-second safety margin: must mint a fresh ticket.
                now.addAndGet(14 * 60_000L + 5_000L)
                val proactive = client.resolveTicket("ws-1", MediaTicketSource.Asset("a.png"))
                assertEquals("t-2", proactive.ticket.ticket)
                assertEquals(2, mints.get())

                // HTTP 401 refreshes the ticket once and retries cleanly.
                server.enqueue(MockResponse().setResponseCode(401))
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "image/png")
                        .setBody("hello")
                )
                client.openStream("ws-1", MediaTicketSource.Asset("a.png")).use { res ->
                    assertEquals(200, res.statusCode)
                    assertEquals("hello", res.body?.readBytes()?.toString(Charsets.UTF_8))
                }
                assertEquals(3, mints.get())
                val req1 = server.takeRequest(5, TimeUnit.SECONDS)!!
                val req2 = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/media/t-2", req1.path)
                assertEquals("/media/t-3", req2.path)
                assertNull(req1.getHeader("Authorization"))
                assertNull(req2.getHeader("Authorization"))

                // Persistent 403 retries at most once (no infinite loop).
                server.enqueue(MockResponse().setResponseCode(403))
                server.enqueue(MockResponse().setResponseCode(403))
                client.openStream("ws-1", MediaTicketSource.Asset("a.png")).use { res ->
                    assertEquals(403, res.statusCode)
                }
                assertEquals(4, mints.get())
            }
        }
    }

    @Test
    fun `mismatched pinned TLS certificate fails before sending ticket`() {
        server().use { server ->
            val pins = mutableListOf<Boolean>()
            val wrongPin = "00".repeat(32)
            MediaStreamClient(
                rpc = MediaTicketRpc { _, _ ->
                    CompletableFuture.completedFuture(
                        ticketJson("never-leaked", Instant.now().plusSeconds(600).toString())
                    )
                },
                supportsMediaStream = { true },
                endpointProvider = {
                    MediaEndpoint(
                        baseUrl = server.url("/").toString().trimEnd('/'),
                        tlsConfig = MediaTlsConfig.Pinned(wrongPin) { pins.add(it) }
                    )
                }
            ).use { client ->
                val failure = assertThrows(IOException::class.java) {
                    client.openStream("ws-1", MediaTicketSource.File("secret.mp4"))
                }
                assertTrue(
                    "Expected TLS handshake failure, got ${failure.javaClass.name}",
                    failure is SSLHandshakeException || failure.cause is SSLHandshakeException
                )
                assertEquals(listOf(false), pins)
                assertEquals(0, server.requestCount)
            }
        }
    }

    @Test
    fun `plaintext endpoints and HTTP redirects are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            MediaEndpoint("http://127.0.0.1:5181", MediaTlsConfig.SystemCa)
        }
        assertThrows(IllegalArgumentException::class.java) {
            mediaBaseUrlFromWebSocketEndpoint("ws://127.0.0.1:5181/ws")
        }
        assertEquals(
            "https://127.0.0.1:5181",
            mediaBaseUrlFromWebSocketEndpoint("wss://127.0.0.1:5181/ws")
        )
        server().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "https://evil.example/steal")
            )
            MediaStreamClient(
                rpc = MediaTicketRpc { _, _ ->
                    CompletableFuture.completedFuture(
                        ticketJson("tok-redirect", Instant.now().plusSeconds(600).toString())
                    )
                },
                supportsMediaStream = { true },
                endpointProvider = { pinnedEndpoint(server, fingerprint) }
            ).use { client ->
                client.openStream("ws-1", MediaTicketSource.File("video.mp4")).use { res ->
                    assertEquals(302, res.statusCode)
                }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun `http 206 range streaming forwards Range and If-Range headers`() {
        server().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 4-9/16")
                    .setHeader("Accept-Ranges", "bytes")
                    .setHeader("ETag", "\"etag-1\"")
                    .setBody("456789")
            )
            MediaStreamClient(
                rpc = MediaTicketRpc { _, _ ->
                    CompletableFuture.completedFuture(
                        ticketJson("range-tok", Instant.now().plusSeconds(600).toString())
                    )
                },
                supportsMediaStream = { true },
                endpointProvider = { pinnedEndpoint(server, fingerprint) }
            ).use { client ->
                client.openStream(
                    "ws-1",
                    MediaTicketSource.File("clip.mp4"),
                    MediaStreamRequest(method = "GET", range = "bytes=4-9", ifRange = "\"etag-1\"")
                ).use { res ->
                    assertEquals(206, res.statusCode)
                    assertEquals("video/mp4", res.contentType)
                    assertEquals("bytes 4-9/16", res.contentRange)
                    assertEquals("bytes", res.acceptRanges)
                    assertEquals("\"etag-1\"", res.etag)
                    assertArrayEquals("456789".toByteArray(), res.body?.readBytes())
                }
                val recorded = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("bytes=4-9", recorded.getHeader("Range"))
                assertEquals("\"etag-1\"", recorded.getHeader("If-Range"))
            }
        }
    }

    @Test
    fun `downloadToFile supports 304 not modified and enforces maxBytes`() {
        val dir = Files.createTempDirectory("media-download").toFile()
        try {
            server().use { server ->
                server.enqueue(
                    MockResponse()
                        .setResponseCode(304)
                        .setHeader("ETag", "\"same\"")
                        .setHeader("Cache-Control", "private, no-cache")
                )
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "image/png")
                        .setHeader("ETag", "\"v2\"")
                        .setBody("1234567890")
                )
                MediaStreamClient(
                    rpc = MediaTicketRpc { _, _ ->
                        CompletableFuture.completedFuture(
                            ticketJson("dl-tok", Instant.now().plusSeconds(600).toString())
                        )
                    },
                    supportsMediaStream = { true },
                    endpointProvider = { pinnedEndpoint(server, fingerprint) }
                ).use { client ->
                    val target = File(dir, "img.png")
                    val notModified = client.downloadToFile(
                        "ws-1",
                        MediaTicketSource.File("img.png"),
                        target,
                        maxBytes = 1024,
                        ifNoneMatch = "\"same\""
                    )
                    assertTrue(notModified is MediaDownloadResult.NotModified)
                    assertEquals(
                        "\"same\"",
                        server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("If-None-Match")
                    )

                    assertThrows(IOException::class.java) {
                        client.downloadToFile(
                            "ws-1",
                            MediaTicketSource.File("img.png"),
                            target,
                            maxBytes = 5
                        )
                    }
                    assertFalse(target.exists())
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `fallback eligibility classifies capability and unsupported media errors`() {
        assertTrue(MediaStreamUnavailableException().isMediaStreamFallbackEligible())
        assertTrue(
            RpcException(RpcError(-32601, "Method not found")).isMediaStreamFallbackEligible()
        )
        assertTrue(
            RpcException(
                RpcError(
                    -32602,
                    "Unsupported media type",
                    buildJsonObject { put("code", "unsupported-media-type") }
                )
            ).isMediaStreamFallbackEligible()
        )
        assertTrue(MediaHttpException(415).isMediaStreamFallbackEligible())
        assertFalse(MediaHttpException(500).isMediaStreamFallbackEligible())
        assertFalse(
            RpcException(RpcError(-32603, "File not found")).isMediaStreamFallbackEligible()
        )
    }

    @Test
    fun `rpcSession exposes mediaStream capability and clears tickets on disconnect`() {
        server().use { server ->
            val ready = CountDownLatch(1)
            val mints = AtomicInteger()
            var transportListener: WssTransport.Listener? = null
            val session = RpcSession(
                transportFactory = { listener ->
                    transportListener = listener
                    fakeMediaSessionTransport(listener, mints)
                },
                helloParams = JsonObject(emptyMap()),
                onState = { if (it == SessionState.READY) ready.countDown() },
                mediaEndpointProvider = { pinnedEndpoint(server, fingerprint) }
            )
            session.use {
                session.connect()
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                assertEquals(1, session.mediaStreamCapability)
                assertTrue(session.supportsMediaStream)
                val client = requireNotNull(session.mediaStreamClient)
                assertEquals(
                    "sess-1",
                    client.resolveTicket("ws-1", MediaTicketSource.File("a.mp4")).ticket.ticket
                )
                assertEquals(1, mints.get())

                transportListener!!.onClosed(1001, "restart")
                Thread.sleep(100)
                session.recoverNow()
                val refreshed = awaitTicket(client, "ws-1", MediaTicketSource.File("a.mp4"))
                assertEquals("sess-2", refreshed.ticket.ticket)
                assertEquals(2, mints.get())
            }
        }
    }

    @Test
    fun `pinned media client retries stale keep-alive sockets and evicts pool on clearTickets`() {
        server().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("chunk-1")
                    .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("chunk-2")
            )
            MediaStreamClient(
                rpc = MediaTicketRpc { _, _ ->
                    CompletableFuture.completedFuture(
                        ticketJson("keepalive-tok", Instant.now().plusSeconds(600).toString())
                    )
                },
                supportsMediaStream = { true },
                endpointProvider = { pinnedEndpoint(server, fingerprint) }
            ).use { client ->
                val tls = MediaTlsConfig.Pinned(fingerprint)
                assertTrue(client.httpClient(tls).retryOnConnectionFailure)

                client.openStream("ws-1", MediaTicketSource.File("clip.mp4")).use { first ->
                    assertEquals(200, first.statusCode)
                    assertEquals("chunk-1", first.body?.readBytes()?.toString(Charsets.UTF_8))
                }
                client.openStream("ws-1", MediaTicketSource.File("clip.mp4")).use { second ->
                    assertEquals(200, second.statusCode)
                    assertEquals("chunk-2", second.body?.readBytes()?.toString(Charsets.UTF_8))
                }
                assertEquals(1, client.httpClient(tls).connectionPool.idleConnectionCount())

                client.clearTickets()
                assertEquals(0, client.httpClient(tls).connectionPool.idleConnectionCount())
            }
        }
    }

    private fun fakeMediaSessionTransport(
        listener: WssTransport.Listener,
        mints: AtomicInteger
    ): SessionTransport = object : SessionTransport {
        override fun connect() = listener.onOpen()
        override fun send(message: JsonRpcMessage): Boolean {
            val req = message as JsonRpcMessage.Request
            val result = when (req.method) {
                "client.hello" -> buildJsonObject {
                    put(
                        "server",
                        buildJsonObject {
                            put("capabilities", buildJsonObject { put("mediaStream", 1) })
                        }
                    )
                }
                "media.mintTicket" -> ticketJson(
                    "sess-${mints.incrementAndGet()}",
                    Instant.now().plusSeconds(600).toString()
                )
                else -> JsonPrimitive(true)
            }
            listener.onMessage(JsonRpcMessage.Success(req.id, result))
            return true
        }
        override fun close() = Unit
    }

    private fun awaitTicket(
        client: MediaStreamClient,
        workspaceId: String,
        source: MediaTicketSource
    ): ResolvedMediaTicket {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var lastError: Throwable? = null
        while (System.nanoTime() < deadline) {
            val attempt = runCatching { client.resolveTicket(workspaceId, source) }
            if (attempt.isSuccess) return attempt.getOrThrow()
            lastError = attempt.exceptionOrNull()
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting for ticket after reconnect", lastError)
    }

    private fun server(): MockWebServer = MockWebServer().apply {
        val certificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        useHttps(certificates.sslSocketFactory(), false)
        start()
    }

    private fun pinnedEndpoint(server: MockWebServer, pin: String) = MediaEndpoint(
        baseUrl = server.url("/").toString().trimEnd('/'),
        tlsConfig = MediaTlsConfig.Pinned(pin)
    )

    private fun ticketJson(ticket: String, expiresAt: String) = buildJsonObject {
        put("ticket", ticket)
        put("path", "/media/$ticket")
        put("expiresAt", expiresAt)
        put("mimeType", "video/mp4")
        put("size", 1024)
        put("etag", "\"etag-1\"")
    }
}
