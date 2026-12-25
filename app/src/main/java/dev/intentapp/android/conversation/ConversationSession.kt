package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.ChatPush
import dev.intent.core.protocol.models.CondensedHeadersPage
import dev.intent.core.protocol.models.CondensedMessagesPage
import dev.intent.core.protocol.models.CondensedPage
import dev.intent.core.protocol.models.ConversationPage
import dev.intent.core.protocol.models.MessageBlockResult
import dev.intent.core.protocol.models.WireJson
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SubscriptionSpec
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Reads of grouped history, for daemons that advertise it. */
interface CondensedSession {
    val supported: Boolean

    /** Applies to the next subscription. */
    var enabled: Boolean
    fun older(token: String): CompletableFuture<CondensedPage>
    fun headers(target: CondensedTarget, token: String?): CompletableFuture<CondensedHeadersPage>
    fun messages(target: CondensedTarget, token: String?): CompletableFuture<CondensedMessagesPage>
}

interface ConversationSession {
    val condensed: CondensedSession? get() = null
    fun subscribeActivity(onActivity: (ConversationActivity) -> Unit): Closeable = Closeable {}
    fun history(token: String): CompletableFuture<ConversationPage>
    fun hydrate(messageId: String, blockId: String): CompletableFuture<MessageBlockResult>
    fun subscribe(
        onPush: (ChatPush) -> Unit,
        onSubscribed: () -> Unit,
        onError: (Throwable) -> Unit
    ): Closeable
}

class RpcConversationSession(
    private val session: RpcSession,
    private val workspaceId: String,
    private val agentId: String
) : ConversationSession {
    private fun params(extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("workspaceId", workspaceId)
        put("agentId", agentId)
        extra()
    }

    override val condensed: CondensedSession = RpcCondensedSession(session, ::params)

    override fun subscribeActivity(onActivity: (ConversationActivity) -> Unit): Closeable =
        subscribeConversationActivity(session, workspaceId, agentId, onActivity)

    override fun history(token: String): CompletableFuture<ConversationPage> = session.request(
        "agent.getConversation",
        params {
            put("nextToken", token)
            put("limit", PAGE_SIZE)
            put("projection", "slim")
        },
        ConversationPage.serializer()
    )

    override fun hydrate(
        messageId: String,
        blockId: String
    ): CompletableFuture<MessageBlockResult> = session.request(
        "agent.getMessageBlock",
        params {
            put("messageId", messageId)
            put("blockId", blockId)
        },
        MessageBlockResult.serializer()
    )

    override fun subscribe(
        onPush: (ChatPush) -> Unit,
        onSubscribed: () -> Unit,
        onError: (Throwable) -> Unit
    ): Closeable = session.subscribe(
        SubscriptionSpec(
            "chat.subscribe",
            params {
                put("limit", PAGE_SIZE)
                put("projection", "slim")
                if (condensed.enabled && condensed.supported) {
                    put("timeline", "condensed")
                } else {
                    put("historyDelivery", "snapshot")
                }
            }
        ),
        onMessage = { payload ->
            runCatching { decodeChatPush(payload) }
                .onSuccess(onPush).onFailure(onError)
        },
        onSubscribed = { onSubscribed() },
        onError = onError
    )
}

private class RpcCondensedSession(
    private val session: RpcSession,
    private val params: (JsonObjectBuilder.() -> Unit) -> JsonObject
) : CondensedSession {
    override var enabled = true

    override val supported: Boolean
        get() = session.serverCapabilities["condensedTimeline"] == JsonPrimitive(1)

    override fun older(token: String): CompletableFuture<CondensedPage> = session.request(
        "agent.getCondensedTimeline",
        params {
            put("limit", PAGE_SIZE)
            put("nextToken", token)
        }
    ).thenApply { result ->
        requireNotNull((result as? JsonObject)?.let(CondensedPage::parse)) {
            "Invalid history page"
        }
    }

    override fun headers(target: CondensedTarget, token: String?) = session.request(
        "agent.getCondensedGroup",
        group(target, "headers", token),
        CondensedHeadersPage.serializer()
    )

    override fun messages(target: CondensedTarget, token: String?) = session.request(
        "agent.getCondensedGroup",
        group(target, "messages", token),
        CondensedMessagesPage.serializer()
    )

    private fun group(target: CondensedTarget, detail: String, token: String?) = params {
        put("startSeq", target.startSeq)
        put("endSeq", target.endSeq)
        put("detail", detail)
        put("limit", GROUP_PAGE_SIZE)
        token?.let { put("nextToken", it) }
    }
}

/** Reads the frame by its shape: a daemon that ignores the requested mode sends plain pages. */
internal fun decodeChatPush(payload: JsonObject): ChatPush {
    val page = (payload["timelineDelta"] ?: payload["snapshot"]) as? JsonObject
    val condensed = page?.let(CondensedPage::parse)
        ?: return WireJson.decodeFromJsonElement(ChatPush.serializer(), payload)
    val frame = JsonObject(payload - "snapshot" - "timelineDelta")
    return WireJson.decodeFromJsonElement(ChatPush.serializer(), frame)
        .copy(condensed = condensed)
}

private const val PAGE_SIZE = 20
private const val GROUP_PAGE_SIZE = 50
