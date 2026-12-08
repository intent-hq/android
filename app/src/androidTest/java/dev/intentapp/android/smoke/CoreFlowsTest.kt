package dev.intentapp.android.smoke

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.models.Comment
import dev.intent.core.protocol.models.CommentThreadSummary
import dev.intent.core.protocol.models.Note
import dev.intent.core.protocol.models.NoteTaskRow
import dev.intent.core.protocol.models.Workspace
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SessionState
import dev.intentapp.android.comments.CommentScreen
import dev.intentapp.android.comments.CommentState
import dev.intentapp.android.connection.ConnectionController
import dev.intentapp.android.connection.ConnectionRoot
import dev.intentapp.android.connection.createConnectionSession
import dev.intentapp.android.conversation.ConversationComposer
import dev.intentapp.android.conversation.ConversationScreen
import dev.intentapp.android.conversation.ConversationSendStore
import dev.intentapp.android.conversation.ConversationState
import dev.intentapp.android.conversation.RpcConversationCommands
import dev.intentapp.android.conversation.SendStatus
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.notes.NoteReaderScreen
import dev.intentapp.android.notes.NoteReaderState
import dev.intentapp.android.testing.createIntentComposeRule
import dev.intentapp.android.workspaces.WorkspaceListScreen
import dev.intentapp.android.workspaces.WorkspaceListState
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoreFlowsTest {
    @get:Rule val compose = createIntentComposeRule()
    private val dark = mutableStateOf(false)

    @Test
    fun manualPairingConnectsToWorkspaceList() {
        val repository = MemoryConnections()
        lateinit var server: SmokeServer
        lateinit var connectionState: (SessionState) -> Unit
        ConnectionController(
            repository,
            { saved, callback ->
                connectionState = callback
                createConnectionSession(saved, callback, transport = { listener ->
                    SmokeServer(listener).also { server = it }
                })
            },
            probe = { _, _ -> "AB".repeat(32) }
        ).use { controller ->
            content { ConnectionRoot(controller, {}) }
            compose.onNodeWithText("Scan QR Code").assertIsDisplayed()
            screenshots("pairing-landing")
            compose.onNodeWithText("Manual Connection").performClick()
            compose.onNodeWithText("Connect").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Host / Tailcat Address")
                .performTextInput("desktop.test")
            compose.onNodeWithContentDescription("Port").performTextReplacement("443")
            compose.onNodeWithContentDescription("API Token")
                .performScrollTo().performTextInput("smoke-token")
            compose.onNodeWithContentDescription("Show API token").performClick()
            compose.onNodeWithContentDescription("Hide API token")
                .assertIsDisplayed().performClick()
            screenshots("pairing")
            compose.onNodeWithText("Connect").performScrollTo().performClick()
            compose.waitUntil(TIMEOUT) { controller.state.value.pending != null }
            compose.onNodeWithText("Verify Server Identity").assertIsDisplayed()
            screenshots("pairing-trust")
            assertTrue(repository.list().isEmpty())
            compose.onNodeWithText("Trust & Connect").performClick()
            compose.waitUntil(TIMEOUT) { controller.state.value.session != null }
            compose.waitUntil(TIMEOUT) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("Android smoke workspace"))
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            compose.onNodeWithText("Android smoke workspace").assertIsDisplayed()
            assertEquals("smoke-token", repository.list().single().payload.token)
            assertEquals(
                listOf("client.hello", "principal.me"),
                server.requests.take(2).map {
                    it.method
                }
            )
            screenshots("paired-workspaces")
            val admitted = controller.state.value.session
            connectionState(SessionState.DISCONNECTED)
            compose.waitUntil(TIMEOUT) {
                controller.state.value.status ==
                    "Connection lost. Retrying."
            }
            compose.onNodeWithText("Reconnecting…").assertIsDisplayed()
            compose.onNodeWithText("Android smoke workspace").assertIsDisplayed()
            screenshots("connection-reconnecting")
            compose.onNodeWithText("Reconnecting…").performClick()
            compose.onNodeWithText("· Read-only", substring = true).assertIsDisplayed()
            screenshots("connection-reconnecting-details")
            compose.onNodeWithText("Back to Home").performClick()
            compose.onNodeWithText("desktop.test:443").performClick()
            compose.onNodeWithText("Android smoke workspace").assertIsDisplayed()
            assertEquals(admitted, controller.state.value.session)
            connectionState(SessionState.READY)
            compose.waitUntil(TIMEOUT) { controller.state.value.status == "Connected" }
            compose.onNodeWithText("Reconnecting…").assertDoesNotExist()
        }
    }

    @Test
    fun pairingLinkConnectsToWorkspaceList() {
        val repository = MemoryConnections()
        val probed = AtomicBoolean()
        ConnectionController(
            repository,
            { saved, callback ->
                createConnectionSession(saved, callback, transport = { listener ->
                    SmokeServer(listener)
                })
            },
            probe = { _, _ -> "AB".repeat(32).also { probed.set(true) } }
        ).use { controller ->
            content { ConnectionRoot(controller, {}) }
            compose.onNodeWithText("Pairing Link").performClick()
            compose.onNodeWithText("Connect").assertIsNotEnabled()
            compose.onNodeWithContentDescription(
                "Pairing link"
            ).performTextInput("https://example.com")
            compose.onNodeWithText("Connect").performScrollTo().performClick()
            compose.onNodeWithTag("manual.error").assertIsDisplayed()
            assertEquals(null, controller.state.value.pending)
            compose.onNodeWithContentDescription("Pairing link").performTextReplacement(
                "intent://pair?host=desktop.test&port=443&token=link-token"
            )
            screenshots("pairing-link")
            compose.onNodeWithText("Connect").performScrollTo().performClick()
            compose.waitUntil(TIMEOUT) { controller.state.value.pending != null }
            compose.onNodeWithText("Fetch certificate").performClick()
            compose.waitUntil(TIMEOUT) { controller.state.value.pending?.certFingerprint != null }
            assertTrue(probed.get())
            assertTrue(repository.list().isEmpty())
            compose.onNodeWithText("Trust & Connect").performClick()
            compose.waitUntil(TIMEOUT) {
                compose.onAllNodes(androidx.compose.ui.test.hasText("Android smoke workspace"))
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            val saved = repository.list().single().payload
            assertEquals(listOf("desktop.test"), saved.hosts)
            assertEquals("link-token", saved.token)
        }
    }

    @Test
    fun workspaceListSelectsWorkspace() {
        var selected: String? = null
        content {
            WorkspaceListScreen(
                WorkspaceListState(
                    listOf(Workspace("workspace", "Android smoke workspace")),
                    false
                ),
                {},
                { selected = it }
            )
        }
        compose.onNodeWithText("Android smoke workspace").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("workspace", selected) }
        screenshots("workspaces")
    }

    @Test
    fun noteReaderDisplaysBodyAndUpdatesTask() {
        val row = mutableStateOf(NoteTaskRow(3, "Check the emulator", "todo"))
        content {
            NoteReaderScreen(
                NoteReaderState(
                    Note(
                        "spec",
                        "Smoke plan",
                        content = "Read the project plan.\n\n- [ ] Check the emulator"
                    ),
                    listOf(row.value),
                    loading = false
                ),
                {},
                onTaskStatus = { task, status -> row.value = task.copy(status = status) }
            )
        }
        compose.onNodeWithText("Smoke plan").assertIsDisplayed()
        compose.onNodeWithText("Read the project plan.").assertIsDisplayed()
        compose.onNodeWithText("Check the emulator").assertIsDisplayed()
        compose.onNode(isToggleable()).performClick().assertIsOn()
        compose.runOnIdle { assertEquals("done", row.value.status) }
        screenshots("note-tasks")
    }

    @Test
    fun commentThreadOpensAndAcceptsReply() {
        val selected = mutableStateOf<String?>(null)
        val state = mutableStateOf(CommentState(threads = listOf(thread()), loading = false))
        var reply: String? = null
        content {
            CommentScreen(
                state.value,
                selected.value,
                { selected.value = it },
                {},
                { id, text -> state.value = state.value.copy(drafts = mapOf(id to text)) },
                { id -> reply = state.value.drafts[id] }
            )
        }
        compose.onNodeWithText("Check the emulator").performClick()
        compose.onNodeWithText("Please check both themes.").assertIsDisplayed()
        compose.onNodeWithText("Send reply").assertIsNotEnabled()
        compose.onNodeWithText(
            "Reply"
        ).performScrollTo().performTextInput("Both themes look correct.")
        compose.onNodeWithText("Send reply").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("Both themes look correct.", reply) }
        screenshots("comments")
    }

    @Test
    fun conversationSendsMessageThroughSession() {
        lateinit var server: SmokeServer
        val ready = AtomicBoolean()
        val session =
            RpcSession(
                { listener ->
                    SmokeServer(listener).also { server = it }
                },
                JsonObject(emptyMap()),
                onState = { ready.set(it == SessionState.READY) }
            )
        session.use {
            session.connect()
            compose.waitUntil(TIMEOUT) { ready.get() }
            ConversationSendStore(
                RpcConversationCommands(session, "workspace", "agent"),
                "agent"
            ).use { sends ->
                content {
                    val state by sends.state.collectAsState()
                    ConversationScreen(ConversationState(isLoading = false), {}, { _, _ -> }, {}) {
                        ConversationComposer(state, { sends.send(it) }, {}, { _, _ -> false })
                    }
                }
                compose.onNodeWithContentDescription("Send").assertDoesNotExist()
                compose.onNodeWithContentDescription(
                    "Message"
                ).performTextInput("Check the Android build.")
                compose.onNodeWithContentDescription("Send").performClick()
                compose.waitUntil(TIMEOUT) {
                    sends.state.value.attempts.singleOrNull()?.status ==
                        SendStatus.ACCEPTED
                }
                val request = server.requests.single { it.method == "agent.sendMessage" }
                assertEquals(
                    JsonPrimitive("Check the Android build."),
                    (request.params as JsonObject)["content"]
                )
                compose.onNodeWithContentDescription("Message")
                    .assertTextEquals("Message", "")
                    .assertIsNotFocused()
                compose.onNodeWithText("Sent · Waiting for the transcript").assertIsDisplayed()
                screenshots("conversation")
            }
        }
    }

    private fun content(body: @Composable () -> Unit) {
        compose.setContent {
            IntentTheme(dark.value) { Surface(Modifier.fillMaxSize()) { body() } }
        }
    }

    private fun screenshots(name: String) {
        listOf(false, true).forEach { night ->
            compose.runOnIdle { dark.value = night }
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
    }

    private fun thread() = CommentThreadSummary(
        "thread", "spec", "open", "2026-10-24", "2026-10-24", "Sam", "user", "2026-10-24", 1,
        targetedText = "Check the emulator",
        comments = listOf(
            Comment(
                "comment", "thread", "comment", "Please check both themes.",
                "Sam", "user", "open", "2026-10-24", "2026-10-24"
            )
        )
    )

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
