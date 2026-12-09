package dev.intentapp.android.smoke

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.JsonRpcMessage
import dev.intent.core.protocol.WssTransport
import dev.intent.core.protocol.models.WireJson
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SessionState
import dev.intent.core.protocol.session.SessionTransport
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.terminals.WorkspaceTerminals
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TerminalLifecycleTest {
    @get:Rule val compose = createIntentComposeRule()

    @Test fun createOpenCancelAndConfirmDelete() {
        withTerminal { server ->
            waitText("No terminal sessions")
            screenshot("terminal-empty")
            compose.onNodeWithText("New terminal").performClick()
            waitText("esc")
            screenshot("terminal-created")
            compose.onNodeWithContentDescription("Arrow keys").performClick()
            compose.onNodeWithTag("terminal-arrow-keys").assertIsDisplayed()
            screenshot("terminal-expanded-keys")
            compose.onNodeWithContentDescription("Arrow keys").performClick()
            compose.onNodeWithTag("terminal-arrow-keys").assertDoesNotExist()
            val create = server.actions.single()
            assertEquals("terminal.create", create.method)
            assertEquals(
                WireJson.parseToJsonElement("""{"workspaceId":"ws","cols":80,"rows":24}"""),
                create.params
            )
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("terminal-rename-new").performClick()
            compose.onNodeWithTag("terminal-name").performTextReplacement("Build logs")
            screenshot("terminal-rename")
            compose.onNodeWithText("Rename").performClick()
            compose.onNodeWithText("Build logs", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("terminal-open-new").performClick()
            compose.onNodeWithText("Build logs").assertIsDisplayed()
            waitText("esc")
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("terminal-delete-new").performClick()
            compose.onNodeWithText("Delete terminal?").assertIsDisplayed()
            compose.onNodeWithText(
                "This stops the shell and any commands running in it."
            ).assertIsDisplayed()
            screenshot("terminal-delete-confirmation")
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(1, server.actions.size)
            compose.onNodeWithTag("terminal-open-new").assertIsDisplayed()
            compose.onNodeWithTag("terminal-delete-new").performClick()
            compose.onNodeWithText("Delete terminal").performClick()
            waitText("No terminal sessions")
            assertEquals("terminal.kill", server.actions.last().method)
            assertEquals(
                WireJson.parseToJsonElement("""{"workspaceId":"ws","terminalId":"new"}"""),
                server.actions.last().params
            )
        }
    }

    @Test fun failuresStayVisibleAndAllowExplicitRetry() {
        withTerminal(failFirst = true) { server ->
            waitText("No terminal sessions")
            compose.onNodeWithText("New terminal").performClick()
            waitText("Cannot create the terminal. Refresh before trying again.")
            screenshot("terminal-create-error")
            compose.onNodeWithText("New terminal").performClick()
            waitText("esc")
            compose.onNodeWithContentDescription("Back").performClick()
            server.failKill = true
            compose.onNodeWithTag("terminal-delete-new").performClick()
            compose.onNodeWithText("Delete terminal").performClick()
            waitText("Cannot delete the terminal. Refresh before trying again.")
            compose.onNodeWithTag("terminal-open-new").assertIsDisplayed()
            screenshot("terminal-delete-error")
            compose.onNodeWithTag("terminal-delete-new").performClick()
            compose.onNodeWithText("Delete terminal").performClick()
            waitText("No terminal sessions")
            assertEquals(4, server.actions.size)
        }
    }

    @Test fun resourceRequestCreatesAndOpensOnce() {
        withTerminal(createOnOpen = true) { server ->
            waitText("esc")
            assertEquals(1, server.actions.size)
            compose.onNodeWithContentDescription("More actions").performClick()
            compose.onNodeWithText("Refresh").performClick()
            waitText("esc")
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("terminal-open-new").assertIsDisplayed()
            compose.waitForIdle()
            assertEquals(1, server.actions.size)
        }
    }

    @Test fun terminalPageInLightTheme() = terminalPage(dark = false)

    @Test fun terminalPageInDarkTheme() = terminalPage(dark = true)

    private fun terminalPage(dark: Boolean) {
        withTerminal(createOnOpen = true, darkTheme = dark) { server ->
            waitText("esc")
            compose.waitUntil(10_000) { server.buffers.get() > 0 }
            screenshot("terminal-page", dark)
            compose.onNodeWithContentDescription("Control").performClick()
            compose.onNodeWithContentDescription("Arrow keys").performClick()
            screenshot("terminal-page-keys", dark)
        }
    }

    private fun withTerminal(
        failFirst: Boolean = false,
        createOnOpen: Boolean = false,
        darkTheme: Boolean = true,
        test: (TerminalLifecycleServer) -> Unit
    ) {
        val server = TerminalLifecycleServer(failFirst)
        val ready = AtomicBoolean()
        RpcSession(
            server::transport,
            JsonObject(emptyMap()),
            onState = { ready.set(it == SessionState.READY) }
        ).use { session ->
            session.connect()
            compose.waitUntil(10_000) { ready.get() }
            compose.setContent {
                IntentTheme(darkTheme = darkTheme) {
                    Surface(Modifier.fillMaxSize()) {
                        WorkspaceTerminals(session, "ws", {}, createOnOpen)
                    }
                }
            }
            test(server)
        }
    }

    private fun waitText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun screenshot(name: String, dark: Boolean = true) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File) ?: File(instrumentation.targetContext.cacheDir, "screenshots")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(directory, "$name-${if (dark) "dark" else "light"}.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }
}

private class TerminalLifecycleServer(private var failCreate: Boolean) {
    val actions = CopyOnWriteArrayList<JsonRpcMessage.Request>()

    @Volatile var failKill = false
    val buffers = java.util.concurrent.atomic.AtomicInteger()
    private var exists = false
    fun transport(listener: WssTransport.Listener): SessionTransport = object : SessionTransport {
        override fun connect() = listener.onOpen()
        override fun close() = Unit
        override fun send(message: JsonRpcMessage): Boolean {
            val request = message as? JsonRpcMessage.Request ?: return true
            val response = when (request.method) {
                "client.hello" -> "{}"
                "events.subscribe" -> """{"subscriptionId":${request.id}}"""
                "terminal.list" -> if (exists) {
                    """{"terminals":[{"id":"new","name":"Terminal"}],"daemonBootId":"boot"}"""
                } else {
                    """{"terminals":[],"daemonBootId":"boot"}"""
                }
                "terminal.create" -> {
                    actions.add(request)
                    if (failCreate) {
                        failCreate = false
                        """{"terminalId":""}"""
                    } else {
                        exists = true
                        """{"terminalId":"new"}"""
                    }
                }
                "terminal.kill" -> {
                    actions.add(request)
                    if (failKill) {
                        failKill = false
                        """{"ok":false}"""
                    } else {
                        exists = false
                        """{"ok":true}"""
                    }
                }
                "terminal.getBuffer" -> {
                    buffers.incrementAndGet()
                    val data = java.util.Base64.getEncoder().encodeToString(SAMPLE_OUTPUT)
                    """{"terminalId":"new","data":"$data","daemonBootId":"boot",""" +
                        """"startOffset":"0","endOffset":"${SAMPLE_OUTPUT.size}"}"""
                }
                "terminal.resize", "terminal.write" -> """{"ok":true}"""
                else -> "{}"
            }
            listener.onMessage(
                JsonRpcMessage.Success(request.id, WireJson.parseToJsonElement(response))
            )
            return true
        }
    }
}

private const val PROMPT = "\u001b[32msam@intent\u001b[0m:\u001b[34m~/android\u001b[0m$ "
private const val SOURCE = "app/src/main/java/dev/intentapp/android/terminals"

private val SAMPLE_OUTPUT = (
    "${PROMPT}git status --short\r\n" +
        " \u001b[31mM\u001b[0m $SOURCE/TerminalCanvas.kt\r\n" +
        "\u001b[32mA\u001b[0m  $SOURCE/TerminalAppearance.kt\r\n" +
        "${PROMPT}ls\r\n" +
        "\u001b[1;34mapp\u001b[0m  \u001b[1;34mcore\u001b[0m  \u001b[1;34mgradle\u001b[0m  " +
        "README.md  \u001b[1;32mgradlew\u001b[0m\r\n" +
        PROMPT
    ).toByteArray()
