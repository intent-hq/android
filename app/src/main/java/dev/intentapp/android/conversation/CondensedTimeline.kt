@file:Suppress("TooManyFunctions") // Pure row helpers for one state type.

package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.ChatEntity
import dev.intent.core.protocol.models.CondensedItem
import dev.intent.core.protocol.models.CondensedPage
import dev.intent.core.protocol.models.CondensedUpdateHeader
import dev.intent.core.protocol.models.ConversationMessage
import dev.intent.core.protocol.models.EntityDelta

/** A collapsed range: its update headers, or the messages behind one header or omission. */
data class CondensedTarget(val startSeq: Long, val endSeq: Long, val headers: Boolean = false)

/** [request] fences a slow reply after the range was replaced or asked for again. */
data class CondensedSection<T>(
    val rows: List<T> = emptyList(),
    val nextToken: String? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val request: Long = 0
)

/** Opens a grouped range, and reads its next page or retries a failed one. */
class CondensedActions(
    val toggle: (CondensedTarget) -> Unit = {},
    val load: (CondensedTarget) -> Unit = {}
)

data class CondensedState(
    val items: List<CondensedItem> = emptyList(),
    val expanded: Set<CondensedTarget> = emptySet(),
    val headers: Map<CondensedTarget, CondensedSection<CondensedUpdateHeader>> = emptyMap(),
    val messages: Map<CondensedTarget, CondensedSection<ConversationMessage>> = emptyMap()
) {
    val visibleItems: List<CondensedItem> get() = items.filter { it.isVisible() }

    /** Drops expansions the replaced tail could have changed. */
    fun invalidate(fromSeq: Long) = copy(
        expanded = expanded.filterTo(mutableSetOf()) { it.endSeq < fromSeq },
        headers = headers.filterKeys { it.endSeq < fromSeq },
        messages = messages.filterKeys { it.endSeq < fromSeq }
    )

    fun mapMessages(transform: (ConversationMessage) -> ConversationMessage) = copy(
        items = items.map { it.mapMessages(transform) },
        messages = messages.mapValues { (_, section) ->
            section.copy(rows = section.rows.map(transform))
        }
    )

    /** Loaded messages in reading order, including those inside expanded ranges. */
    fun shownMessages(): List<ConversationMessage> = visibleItems.flatMap { item ->
        val ranges = listOfNotNull(item.omittedMessages, item.omittedActivity)
            .map { CondensedTarget(it.startSeq, it.endSeq) } +
            headers[item.target()]?.takeIf { item.target() in expanded }?.rows.orEmpty()
                .map { it.target() }
        ranges.filter { it in expanded }.flatMap { messages[it]?.rows.orEmpty() } +
            item.allMessages()
    }.distinctBy { it.id }
}

internal fun CondensedItem.target() =
    CondensedTarget(startSeq, endSeq, headers = kind == CondensedItem.UPDATES)

internal fun CondensedUpdateHeader.target() = CondensedTarget(startSeq, endSeq)

internal fun CondensedItem.isVisible(): Boolean =
    kind != CondensedItem.UPDATES || visibleUpdateCount > 0 || liveSection != null

internal fun CondensedItem.allMessages(): List<ConversationMessage> =
    listOfNotNull(message) + messages + listOfNotNull(liveSection?.message)

/** A live row keeps its place when its settled item arrives under another id. */
internal fun CondensedItem.rowKey(): String =
    if (kind == CondensedItem.UPDATES) id else allMessages().firstOrNull()?.id ?: id

internal fun List<CondensedItem>.streaming(): Boolean =
    any { item -> item.allMessages().any { it.isStreaming == true } }

private fun CondensedItem.mapMessages(transform: (ConversationMessage) -> ConversationMessage) =
    copy(
        message = message?.let(transform),
        messages = messages.map(transform),
        liveSection = liveSection?.let { it.copy(message = transform(it.message)) }
    )

private fun CondensedItem.isLive() = id.startsWith(LIVE_PREFIX)

/** Atomic tail replacement. Reports whether an older prefix, and so its cursor, was kept. */
internal fun CondensedState.replaceTail(
    page: CondensedPage,
    fromSeq: Long
): Pair<CondensedState, Boolean> {
    val incoming = page.items.map { it.id }.toSet()
    val prefix = items.filter { !it.isLive() && it.startSeq < fromSeq && it.id !in incoming }
    return invalidate(fromSeq).copy(items = prefix + page.items) to prefix.isNotEmpty()
}

internal fun CondensedState.prepend(page: CondensedPage): CondensedState {
    val oldest = items.firstOrNull()?.startSeq ?: Long.MAX_VALUE
    val resident = items.map { it.id }.toSet()
    return copy(items = page.items.filter { it.startSeq < oldest && it.id !in resident } + items)
}

/** Keeps pages above a refreshed tail only when nothing is missing between them. */
internal fun CondensedState.olderThan(tail: List<CondensedItem>): List<CondensedItem> {
    val first = tail.firstOrNull()?.startSeq ?: return emptyList()
    val settled = items.filterNot { it.isLive() }
    val contiguous = settled.any { it.startSeq < first && it.endSeq >= first - 1 }
    val prefix = settled.filter { it.startSeq < first }
    return if (contiguous && prefix.none { it.endSeq >= first }) prefix else emptyList()
}

/** Live blocks update the message they belong to; an unknown message starts a live row. */
internal fun CondensedState.applyLive(
    delta: EntityDelta<ChatEntity>,
    agentId: String
): CondensedState {
    val rows = items.toMutableList()
    (delta.added + delta.updated).filter { it.agentId == agentId }.forEach { entity ->
        val change = EntityDelta(updated = listOf(entity))
        val index = rows.indexOfLast { item ->
            item.kind != CondensedItem.NOTICE &&
                item.allMessages().any { it.id == entity.messageId }
        }
        if (index >= 0) {
            rows[index] = rows[index].mapMessages {
                if (it.id == entity.messageId) {
                    reduceConversation(listOf(it), change, agentId).single()
                } else {
                    it
                }
            }
        } else {
            rows.appendLive(reduceConversation(emptyList(), change, agentId).single())
        }
    }
    val removed = delta.removedIds.toSet()
    return copy(
        items = if (removed.isEmpty()) {
            rows
        } else {
            rows.map { item ->
                item.mapMessages { message ->
                    message.copy(
                        contentBlocks = message.contentBlocks.filterNot { it.id in removed }
                    )
                }
            }
        }
    )
}

private fun MutableList<CondensedItem>.appendLive(message: ConversationMessage) {
    val tail = lastOrNull()
    if (message.role != "user" &&
        tail?.kind == CondensedItem.REPLY &&
        tail.messages.any { it.isStreaming == true }
    ) {
        this[lastIndex] = tail.copy(messages = tail.messages + message)
        return
    }
    val seq = (maxOfOrNull { it.endSeq } ?: -1) + 1
    val id = "$LIVE_PREFIX${message.id}"
    this += if (message.role == "user") {
        CondensedItem(CondensedItem.REQUEST, id, seq, seq, message = message)
    } else {
        CondensedItem(CondensedItem.REPLY, id, seq, seq, messages = listOf(message))
    }
}

private const val LIVE_PREFIX = "live-"
