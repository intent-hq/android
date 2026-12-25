package dev.intentapp.android.smoke

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.JsonRpcMessage
import dev.intent.core.protocol.WssTransport
import dev.intent.core.protocol.models.WireJson
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SessionState
import dev.intent.core.protocol.session.SessionTransport
import dev.intentapp.android.cache.RoomOfflineCache
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.navigation.IntentNavigation
import dev.intentapp.android.navigation.WorkspaceContent
import dev.intentapp.android.testing.createIntentComposeRule
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Follows links from a chat while the host is slow to say whether their target exists. */
@RunWith(AndroidJUnit4::class)
class AppLinksTest {
    @get:Rule val compose = createIntentComposeRule()
    private val server = SlowLookupServer()

    @Test
    fun timedOutAgentLookupStillOpensTheChat() = connected(timeoutMillis = 2_000) {
        openChat()
        tapLink("Other agent")
        compose.waitUntil(TIMEOUT) { server.lookups.isNotEmpty() }
        compose.waitUntil(TIMEOUT) { server.openedChat("agent-2") }
    }

    @Test
    fun lateAgentLookupLeavesTheNewPageAlone() = connected {
        openChat()
        tapLink("Other agent")
        compose.waitUntil(TIMEOUT) { server.lookups.isNotEmpty() }
        back()
        compose.onNodeWithText("Agents").assertIsSelected()
        server.answerLookups()
        compose.waitForIdle()
        compose.onNodeWithText("Agents").assertIsSelected()
        assertFalse(server.openedChat("agent-2"))
    }

    @Test
    fun linkedNoteOpensOnlyOnce() = connected {
        openChat()
        tapLink("Linked note")
        waitForVisibleText("Note body")
        back()
        waitForVisibleText("Linked note")
        back()
        compose.onNodeWithText("Agents").assertIsSelected()
        back()
        waitForVisibleText("Android smoke workspace")
        compose.onNodeWithText("Android smoke workspace").performClick()
        waitForVisibleText("Agent 1")
        compose.onNodeWithText("Note body").assertDoesNotExist()
    }

    private fun openChat() {
        waitForVisibleText("Android smoke workspace")
        compose.onNodeWithText("Android smoke workspace").performClick()
        waitForVisibleText("Agent 1")
        compose.onNodeWithText("Agent 1").performClick()
        waitForVisibleText("Other agent")
    }

    private fun tapLink(text: String) =
        compose.onNodeWithText(text).performTouchInput { click(Offset(20f, center.y)) }

    private fun back() = compose.onNodeWithContentDescription("Back").performClick()

    private fun waitForVisibleText(text: String) = compose.waitUntil(TIMEOUT) {
        runCatching { compose.onNodeWithText(text).assertIsDisplayed() }.isSuccess
    }

    private fun connected(timeoutMillis: Long = 30_000, test: () -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("workspace-sections", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val ready = AtomicBoolean()
        RpcSession(
            server::transport,
            JsonObject(emptyMap()),
            requestTimeoutMillis = timeoutMillis,
            onState = { ready.set(it == SessionState.READY) }
        ).use { session ->
            session.connect()
            compose.waitUntil(TIMEOUT) { ready.get() }
            RoomOfflineCache.open(context, "app-links-${System.nanoTime()}").use { cache ->
                val visible = mutableStateOf(true)
                compose.setContent {
                    if (visible.value) {
                        IntentTheme {
                            IntentNavigation(session) { id, onBack ->
                                WorkspaceContent(session, id, cache, onBack)
                            }
                        }
                    }
                }
                try {
                    test()
                } finally {
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                }
            }
        }
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}

/** Holds every lookup of `agent-2` until the test answers it. */
private class SlowLookupServer {
    val lookups = CopyOnWriteArrayList<JsonRpcMessage.Request>()
    private val chats = CopyOnWriteArrayList<String?>()
    private lateinit var listener: WssTransport.Listener

    fun openedChat(agentId: String) = agentId in chats

    fun answerLookups() = lookups.forEach {
        listener.onMessage(
            JsonRpcMessage.Success(
                it.id,
                WireJson.parseToJsonElement("""{"agent":{"id":"agent-2","name":"Agent 2"}}""")
            )
        )
    }

    fun transport(target: WssTransport.Listener): SessionTransport {
        listener = target
        val smoke = SmokeServer(target, responses)
        return object : SessionTransport by smoke {
            override fun send(message: JsonRpcMessage): Boolean {
                val request = message as JsonRpcMessage.Request
                val agentId =
                    request.params?.jsonObject?.get("agentId")?.jsonPrimitive?.content
                if (request.method == "chat.subscribe") chats += agentId
                if (request.method == "agent.get" && agentId == "agent-2") {
                    lookups += request
                    return true
                }
                return smoke.send(message)
            }
        }
    }

    private companion object {
        const val MESSAGES =
            """"agentId":"agent-1","messages":[{"id":"m1","role":"assistant","contentBlocks":[""" +
                """{"type":"text","text":"[Other agent](intent://local/agent/agent-2)\n\n""" +
                """[Linked note](intent://local/workspace/note/note-1)"}]}]"""
        val responses = mapOf(
            "agent.list" to """{"agents":[{"id":"agent-1","name":"Agent 1"},
                {"id":"agent-2","name":"Agent 2"}]}""",
            "agent.get" to """{"agent":{"id":"agent-1","name":"Agent 1"}}""",
            "agent.getQueue" to """{"success":true,"queue":[]}""",
            "agent.getConversation" to "{$MESSAGES}",
            "chat.subscribe" to """{"subscriptionId":"chat"}""",
            "chat.snapshot" to """{"subscriptionId":"chat","kind":"snapshot","seq":0,
                "snapshot":{$MESSAGES}}""",
            "chat.unsubscribe" to "{}",
            "note.list" to """{"notes":[{"id":"note-1","title":"Plan 1"}]}""",
            "note.get" to """{"note":{"id":"note-1","title":"Plan 1","content":"Note body"}}""",
            "note.listTasks" to "[]",
            "comment.list" to """{"threads":[],"totalThreads":0,"totalComments":0}""",
            "comment.subscribe" to """{"subscriptionId":"comments"}""",
            "comment.unsubscribe" to "{}"
        )
    }
}
