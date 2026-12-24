package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.CondensedItem
import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.assistant.ActionProposal

internal class CondensedReplyFold(val label: String, val hiddenIds: Set<String>)

/** Folds the messages a multi-message reply worked through before its answer. */
@Suppress("ReturnCount") // Each guard is a separate reason to show the whole reply.
internal fun CondensedItem.replyFold(): CondensedReplyFold? {
    val active = isStreaming == true ||
        messages.any { it.isStreaming == true || it.wasInterrupted() }
    if (active || messages.size <= 1) return null
    val start = answerStart()
    if (start == null || messages.drop(start).none { it.hasVisibleText() }) return null
    val hidden = messages.take(start).filterNot { message ->
        message.contentBlocks.any { ActionProposal.parse(it) != null }
    }.map { it.id }.toSet()
    if (hidden.isEmpty()) return null
    val duration = workSummary?.durationMs
        ?: messages.asReversed().firstNotNullOfOrNull { it.turnDurationMs() }
    return CondensedReplyFold(workLabel(duration), hidden)
}

private fun CondensedItem.answerStart(): Int? {
    val lastFilled = messages.indexOfLast { !it.isBlankText() }
        .takeIf { it >= 0 } ?: messages.lastIndex
    val work = (0..lastFilled).lastOrNull { index ->
        val message = messages[index]
        message.hasWork() && (index < lastFilled || !message.hasVisibleText())
    }
    // The daemon may have left the work itself out of the row.
    val summarized = omittedActivity != null ||
        workSummary?.let { it.toolCount > 0 || it.thinkingCount > 0 } == true
    return when {
        work != null -> (work + 1..messages.lastIndex).firstOrNull { !messages[it].isBlankText() }
        summarized -> messages.indexOfLast { it.hasVisibleText() }.takeIf { it > 0 }
        else -> null
    }
}

private fun ConversationMessage.hasVisibleText() =
    contentBlocks.any { it.type == "text" && !it.text.isNullOrBlank() }

private fun ConversationMessage.isBlankText() = contentBlocks.isNotEmpty() &&
    contentBlocks.all { it.type == "text" && it.text.isNullOrBlank() }

private fun ConversationMessage.hasWork() = contentBlocks.any { it.isToolActivity() }
