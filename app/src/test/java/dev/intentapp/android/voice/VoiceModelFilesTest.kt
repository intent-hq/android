package dev.intentapp.android.voice

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A partial, wrong or cancelled download must never count as an installed model. */
class VoiceModelFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val content = ByteArray(300_000) { (it * 31).toByte() }
    private lateinit var directory: File

    @Before fun start() {
        server.start()
        directory = File(folder.root, "model")
    }

    @After fun stop() = server.shutdown()

    @Test
    fun verifiedDownloadStillNeedsTheInstalledMarker() = runBlocking {
        server.enqueue(body(content))
        val files = files()
        val progress = mutableListOf<Double>()
        files.download(progress::add)

        assertArrayEquals(content, files.file("model.bin").readBytes())
        assertEquals(1.0, progress.last(), 0.0)
        assertEquals(progress.sorted(), progress)
        assertFalse(files.isInstalled)
        files.markInstalled()
        assertTrue(files.isInstalled)
        files.file("model.bin").writeBytes(content.copyOf(10))
        assertFalse(files.isInstalled)
    }

    @Test
    fun droppedConnectionResumesFromThePartialFile() = runBlocking {
        server.enqueue(body(content).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val files = files()
        assertFails { files.download {} }
        assertFalse(files.isInstalled)
        assertFalse(files.file("model.bin").exists())
        assertNull(server.takeRequest().getHeader("Range"))

        val saved = File(directory, "model.bin.part").length().toInt()
        assertTrue(saved in 1 until content.size)
        server.enqueue(body(content.copyOfRange(saved, content.size)).setResponseCode(206))
        files.download {}
        assertEquals("bytes=$saved-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(content, files.file("model.bin").readBytes())
    }

    @Test
    fun serverThatIgnoresTheRangeStartsAgain() = runBlocking {
        partial(content.copyOf(1_000))
        server.enqueue(body(content))
        val files = files()
        files.download {}
        assertArrayEquals(content, files.file("model.bin").readBytes())
    }

    @Test
    fun oversizedPartialFileIsDiscarded() = runBlocking {
        partial(ByteArray(content.size + 1))
        server.enqueue(body(content))
        files().download {}
        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test
    fun wrongContentIsRejectedAndDeleted() = runBlocking {
        server.enqueue(body(content.reversedArray()))
        val files = files()
        assertFails { files.download {} }
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun errorPageIsNotSaved() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("Unavailable"))
        assertFails { files().download {} }
        assertEquals(0L, File(directory, "model.bin.part").length())
    }

    @Test
    fun cancellingStopsTheDownload() = runBlocking {
        server.enqueue(
            body(content).throttleBody(20_000, 50, java.util.concurrent.TimeUnit.MILLISECONDS)
        )
        val files = files()
        val started = CompletableDeferred<Unit>()
        val download = launch(Dispatchers.IO) { files.download { started.complete(Unit) } }
        started.await()
        download.cancelAndJoin()
        assertFalse(files.file("model.bin").exists())
        assertFalse(files.isInstalled)
    }

    private fun files() = VoiceModelFiles(
        directory,
        server.url("/").toString().trimEnd('/'),
        listOf(
            VoiceModelFile(
                "model.bin",
                content.size.toLong(),
                MessageDigest.getInstance("SHA-256").digest(content)
                    .joinToString("") { "%02x".format(it) }
            )
        )
    )

    private fun partial(bytes: ByteArray) {
        directory.mkdirs()
        File(directory, "model.bin.part").writeBytes(bytes)
    }

    private fun body(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes))

    private suspend fun assertFails(action: suspend () -> Unit) {
        val failure = runCatching { action() }.exceptionOrNull()
        assertTrue("Expected an IOException, got $failure", failure is IOException)
    }
}
