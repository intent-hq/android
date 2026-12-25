package dev.intentapp.android.smoke

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.intent.core.protocol.models.ChatPush
import dev.intent.core.protocol.models.CondensedHeadersPage
import dev.intent.core.protocol.models.CondensedMessagesPage
import dev.intent.core.protocol.models.CondensedPage
import dev.intent.core.protocol.models.ConversationPage
import dev.intent.core.protocol.models.MessageBlockResult
import dev.intent.core.protocol.models.WireJson
import dev.intentapp.android.conversation.CondensedActions
import dev.intentapp.android.conversation.CondensedSession
import dev.intentapp.android.conversation.CondensedTarget
import dev.intentapp.android.conversation.ConversationScreen
import dev.intentapp.android.conversation.ConversationSession
import dev.intentapp.android.conversation.ConversationStore
import dev.intentapp.android.conversation.decodeChatPush
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.captureScreenshot
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drives daemon frames through the store and the real screen. */
@RunWith(AndroidJUnit4::class)
class CondensedHistoryTest {
    @get:Rule val compose = createIntentComposeRule()
    private val source = FakeCondensedChat()
    private val store = ConversationStore(source, "agent")

    @Test
    fun failedGroupRetriesAndItsMessagesOpen() {
        show(snapshot)
        compose.onNodeWithText("The cart is done.").assertIsDisplayed()
        compose.onNodeWithText("Reading files").assertDoesNotExist()
        compose.onNodeWithText("Worked for 1m 5s").performClick()
        compose.onNodeWithText("Reading files").assertIsDisplayed()

        compose.onNodeWithText("3 updates · Cart builder, QA +1").performClick()
        compose.runOnIdle { source.headers.last().completeExceptionally(IOException("offline")) }
        compose.onNodeWithText("Could not load updates. Tap to retry.").performClick()
        compose.runOnIdle {
            source.headers.last().complete(
                WireJson.decodeFromString(CondensedHeadersPage.serializer(), HEADERS)
            )
        }
        compose.onNodeWithText("Ready for review.").performClick()
        compose.runOnIdle {
            assertEquals(CondensedTarget(4, 5), source.messageTargets.last())
            source.messages.last().complete(
                WireJson.decodeFromString(CondensedMessagesPage.serializer(), MESSAGES)
            )
        }
        compose.onNodeWithText("I approved the cart.").assertIsDisplayed()
    }

    @Test
    fun replacedTailDropsStaleLoadsAndSettlesTheLiveReply() {
        show(snapshot)
        compose.onNodeWithText("3 updates · Cart builder, QA +1").performClick()
        push(liveDelta("live", 0, "Deploying"))
        compose.onNodeWithText("Deploying").assertIsDisplayed()

        push(settled)
        compose.runOnIdle {
            source.headers.last().complete(
                WireJson.decodeFromString(CondensedHeadersPage.serializer(), HEADERS)
            )
        }
        compose.onNodeWithText("Ready for review.").assertDoesNotExist()
        compose.onNodeWithText("Deploying").assertDoesNotExist()
        compose.onNodeWithText("Deployed to staging.").assertIsDisplayed()
        compose.onNodeWithText("4 updates · CI").assertIsDisplayed()
        assertEquals(
            listOf("r1", "a1", "a2", "live"),
            store.state.value.messages.map { it.id }
        )
    }

    @Test
    fun olderPagesJoinWithoutRepeatingRows() {
        show(snapshot.replace("\"nextToken\":null", "\"nextToken\":\"older\""))
        compose.runOnIdle {
            source.older.single().complete(
                requireNotNull(
                    CondensedPage.parse(WireJson.parseToJsonElement(olderPage).jsonObject)
                )
            )
        }
        compose.onNodeWithTag("transcript").performScrollToIndex(3)
        compose.onNodeWithText("First question").assertIsDisplayed()
        assertEquals(
            listOf("r0", "r1", "a1", "a2"),
            store.state.value.messages.map { it.id }
        )
    }

    @Test
    fun olderUpdatesLoadAboveNewerOnes() {
        show(snapshot)
        compose.onNodeWithText("3 updates · Cart builder, QA +1").performClick()
        completeHeaders(HEADERS.replace("\"nextToken\":null", "\"nextToken\":\"older\""))
        captureScreenshot("condensed-more-updates")
        compose.onNodeWithText("Show more updates").performClick()
        completeHeaders(
            HEADERS.replace("\"s1\"", "\"s0\"").replace("Ready for review.", "Started the cart.")
        )
        val older = compose.onNodeWithText("Started the cart.").fetchSemanticsNode()
        val newer = compose.onNodeWithText("Ready for review.").fetchSemanticsNode()
        assertTrue(older.positionInRoot.y < newer.positionInRoot.y)
    }

    @Test
    fun earlierActivityDoesNotRepeatMessagesOfTheReply() {
        show(
            snapshot.replace(
                "\"workSummary\"",
                "\"omittedActivity\":{\"startSeq\":2,\"endSeq\":3,\"messageCount\":1}," +
                    "\"workSummary\""
            )
        )
        compose.onNodeWithText("Worked for 1m 5s").performClick()
        compose.onNodeWithText("1 earlier activity step").performClick()
        compose.runOnIdle {
            source.messages.last().complete(
                WireJson.decodeFromString(
                    CondensedMessagesPage.serializer(),
                    """{"messages":[${text("a0", "assistant", "Looked around")},""" +
                        """${text("a2", "assistant", "The cart is done.")}],"nextToken":null}"""
                )
            )
        }
        compose.onNodeWithText("Looked around").assertIsDisplayed()
        compose.onAllNodesWithText("The cart is done.").assertCountEquals(1)
    }

    @Test
    fun fullContentCanLoadAgainAfterTheWindowIsReplaced() {
        val reply = """{"kind":"reply","id":"reply-a","startSeq":1,"endSeq":1,"messages":[""" +
            """{"id":"a","role":"assistant","timestamp":"2026-12-23T10:00:00Z",""" +
            """"contentBlocks":[{"type":"text","id":"a:0","text":"Part","dataTruncated":true}]}]}"""
        show(
            """{"subscriptionId":"s","kind":"snapshot","seq":1,"snapshot":{""" +
                """"timeline":"condensed","items":[$reply],"nextToken":null}}"""
        )
        compose.onNodeWithText("Load full content").performClick()
        compose.onNodeWithText("Load in progress…").assertIsDisplayed()
        push(
            """{"subscriptionId":"s","kind":"timeline_delta","seq":2,"timelineDelta":{""" +
                """"replaceFromSeq":1,"items":[$reply],"nextToken":null}}"""
        )
        compose.onNodeWithText("Load full content").performClick()
        compose.runOnIdle { assertEquals(2, source.hydrations) }
    }

    private fun completeHeaders(page: String) {
        compose.runOnIdle {
            source.headers.last().complete(
                WireJson.decodeFromString(CondensedHeadersPage.serializer(), page)
            )
        }
        compose.waitForIdle()
    }

    private fun show(first: String) {
        compose.setContent {
            val state by store.state.collectAsState()
            IntentTheme {
                Surface(Modifier.fillMaxSize()) {
                    ConversationScreen(
                        state,
                        store::loadOlder,
                        store::hydrate,
                        store::refresh,
                        condensedActions = CondensedActions(store::toggle, store::load)
                    )
                }
            }
        }
        store.start()
        push(first)
    }

    private fun push(frame: String) {
        compose.runOnIdle {
            source.push(decodeChatPush(WireJson.parseToJsonElement(frame).jsonObject))
        }
        compose.waitForIdle()
    }

    private fun text(id: String, role: String, text: String) =
        """{"id":"$id","role":"$role","timestamp":"2026-12-23T10:00:00Z",""" +
            """"contentBlocks":[{"type":"text","id":"$id:0","text":"$text"}]}"""

    private fun request(id: String, seq: Int, text: String) =
        """{"kind":"request","id":"request-$id","startSeq":$seq,"endSeq":$seq,""" +
            """"message":${text(id, "user", text)}}"""

    private fun liveDelta(id: String, block: Int, text: String) = """{"subscriptionId":"s",""" +
        """"kind":"delta","seq":2,"delta":{"added":[{"id":"$id:$block","messageId":"$id",""" +
        """"agentId":"agent","role":"assistant","block":{"type":"text","id":"$id:$block",""" +
        """"text":"$text"}}]}}"""

    private val workingReply =
        """{"kind":"reply","id":"reply-a1","startSeq":2,"endSeq":3,"messages":[""" +
            """{"id":"a1","role":"assistant","timestamp":"2026-12-23T10:00:00Z",""" +
            """"contentBlocks":[{"type":"text","id":"a1:0","text":"Reading files"},""" +
            """{"type":"tool_use","id":"a1:1","name":"read_file"}]},""" +
            """${text("a2", "assistant", "The cart is done.")}],""" +
            """"workSummary":{"durationMs":65000,"toolCount":1}}"""

    private val updates =
        """{"kind":"updates","id":"updates-u1","startSeq":4,"endSeq":9,""" +
            """"visibleUpdateCount":3,"recentSenders":[""" +
            """{"kind":"agent","label":"Cart builder"},{"kind":"agent","label":"QA"}],""" +
            """"otherSenderCount":1}"""

    private val snapshot =
        """{"subscriptionId":"s",""" +
            """"kind":"snapshot","seq":1,"snapshot":{"timeline":"condensed","items":[""" +
            """${request("r1", 1, "Redesign the cart")},$workingReply,$updates,""" +
            """{"kind":"future-kind","id":"x","startSeq":10,"endSeq":10}],""" +
            """"hasOlder":false,"nextToken":null}}"""

    private val settled =
        """{"subscriptionId":"s",""" +
            """"kind":"timeline_delta","seq":3,"timelineDelta":{"replaceFromSeq":4,"items":[""" +
            """{"kind":"updates","id":"updates-u1","startSeq":4,"endSeq":10,""" +
            """"visibleUpdateCount":4,"recentSenders":[{"kind":"pr","label":"CI"}]},""" +
            """{"kind":"reply","id":"reply-live","startSeq":11,"endSeq":11,"messages":[""" +
            """${text("live", "assistant", "Deployed to staging.")}]}],"nextToken":"unused"}}"""

    private val olderPage =
        """{"items":[${request("r0", 0, "First question")},""" +
            """${request("r1", 1, "Redesign the cart")}],"nextToken":null}"""

    private companion object {
        const val HEADERS =
            """{"sections":[{"id":"s1","inputMessageId":"u1","startSeq":4,"endSeq":5,""" +
                """"sender":{"kind":"agent","label":"Cart builder"},""" +
                """"preview":"Ready for review."}],"nextToken":null}"""
        const val MESSAGES =
            """{"messages":[{"id":"u2","role":"assistant","timestamp":"now",""" +
                """"contentBlocks":[{"type":"text","id":"u2:0",""" +
                """"text":"I approved the cart."}]}],""" +
                """"nextToken":null}"""
    }
}

private class FakeCondensedChat :
    ConversationSession,
    CondensedSession {
    val headers = mutableListOf<CompletableFuture<CondensedHeadersPage>>()
    val messages = mutableListOf<CompletableFuture<CondensedMessagesPage>>()
    val messageTargets = mutableListOf<CondensedTarget>()
    val older = mutableListOf<CompletableFuture<CondensedPage>>()
    var hydrations = 0
    lateinit var push: (ChatPush) -> Unit

    override val condensed = this
    override val supported = true
    override var enabled = true

    override fun subscribe(
        onPush: (ChatPush) -> Unit,
        onSubscribed: () -> Unit,
        onError: (Throwable) -> Unit
    ): Closeable {
        push = onPush
        onSubscribed()
        return Closeable {}
    }

    override fun older(token: String) = CompletableFuture<CondensedPage>().also(older::add)

    override fun headers(target: CondensedTarget, token: String?) =
        CompletableFuture<CondensedHeadersPage>().also(headers::add)

    override fun messages(target: CondensedTarget, token: String?) =
        CompletableFuture<CondensedMessagesPage>().also {
            messageTargets += target
            messages += it
        }

    override fun history(token: String) = CompletableFuture<ConversationPage>()
    override fun hydrate(
        messageId: String,
        blockId: String
    ): CompletableFuture<MessageBlockResult> {
        hydrations++
        return CompletableFuture()
    }
}
