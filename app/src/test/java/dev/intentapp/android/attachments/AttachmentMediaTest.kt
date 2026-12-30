package dev.intentapp.android.attachments

import dev.intent.core.protocol.CertificateFingerprint
import dev.intent.core.protocol.MediaTlsConfig
import dev.intent.core.protocol.attachments.AttachmentRpc
import dev.intent.core.protocol.media.MediaEndpoint
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketRpc
import dev.intent.core.protocol.media.MediaTicketSource
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentMediaTest {
    @Test
    fun savedAssetsUseTheirWorkspaceAndSessionWithoutFileFallback() {
        val directory = Files.createTempDirectory("assets").toFile()
        try {
            var calls = 0
            var valid = false
            val rpc = AttachmentRpc { method, params ->
                calls++
                assertEquals("note.readAsset", method)
                assertEquals("linked", params.getValue("workspaceId").jsonPrimitive.content)
                assertEquals("chart.png", params.getValue("asset").jsonPrimitive.content)
                assertEquals(2, params.size)
                CompletableFuture.completedFuture(
                    buildJsonObject {
                        put("data", if (valid) "cGhvdG8=" else "invalid%%")
                        put("mimeType", "image/png")
                    }
                )
            }
            val reference = noteMediaReference(
                "workspace-asset://linked/chart.png?backend=other",
                "Chart",
                true
            )!!
            val source = AttachmentMedia(rpc, "current", directory, "session-one")
            assertFalse(runCatching { source.load(reference).join() }.isSuccess)
            valid = true
            val file = source.load(reference).join()
            assertEquals("photo", file.readText())
            assertEquals(file, source.load(reference).join())
            assertEquals(2, calls)
            val other = AttachmentMedia(rpc, "current", directory, "session-two")
            assertNotEquals(file, other.load(reference).join())
            assertEquals(3, calls)
            assertFalse(directory.walkTopDown().any { it.extension == "part" })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun pathDownloadsUseWorkspaceScopeAndCacheOnlyCompleteBytes() {
        val directory = Files.createTempDirectory("media").toFile()
        try {
            var calls = 0
            var valid = false
            val rpc = AttachmentRpc { method, params ->
                calls++
                assertEquals("file.readChunk", method)
                assertEquals("ws", params.getValue("workspaceId").jsonPrimitive.content)
                CompletableFuture.completedFuture(
                    buildJsonObject {
                        put("content", Base64.getEncoder().encodeToString("photo".toByteArray()))
                        put("bytesRead", if (valid) 5 else 6)
                        put("size", 5)
                    }
                )
            }
            val source = AttachmentMedia(rpc, "ws", directory, "principal-a")
            val reference = MediaReference("photo", true, path = ".intent/attachments/photo.jpg")
            assertFalse(runCatching { source.load(reference).join() }.isSuccess)
            valid = true
            val first = source.load(reference).join()
            assertEquals("photo", first.readText())
            assertEquals(first, source.load(reference).join())
            assertEquals(2, calls)
            val other = AttachmentMedia(rpc, "ws", directory, "principal-b").load(reference).join()
            assertNotEquals(first, other)
            assertEquals(3, calls)
            assertFalse(directory.walkTopDown().any { it.extension == "part" })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun workspaceImagesUseMediaHttpWithEtagRevalidation() {
        val directory = Files.createTempDirectory("media-http").toFile()
        val cert = HeldCertificate.Builder().commonName("daemon").build()
        val pin = CertificateFingerprint.of(cert.certificate)
        httpsServer(cert).use { server ->
            server.enqueue(imageResponse(200, "\"file-v1\"", "private, no-cache", "image-v1"))
            server.enqueue(imageResponse(304, "\"file-v1\"", "private, no-cache"))
            server.enqueue(imageResponse(200, "\"file-v2\"", "private, no-cache", "image-v2"))
            val rpcCalls = AtomicInteger()
            testMediaClient(server, pin, "image/png").use { client ->
                val source = AttachmentMedia(
                    rpc = AttachmentRpc { _, _ ->
                        rpcCalls.incrementAndGet()
                        error("JSON-RPC chunk reads must not run when mediaStream succeeds")
                    },
                    workspaceId = "ws-1",
                    directory = directory,
                    scope = "principal-a",
                    mediaClient = client
                )
                val fileRef = MediaReference("diagram.png", true, path = "docs/diagram.png")
                val v1 = source.load(fileRef).join()
                assertEquals("image-v1", v1.readText())
                assertNull(server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("If-None-Match"))

                val cached = source.load(fileRef).join()
                assertEquals(v1, cached)
                assertEquals("image-v1", cached.readText())
                assertEquals(
                    "\"file-v1\"",
                    server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("If-None-Match")
                )

                val v2 = source.load(fileRef).join()
                assertEquals("image-v2", v2.readText())
                assertEquals(
                    "\"file-v1\"",
                    server.takeRequest(5, TimeUnit.SECONDS)!!.getHeader("If-None-Match")
                )
                assertEquals(0, rpcCalls.get())
            }
        }
        directory.deleteRecursively()
    }

    @Test
    fun immutableNoteAssetsReuseDiskCacheWithoutRefetch() {
        val directory = Files.createTempDirectory("media-immutable").toFile()
        val cert = HeldCertificate.Builder().commonName("daemon").build()
        val pin = CertificateFingerprint.of(cert.certificate)
        httpsServer(cert).use { server ->
            server.enqueue(
                imageResponse(
                    200,
                    "\"asset-1\"",
                    "private, max-age=31536000, immutable",
                    "immutable-asset"
                )
            )
            testMediaClient(server, pin, "image/png").use { client ->
                val source = AttachmentMedia(
                    rpc = AttachmentRpc { _, _ -> error("Unexpected RPC") },
                    workspaceId = "ws-1",
                    directory = directory,
                    scope = "principal-a",
                    mediaClient = client
                )
                val assetRef =
                    noteMediaReference("workspace-asset://linked/shot.png", "Shot", true)!!
                val first = source.load(assetRef).join()
                assertEquals("immutable-asset", first.readText())
                assertEquals(1, server.requestCount)
                assertEquals(first, source.load(assetRef).join())
                assertEquals(1, server.requestCount)
            }
        }
        directory.deleteRecursively()
    }

    @Test
    fun truncatedNoteAssetFallsBackToReadAssetChunk() {
        val directory = Files.createTempDirectory("asset-chunks").toFile()
        try {
            val payload = "chunked-asset-bytes".toByteArray()
            val methods = mutableListOf<String>()
            val rpc = AttachmentRpc { method, params ->
                methods.add(method)
                when (method) {
                    "note.readAsset" -> CompletableFuture.completedFuture(
                        buildJsonObject {
                            put("data", "")
                            put("mimeType", "image/png")
                            put("truncated", true)
                            put("totalBytes", payload.size)
                        }
                    )
                    "note.readAssetChunk" -> {
                        val offset = params.getValue("offset").jsonPrimitive.int
                        val end = minOf(payload.size, offset + 8)
                        val slice = payload.copyOfRange(offset, end)
                        CompletableFuture.completedFuture(
                            buildJsonObject {
                                put("content", Base64.getEncoder().encodeToString(slice))
                                put("bytesRead", slice.size)
                                put("size", payload.size)
                            }
                        )
                    }
                    else -> error("Unexpected RPC $method")
                }
            }
            val ref = noteMediaReference("workspace-asset://linked/large.png", "Large", true)!!
            val file = AttachmentMedia(rpc, "ws", directory, "scope-1").load(ref).join()
            assertEquals("chunked-asset-bytes", file.readText())
            assertEquals(
                listOf(
                    "note.readAsset",
                    "note.readAssetChunk",
                    "note.readAssetChunk",
                    "note.readAssetChunk"
                ),
                methods
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun videoLoadStoreStreamsWhenMediaStreamSupportedAndFallsBackOtherwise() {
        val directory = Files.createTempDirectory("video-store").toFile()
        val cert = HeldCertificate.Builder().commonName("daemon").build()
        val pin = CertificateFingerprint.of(cert.certificate)
        httpsServer(cert).use { server ->
            var supported = true
            val chunkCalls = AtomicInteger()
            testMediaClient(server, pin, "video/mp4") { supported }.use { client ->
                val source = AttachmentMedia(
                    rpc = AttachmentRpc { method, _ ->
                        chunkCalls.incrementAndGet()
                        assertEquals("note.readAsset", method)
                        CompletableFuture.completedFuture(
                            buildJsonObject {
                                put(
                                    "data",
                                    Base64.getEncoder().encodeToString("video".toByteArray())
                                )
                                put("mimeType", "video/mp4")
                            }
                        )
                    },
                    workspaceId = "ws-1",
                    directory = directory,
                    scope = "scope-v",
                    mediaClient = client
                )
                val videoRef =
                    noteMediaReference("workspace-asset://linked/clip.mp4", "Clip", true)!!
                val streamState = loadSync(source, videoRef)
                assertNotNull(streamState.stream)
                assertNull(streamState.file)
                assertEquals(MediaTicketSource.Asset("clip.mp4"), streamState.stream?.source)
                assertEquals(0, chunkCalls.get())

                supported = false
                val fallbackState = loadSync(source, videoRef)
                assertNull(fallbackState.stream)
                assertEquals("video", fallbackState.file?.readText())
                assertEquals(1, chunkCalls.get())
            }
        }
        directory.deleteRecursively()
    }

    @Test
    fun pinnedTlsMismatchFailsWithoutSilentRpcFallback() {
        val directory = Files.createTempDirectory("tls-fail").toFile()
        val cert = HeldCertificate.Builder().commonName("daemon").build()
        httpsServer(cert).use { server ->
            val rpcCalls = AtomicInteger()
            testMediaClient(server, "00".repeat(32), "image/png").use { client ->
                val source = AttachmentMedia(
                    rpc = AttachmentRpc { _, _ ->
                        rpcCalls.incrementAndGet()
                        error("Must not silently fall back on TLS mismatch")
                    },
                    workspaceId = "ws-1",
                    directory = directory,
                    scope = "scope-tls",
                    mediaClient = client
                )
                val ref = MediaReference("shot.png", true, path = "shot.png")
                assertTrue(runCatching { source.load(ref).join() }.isFailure)
                assertEquals(0, server.requestCount)
                assertEquals(0, rpcCalls.get())
            }
        }
        directory.deleteRecursively()
    }

    private fun loadSync(source: MediaSource, reference: MediaReference): MediaLoadState {
        val store = MediaLoadStore(source, reference)
        store.load()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (store.state.value.loading && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        return store.state.value.also { store.close() }
    }

    private fun testMediaClient(
        server: MockWebServer,
        pin: String,
        mimeType: String,
        supported: () -> Boolean = { true }
    ): MediaStreamClient {
        val mintCalls = AtomicInteger()
        return MediaStreamClient(
            rpc = MediaTicketRpc { _, _ ->
                val id = mintCalls.incrementAndGet()
                CompletableFuture.completedFuture(
                    buildJsonObject {
                        put("ticket", "tok-$id")
                        put("path", "/media/tok-$id")
                        put("expiresAt", Instant.now().plusSeconds(600).toString())
                        put("mimeType", mimeType)
                        put("size", 16)
                        put("etag", "\"etag-$id\"")
                    }
                )
            },
            supportsMediaStream = supported,
            endpointProvider = {
                MediaEndpoint(server.url("/").toString().trimEnd('/'), MediaTlsConfig.Pinned(pin))
            }
        )
    }

    private fun imageResponse(
        code: Int,
        etag: String,
        cacheControl: String,
        body: String? = null
    ): MockResponse = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "image/png")
        .setHeader("ETag", etag)
        .setHeader("Cache-Control", cacheControl)
        .apply { if (body != null) setBody(body) }

    private fun httpsServer(cert: HeldCertificate): MockWebServer = MockWebServer().apply {
        val certs = HandshakeCertificates.Builder().heldCertificate(cert).build()
        useHttps(certs.sslSocketFactory(), false)
        start()
    }
}
