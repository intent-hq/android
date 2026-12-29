package dev.intentapp.android.files

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import dev.intent.core.protocol.CertificateFingerprint
import dev.intent.core.protocol.MediaTlsConfig
import dev.intent.core.protocol.media.MediaEndpoint
import dev.intent.core.protocol.media.MediaStreamClient
import dev.intent.core.protocol.media.MediaTicketRpc
import dev.intent.core.protocol.media.MediaTicketSource
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TicketRefreshingDataSourceTest {
    private val certificate = HeldCertificate.Builder().commonName("test daemon").build()
    private val fingerprint = CertificateFingerprint.of(certificate.certificate)

    @Test
    fun rangeRequestStreamsHttp206SliceThroughPinnedOkHttpDataSource() {
        server().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 4-9/20")
                    .setHeader("Accept-Ranges", "bytes")
                    .setBody("456789")
            )
            mediaClient(server, fingerprint) { id -> ticket("tok-$id") }.use { client ->
                val stream = VideoPlaybackSource.RemoteStream(
                    mediaClient = client,
                    workspaceId = "ws-1",
                    source = MediaTicketSource.File("clip.mp4"),
                    mimeType = "video/mp4",
                    size = 20L
                )
                val dataSource = TicketRefreshingDataSource.Factory(stream).createDataSource()
                val spec = DataSpec.Builder()
                    .setUri(Uri.parse(STREAM_PLACEHOLDER_URI))
                    .setPosition(4L)
                    .setLength(6L)
                    .build()
                try {
                    val length = dataSource.open(spec)
                    assertEquals(6L, length)
                    assertArrayEquals("456789".toByteArray(), readAll(dataSource))
                } finally {
                    dataSource.close()
                }
                val request = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/media/tok-1", request.path)
                assertEquals("bytes=4-9", request.getHeader("Range"))
                assertNull(request.getHeader("Authorization"))
            }
        }
    }

    @Test
    fun refreshesTicketOnceOn401And403DuringExoPlayerOpen() {
        server().use { server ->
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 0-3/4")
                    .setBody("abcd")
            )
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("efgh")
            )
            val mints = AtomicInteger()
            mediaClient(server, fingerprint) { ticket("tok-${mints.incrementAndGet()}") }.use { c ->
                val stream = VideoPlaybackSource.RemoteStream(
                    mediaClient = c,
                    workspaceId = "ws-1",
                    source = MediaTicketSource.Asset("demo.mp4"),
                    mimeType = "video/mp4",
                    size = 4L
                )
                val factory = TicketRefreshingDataSource.Factory(stream)

                val first = factory.createDataSource()
                try {
                    first.open(DataSpec(Uri.parse(STREAM_PLACEHOLDER_URI)))
                    assertArrayEquals("abcd".toByteArray(), readAll(first))
                } finally {
                    first.close()
                }
                assertEquals("/media/tok-1", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
                assertEquals("/media/tok-2", server.takeRequest(5, TimeUnit.SECONDS)!!.path)

                val second = factory.createDataSource()
                try {
                    second.open(DataSpec(Uri.parse(STREAM_PLACEHOLDER_URI)))
                    assertArrayEquals("efgh".toByteArray(), readAll(second))
                } finally {
                    second.close()
                }
                assertEquals("/media/tok-2", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
                assertEquals("/media/tok-3", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
                assertEquals(3, mints.get())
            }
        }
    }

    @Test
    fun pinnedTlsMismatchRejectsBeforeSendingTicket() {
        server().use { server ->
            mediaClient(server, "00".repeat(32)) { ticket("never-sent") }.use { client ->
                val stream = VideoPlaybackSource.RemoteStream(
                    mediaClient = client,
                    workspaceId = "ws-1",
                    source = MediaTicketSource.File("clip.mp4"),
                    mimeType = "video/mp4",
                    size = 100L
                )
                val dataSource = TicketRefreshingDataSource.Factory(stream).createDataSource()
                assertThrows(HttpDataSource.HttpDataSourceException::class.java) {
                    dataSource.open(DataSpec(Uri.parse(STREAM_PLACEHOLDER_URI)))
                }
                dataSource.close()
                assertEquals(0, server.requestCount)
            }
        }
    }

    private fun readAll(source: TicketRefreshingDataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (true) {
            val read = source.read(buf, 0, buf.size)
            if (read < 0) break
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun server(): MockWebServer = MockWebServer().apply {
        val certificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        useHttps(certificates.sslSocketFactory(), false)
        start()
    }

    private fun mediaClient(
        server: MockWebServer,
        pin: String,
        ticketFactory: (Int) -> kotlinx.serialization.json.JsonObject
    ): MediaStreamClient {
        val count = AtomicInteger()
        return MediaStreamClient(
            rpc = MediaTicketRpc { _, _ ->
                CompletableFuture.completedFuture(ticketFactory(count.incrementAndGet()))
            },
            supportsMediaStream = { true },
            endpointProvider = {
                MediaEndpoint(
                    server.url("/").toString().trimEnd('/'),
                    MediaTlsConfig.Pinned(pin)
                )
            }
        )
    }

    private fun ticket(token: String) = buildJsonObject {
        put("ticket", token)
        put("path", "/media/$token")
        put("expiresAt", Instant.now().plusSeconds(600).toString())
        put("mimeType", "video/mp4")
        put("size", 20)
        put("etag", "\"etag-1\"")
    }
}
