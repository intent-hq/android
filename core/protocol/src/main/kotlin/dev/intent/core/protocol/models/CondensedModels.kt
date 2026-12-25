package dev.intent.core.protocol.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
data class CondensedRange(val startSeq: Long, val endSeq: Long, val messageCount: Int = 0)

@Serializable
data class CondensedWorkSummary(
    val durationMs: Long? = null,
    val toolCount: Int = 0,
    val thinkingCount: Int = 0
)

@Serializable
data class CondensedSender(val kind: String, val label: String, val agentId: String? = null)

@Serializable
data class CondensedUpdateHeader(
    val id: String,
    val inputMessageId: String,
    val startSeq: Long,
    val endSeq: Long,
    val sender: CondensedSender,
    val preview: String? = null,
    val hasFailure: Boolean = false
)

@Serializable
data class CondensedLiveSection(val sender: CondensedSender, val message: ConversationMessage)

@Serializable
data class CondensedFailureRun(val recordedFailureCount: Int = 0, val latestReason: String? = null)

/** One visual row of history. [kind] decides which of the optional fields are present. */
@Serializable
data class CondensedItem(
    val kind: String,
    val id: String,
    val startSeq: Long,
    val endSeq: Long,
    val message: ConversationMessage? = null,
    val messages: List<ConversationMessage> = emptyList(),
    val isStreaming: Boolean? = null,
    val surfacedTrigger: CondensedUpdateHeader? = null,
    val workSummary: CondensedWorkSummary? = null,
    val omittedActivity: CondensedRange? = null,
    val omittedMessages: CondensedRange? = null,
    val visibleUpdateCount: Int = 0,
    val failureCount: Int = 0,
    val recentSenders: List<CondensedSender> = emptyList(),
    val otherSenderCount: Int = 0,
    val pendingInputMessageId: String? = null,
    val singleSection: CondensedUpdateHeader? = null,
    val liveSection: CondensedLiveSection? = null,
    val noticeKind: String? = null,
    val failureRun: CondensedFailureRun? = null
) {
    private fun isUsable(): Boolean = when (kind) {
        REQUEST, NOTICE -> message != null
        REPLY, UPDATES -> true
        else -> false
    }

    /** The in-flight row of a page carries its streaming state on the item, not the message. */
    private fun withLiveMessages(): CondensedItem = copy(
        messages = if (isStreaming == true && messages.none { it.isStreaming == true }) {
            messages.dropLast(1) + messages.takeLast(1).map { it.copy(isStreaming = true) }
        } else {
            messages
        },
        liveSection = liveSection?.let {
            it.copy(message = it.message.copy(isStreaming = it.message.isStreaming ?: true))
        }
    )

    companion object {
        const val REQUEST = "request"
        const val REPLY = "reply"
        const val UPDATES = "updates"
        const val NOTICE = "notice"

        /** Skips kinds and rows this version cannot read. */
        fun parse(rows: JsonArray): List<CondensedItem> = rows.mapNotNull { row ->
            runCatching { WireJson.decodeFromJsonElement(serializer(), row) }.getOrNull()
                ?.takeIf { it.isUsable() }?.withLiveMessages()
        }
    }
}

/** A snapshot, an older page, or a tail replacement; only the last has [replaceFromSeq]. */
data class CondensedPage(
    val items: List<CondensedItem>,
    val nextToken: String? = null,
    val replaceFromSeq: Long? = null,
    val turnInFlight: Boolean = false
) {
    companion object {
        fun parse(payload: JsonObject): CondensedPage? {
            val rows = payload["items"] as? JsonArray ?: return null
            fun flag(key: String) = (payload[key] as? JsonPrimitive)?.booleanOrNull == true
            return CondensedPage(
                CondensedItem.parse(rows),
                (payload["nextToken"] as? JsonPrimitive)?.contentOrNull?.ifEmpty { null },
                (payload["replaceFromSeq"] as? JsonPrimitive)?.longOrNull,
                flag("turnInFlight") || flag("isResponding")
            )
        }
    }
}

@Serializable
data class CondensedHeadersPage(
    val sections: List<CondensedUpdateHeader>,
    val nextToken: String? = null
)

@Serializable
data class CondensedMessagesPage(
    val messages: List<ConversationMessage>,
    val nextToken: String? = null
)
