package dev.intentapp.android.files

import dev.intent.core.protocol.CertificateFingerprint
import dev.intent.core.protocol.MediaTlsConfig
import dev.intent.core.protocol.RpcError
import dev.intent.core.protocol.media.MediaEndpoint
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketRpc
import dev.intent.core.protocol.media.MediaTicketSource
import dev.intent.core.protocol.session.RpcException
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceFileSourceTest {
    @Test
    fun listsUseWorkspaceAndPathWithNoPaging() {
        val source = WorkspaceFileSource(
            WorkspaceFileRpc { method, params ->
                assertEquals("file.list", method)
                assertEquals(setOf("workspaceId", "path"), params.keys)
                assertEquals("workspace", params.getValue("workspaceId").jsonPrimitive.content)
                assertEquals("src", params.getValue("path").jsonPrimitive.content)
                CompletableFuture.completedFuture(
                    Json.parseToJsonElement("""[{"name":"a.txt","type":"file"}]""")
                )
            },
            "workspace"
        )
        assertEquals("src/a.txt", source.list("src").join().single().path)
    }

    @Test
    fun chunksUseIosWindowAndPreserveUtf8AcrossChunkBoundary() = temporary { directory ->
        val data = ("a".repeat(FILE_CHUNK_BYTES - 1) + "é").toByteArray()
        val offsets = mutableListOf<Int>()
        val source = source { params ->
            assertEquals("workspace", params.getValue("workspaceId").jsonPrimitive.content)
            assertEquals("file.txt", params.getValue("path").jsonPrimitive.content)
            assertEquals(FILE_CHUNK_BYTES, params.getValue("length").jsonPrimitive.int)
            val offset = params.getValue("offset").jsonPrimitive.int
            offsets.add(offset)
            chunk(data.copyOfRange(offset, minOf(data.size, offset + FILE_CHUNK_BYTES)), data.size)
        }
        val file = source.download("file.txt", directory, TEXT_MAX_BYTES)
        assertEquals(data.toString(Charsets.UTF_8), readWorkspaceText(file))
        assertEquals(listOf(0, FILE_CHUNK_BYTES), offsets)
    }

    @Test
    fun emptyFileAndExactLimitAreAllowed() = temporary { directory ->
        val empty = source { chunk(byteArrayOf(), 0) }.download("empty", directory, TEXT_MAX_BYTES)
        assertEquals("", readWorkspaceText(empty))
        val exact = source { chunk("abc".toByteArray(), 3) }.download("limit", directory, 3)
        assertEquals("abc", readWorkspaceText(exact))
    }

    @Test
    fun invalidChunksAndOversizeRemovePartialFiles() = temporary { directory ->
        val replies = listOf(
            chunk(byteArrayOf(), TEXT_MAX_BYTES + 1),
            chunk(byteArrayOf(), 1),
            chunk(byteArrayOf(1), 0),
            buildJsonObject {
                put("content", "!")
                put("bytesRead", 1)
                put("size", 1)
            },
            buildJsonObject {
                put("content", "YQ==")
                put("bytesRead", 2)
                put("size", 2)
            }
        )
        replies.forEach {
            assertTrue(
                runCatching {
                    source { _ -> it }.download("bad", directory, TEXT_MAX_BYTES)
                }.isFailure
            )
            assertFalse(File(directory, "bad").exists())
        }
        var calls = 0
        val changing = source {
            calls++
            chunk(byteArrayOf(1), if (calls == 1) 3 else 4)
        }
        assertTrue(
            runCatching {
                changing.download("changing", directory, TEXT_MAX_BYTES)
            }.isFailure
        )
        assertFalse(File(directory, "changing").exists())
    }

    @Test
    fun strictTextRejectsBinaryAndInvalidUtf8AndPaths() = temporary { directory ->
        listOf(byteArrayOf(0), byteArrayOf(0xC3.toByte(), 0x28)).forEach {
            val file = File(directory, "binary").apply { writeBytes(it) }
            assertTrue(runCatching { readWorkspaceText(file) }.isFailure)
        }
        assertTrue(
            runCatching {
                source {
                    error("No RPC expected")
                }.download("../outside", directory, TEXT_MAX_BYTES)
            }.isFailure
        )
        assertEquals(WorkspacePreviewKind.IMAGE, workspacePreviewKind("a.PNG"))
        assertEquals(WorkspacePreviewKind.PDF, workspacePreviewKind("a.pdf"))
        assertEquals(WorkspacePreviewKind.TEXT, workspacePreviewKind("Makefile"))
    }

    @Test
    fun prepareVideoStreamUsesMediaTicketAndFallsBackWhenUnsupportedOrAbsent() {
        val cert = HeldCertificate.Builder().commonName("daemon").build()
        val pin = CertificateFingerprint.of(cert.certificate)
        httpsServer(cert).use { server ->
            val chunkCalls = AtomicInteger()
            var mediaStreamCap = true
            var unsupported = false
            val client = testMediaClient(server, pin, { mediaStreamCap }) { method ->
                assertEquals("media.mintTicket", method)
                if (unsupported) {
                    unsupportedMediaError()
                } else {
                    ticketResponse("vid-tok", "video/mp4", 2048)
                }
            }
            client.use {
                val source = WorkspaceFileSource(
                    WorkspaceFileRpc { _, _ ->
                        chunkCalls.incrementAndGet()
                        error("Video streaming should not read JSON-RPC chunks")
                    },
                    "ws-1",
                    mediaClient = it
                )
                val stream = source.prepareVideoStream("demos/clip.mp4")
                assertNotNull(stream)
                assertEquals("video/mp4", stream?.mimeType)
                assertEquals(2048L, stream?.size)
                assertEquals(MediaTicketSource.File("demos/clip.mp4"), stream?.source)
                assertEquals(0, chunkCalls.get())

                unsupported = true
                assertNull(source.prepareVideoStream("demos/legacy.mov"))

                unsupported = false
                mediaStreamCap = false
                assertNull(source.prepareVideoStream("demos/clip.mp4"))
            }
        }
    }

    @Test
    fun imageDownloadUsesMediaHttpWhenSupportedAndFallsBackToChunksOtherwise() = temporary { dir ->
        val cert = HeldCertificate.Builder().commonName("daemon").build()
        val pin = CertificateFingerprint.of(cert.certificate)
        httpsServer(cert).use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setHeader("ETag", "\"img-1\"")
                    .setBody("png-binary")
            )
            var supported = true
            val chunkCalls = AtomicInteger()
            val client = testMediaClient(server, pin, { supported }) {
                ticketResponse("img-tok", "image/png", 10)
            }
            client.use {
                val source = WorkspaceFileSource(
                    WorkspaceFileRpc { method, _ ->
                        assertEquals("file.readChunk", method)
                        chunkCalls.incrementAndGet()
                        CompletableFuture.completedFuture(chunk("fallback".toByteArray(), 8))
                    },
                    "ws-1",
                    mediaClient = it
                )
                val streamed = source.download("pic.png", dir, IMAGE_MAX_BYTES)
                assertEquals("png-binary", streamed.readText())
                assertEquals(0, chunkCalls.get())
                assertEquals("/media/img-tok", server.takeRequest(5, TimeUnit.SECONDS)!!.path)

                supported = false
                val fallback = source.download("old.png", dir, IMAGE_MAX_BYTES)
                assertEquals("fallback", fallback.readText())
                assertEquals(1, chunkCalls.get())
            }
        }
    }

    private fun testMediaClient(
        server: MockWebServer,
        pin: String,
        supported: () -> Boolean,
        mint: (String) -> CompletableFuture<JsonElement>
    ) = MediaStreamClient(
        rpc = MediaTicketRpc { method, _ -> mint(method) },
        supportsMediaStream = supported,
        endpointProvider = {
            MediaEndpoint(server.url("/").toString().trimEnd('/'), MediaTlsConfig.Pinned(pin))
        }
    )

    private fun ticketResponse(token: String, mime: String, size: Int) =
        CompletableFuture.completedFuture<JsonElement>(
            buildJsonObject {
                put("ticket", token)
                put("path", "/media/$token")
                put("expiresAt", Instant.now().plusSeconds(600).toString())
                put("mimeType", mime)
                put("size", size)
                put("etag", "\"$token\"")
            }
        )

    private fun unsupportedMediaError(): CompletableFuture<JsonElement> =
        CompletableFuture.failedFuture(
            RpcException(
                RpcError(
                    -32602,
                    "Unsupported media type",
                    buildJsonObject { put("code", "unsupported-media-type") }
                )
            )
        )

    private fun httpsServer(cert: HeldCertificate): MockWebServer = MockWebServer().apply {
        val certs = HandshakeCertificates.Builder().heldCertificate(cert).build()
        useHttps(certs.sslSocketFactory(), false)
        start()
    }

    private fun source(reply: (JsonObject) -> JsonElement) = WorkspaceFileSource(
        WorkspaceFileRpc {
                method,
                params
            ->
            assertEquals("file.readChunk", method)
            CompletableFuture.completedFuture(reply(params))
        },
        "workspace"
    )

    private fun chunk(bytes: ByteArray, size: Int) = buildJsonObject {
        put("content", Base64.getEncoder().encodeToString(bytes))
        put("bytesRead", bytes.size)
        put("size", size)
    }

    private fun temporary(test: (File) -> Unit) {
        val directory = Files.createTempDirectory("files-test").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }
}
