package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.Agent
import dev.intent.core.protocol.models.ChatEntity
import dev.intent.core.protocol.models.ChatPush
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intent.core.protocol.models.ConversationPage
import dev.intent.core.protocol.models.EntityDelta
import dev.intent.core.protocol.models.WireJson
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationActivityTest {
    private val session = FakeConversationSession()
    private val store = ConversationStore(session, "agent").apply { start() }

    @Test fun headlessSnapshotShowsActivityBeforeAnyAssistantBlock() {
        snapshot(ConversationPage("agent", emptyList(), turnInFlight = true))
        assertTrue(store.state.value.isStreaming)
        snapshot(ConversationPage("agent", emptyList(), isResponding = true))
        assertTrue(store.state.value.isStreaming)
        snapshot(
            ConversationPage(
                "agent",
                listOf(ConversationMessage("m", "assistant", isStreaming = true))
            )
        )
        assertTrue(store.state.value.isStreaming)
        snapshot(ConversationPage("agent", emptyList()))
        assertFalse(store.state.value.isStreaming)
    }

    @Test fun liveAssistantStartsAndEndsButUserEchoCannotEndOrStartTurn() {
        snapshot(ConversationPage("agent", emptyList()))
        delta("user", true)
        assertFalse(store.state.value.isStreaming)
        delta("assistant", false)
        assertTrue(store.state.value.isStreaming)
        delta("user", true)
        assertTrue(store.state.value.isStreaming)
        delta("assistant", true)
        assertFalse(store.state.value.isStreaming)
        delta("assistant", false, "other")
        assertFalse(store.state.value.isStreaming)
    }

    @Test fun steerSplitDeltaKeepsTurnStreaming() {
        snapshot(ConversationPage("agent", emptyList(), turnInFlight = true))
        assertTrue(store.state.value.isStreaming)
        session.push(
            ChatPush(
                "s",
                "delta",
                1,
                delta = EntityDelta(
                    added = listOf(
                        ChatEntity(
                            "agent",
                            "u-steer",
                            "user",
                            ContentBlock("text", "u-steer:0", "Change direction"),
                            streamingComplete = true,
                            metadata = buildJsonObject { put("delivery", "steer") }
                        )
                    ),
                    updated = listOf(
                        ChatEntity(
                            "agent",
                            "a1",
                            "assistant",
                            ContentBlock("text", "a1:0", "Working"),
                            streamingComplete = true
                        )
                    )
                )
            )
        )
        assertTrue(store.state.value.isStreaming)
    }

    @Test fun supportsAgentSteerRequiresExactIntegerOne() {
        fun caps(raw: String) = WireJson.parseToJsonElement(raw).jsonObject.supportsAgentSteer()
        assertTrue(caps("""{"agentSteer":1}"""))
        assertFalse(caps("""{}"""))
        assertFalse(caps("""{"agentSteer":0}"""))
        assertFalse(caps("""{"agentSteer":2}"""))
        assertFalse(caps("""{"agentSteer":true}"""))
        assertFalse(caps("""{"agentSteer":"1"}"""))
    }

    @Test fun firehoseIsFallbackUntilSnapshotButStatusBoundariesRemainAuthoritative() {
        session.activity(ConversationActivity.STREAM_START)
        assertTrue(store.state.value.isStreaming)
        session.activity(ConversationActivity.STREAM_END)
        assertFalse(store.state.value.isStreaming)
        snapshot(ConversationPage("agent", emptyList(), turnInFlight = true))
        session.activity(ConversationActivity.STREAM_END)
        assertTrue(store.state.value.isStreaming)
        session.activity(ConversationActivity.IDLE)
        assertFalse(store.state.value.isStreaming)
        session.activity(ConversationActivity.RUNNING)
        assertTrue(store.state.value.isStreaming)
        store.close()
        session.activity(ConversationActivity.IDLE)
        assertTrue(store.state.value.isStreaming)
    }

    @Test fun statusNamesAndScopeAreDecodedWithoutUsingQueueAsActivity() {
        listOf("responding", "streaming", "processing").forEach {
            assertTrue(
                event("agent:status-changed", "\"newStatus\":\"$it\"") ==
                    ConversationActivity.RUNNING
            )
            assertTrue(Agent("agent", "Agent", status = it).conversationRunning())
        }
        listOf("idle", "completed", "failed", "error").forEach {
            assertTrue(
                event("agent:status-changed", "\"status\":\"$it\"") == ConversationActivity.IDLE
            )
        }
        assertTrue(event("agent:idle") == ConversationActivity.IDLE)
        assertTrue(event("agent:stream:start") == ConversationActivity.STREAM_START)
        assertTrue(event("agent:stream:activity") == ConversationActivity.STREAM_START)
        assertTrue(event("agent:stream:end") == ConversationActivity.STREAM_END)
        assertNull(event("agent:queue:updated"))
        assertNull(event("agent:status-changed", "\"status\":\"processing\"", agent = "other"))
        assertNull(event("agent:idle", workspace = "other"))
        assertFalse(Agent("agent", "Agent", isActive = true).conversationRunning())
        assertFalse(
            Agent("agent", "Agent", waitingForAgentIds = listOf("child")).conversationRunning()
        )
        assertTrue(Agent("agent", "Agent", turnInFlight = true).conversationRunning())
    }

    private fun event(
        type: String,
        extra: String = "\"unused\":true",
        agent: String = "agent",
        workspace: String = "ws"
    ) = conversationActivity(
        WireJson.parseToJsonElement(
            """{"event":{"type":"$type","data":{"agentId":"$agent","workspaceId":"$workspace",$extra}}}"""
        ).jsonObject,
        "ws",
        "agent"
    )

    private fun snapshot(page: ConversationPage) =
        session.push(ChatPush("s", "snapshot", 0, snapshot = page))
    private fun delta(role: String, complete: Boolean, agent: String = "agent") = session.push(
        ChatPush(
            "s",
            "delta",
            1,
            delta = EntityDelta(
                updated = listOf(
                    ChatEntity(
                        agent,
                        "m-$role",
                        role,
                        ContentBlock("text", "b-$role", "Text"),
                        streamingComplete = complete
                    )
                )
            )
        )
    )
}
