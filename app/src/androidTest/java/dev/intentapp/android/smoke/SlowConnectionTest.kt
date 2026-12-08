package dev.intentapp.android.smoke

import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.JsonRpcMessage
import dev.intent.core.protocol.WssTransport
import dev.intent.core.protocol.pairing.ManualPairingInput
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intent.core.protocol.session.SessionState
import dev.intent.core.protocol.session.SessionTransport
import dev.intentapp.android.connection.ConnectionController
import dev.intentapp.android.connection.ConnectionRepository
import dev.intentapp.android.connection.ConnectionRoot
import dev.intentapp.android.connection.SavedConnection
import dev.intentapp.android.connection.createConnectionSession
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SlowConnectionTest {
    @get:Rule val compose = createIntentComposeRule()
    private val dark = mutableStateOf(false)

    @Test
    fun stalledPairingShowsStepsRetriesAndReturnsToConnections() {
        val repository = CountingConnections()
        val transports = AtomicInteger()
        lateinit var dispatcher: OnBackPressedDispatcher
        ConnectionController(
            repository,
            { saved, callback ->
                createConnectionSession(saved, callback, transport = { listener ->
                    // The first desktop never answers the socket; later ones never answer hello.
                    StalledServer(listener, opens = transports.incrementAndGet() > 1)
                })
            }
        ).use { controller ->
            compose.setContent {
                dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                IntentTheme(dark.value) {
                    Surface(Modifier.fillMaxSize()) { ConnectionRoot(controller, {}) }
                }
            }
            // The splash loops forever, so the test drives the frame clock.
            compose.mainClock.autoAdvance = false
            pair(controller, "desktop.test")
            advanceUntil { exists("launch-splash") }
            compose.onNodeWithTag("slow-connection").assertDoesNotExist()
            screenshots("connecting-splash")

            advanceUntil { exists("slow-connection") }
            compose.mainClock.advanceTimeBy(FADE_MILLIS)
            compose.onNodeWithTag("launch-splash").assertDoesNotExist()
            compose.onNodeWithText("Connecting to desktop.test:443").assertIsDisplayed()
            compose.onNodeWithContentDescription("Reaching your computer…, Current").assertExists()
            compose.onNodeWithContentDescription("Verify identity, Pending").assertExists()
            compose.onNodeWithContentDescription("Open workspaces, Pending").assertExists()
            compose.onNodeWithText("Taking longer than usual", substring = true)
                .assertIsDisplayed()
            screenshots("connecting-slow")

            compose.onNodeWithText("Retry now").performClick()
            advanceUntil { controller.state.value.phase == SessionState.HANDSHAKING }
            compose.mainClock.advanceTimeByFrame()
            assertEquals(2, transports.get())
            compose.onNodeWithTag("slow-connection").assertExists()
            compose.onNodeWithContentDescription("Reach your computer, Done").assertExists()
            compose.onNodeWithContentDescription("Verifying identity…, Current").assertExists()
            screenshots("connecting-verifying")

            compose.onNodeWithContentDescription("Back").performClick()
            advanceUntil { !exists("slow-connection") }
            compose.onNodeWithText("desktop.test:443").assertIsDisplayed()
            assertEquals(null, controller.state.value.activeId)
            screenshots("connecting-back")

            // A saved connection keeps the plain splash, like app launch.
            compose.onNodeWithText("desktop.test:443").performClick()
            advanceUntil { exists("launch-splash") }
            compose.mainClock.advanceTimeBy(BEYOND_CYCLE_MILLIS)
            compose.onNodeWithTag("launch-splash").assertExists()
            compose.onNodeWithTag("slow-connection").assertDoesNotExist()
            controller.disconnect()
            advanceUntil { !exists("launch-splash") }

            pair(controller, "studio.test")
            advanceUntil { exists("slow-connection") }
            compose.mainClock.advanceTimeBy(FADE_MILLIS)
            compose.onNodeWithText("Connecting to studio.test:443").assertIsDisplayed()
            compose.runOnIdle { dispatcher.onBackPressed() }
            advanceUntil { !exists("slow-connection") }
            compose.onNodeWithText("studio.test:443").assertIsDisplayed()
            assertEquals(null, controller.state.value.activeId)
            assertEquals(2, repository.list().size)
        }
    }

    private fun pair(controller: ConnectionController, host: String) {
        controller.prepareManual(ManualPairingInput(host, "443", "smoke-token", "AB".repeat(32)))
        advanceUntil {
            compose.onAllNodesWithText("Trust & Connect")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText("Trust & Connect").performClick()
    }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag)
        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun advanceUntil(condition: () -> Boolean) = compose.waitUntil(TIMEOUT) {
        compose.mainClock.advanceTimeBy(FRAME_STEP_MILLIS)
        condition()
    }

    private fun screenshots(name: String) {
        listOf(false, true).forEach { night ->
            compose.runOnIdle { dark.value = night }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val directory =
                InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
                    ?.let(::File)
                    ?: File(
                        instrumentation.targetContext.externalMediaDirs.first(),
                        "additional_test_output"
                    )
            check(directory.mkdirs() || directory.isDirectory)
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            File(directory, "$name-${if (night) "dark" else "light"}.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            bitmap.recycle()
        }
        compose.runOnIdle { dark.value = false }
        compose.mainClock.advanceTimeByFrame()
    }

    private companion object {
        const val TIMEOUT = 10_000L
        const val FRAME_STEP_MILLIS = 100L
        const val FADE_MILLIS = 500L
        const val BEYOND_CYCLE_MILLIS = 6_000L
    }
}

/** A desktop that accepts the pairing but stalls before the session is admitted. */
private class StalledServer(
    private val listener: WssTransport.Listener,
    private val opens: Boolean
) : SessionTransport {
    override fun connect() {
        if (opens) listener.onOpen()
    }
    override fun close() = Unit
    override fun send(message: JsonRpcMessage): Boolean = true
}

/** Like MemoryConnections, but each pairing gets its own ID. */
private class CountingConnections : ConnectionRepository {
    private val records = CopyOnWriteArrayList<SavedConnection>()
    private var active: String? = null
    override fun list(): List<SavedConnection> = records.toList()
    override fun activeId(): String? = active
    override fun select(id: String?) {
        active = id
    }
    override fun add(payload: PairingPayload): SavedConnection =
        SavedConnection("connection-${records.size}", payload).also { records.add(it) }
    override fun remove(id: String) {
        records.removeAll { it.id == id }
    }
}
