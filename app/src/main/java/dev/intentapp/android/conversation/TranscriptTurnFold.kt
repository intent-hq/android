package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.assistant.ActionProposal
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonPrimitive

internal fun TranscriptSection.isWork(): Boolean =
    name != null || blocks.all { it.isToolActivity() }

internal class TranscriptTurnFold(val label: String, val hiddenIds: Set<String>)

internal fun transcriptTurnFold(
    message: ConversationMessage,
    sections: List<TranscriptSection>,
    fallbackDurationMs: Long? = null
): TranscriptTurnFold? {
    if (!message.isCompletedReply()) return null

    val lastWork = sections.indexOfLast { it.isWork() }
    val hasReply = sections.drop(lastWork + 1).any { section ->
        section.blocks.any { it.type == "text" && !it.text.isNullOrBlank() }
    }
    val hidden = sections.take(lastWork + 1)
        .filterNot { section -> section.blocks.any { ActionProposal.parse(it) != null } }
        .map { it.id }.toSet()
    return if (hasReply &&
        hidden.isNotEmpty()
    ) {
        TranscriptTurnFold(
            workLabel(message.turnDurationMs() ?: fallbackDurationMs),
            hidden
        )
    } else {
        null
    }
}

private fun ConversationMessage.isCompletedReply(): Boolean {
    val completed = isStreaming != true && error == null
    return role == "assistant" && completed && !wasInterrupted()
}

internal fun ConversationMessage.wasInterrupted(): Boolean =
    metadata?.get("interrupted") == JsonPrimitive(true) ||
        (metadata?.get("interruptReason") as? JsonPrimitive)?.isString == true

internal fun ConversationMessage.turnDurationMs(): Long? {
    val start = turnTimestamp("turnStartedAt")
    val end = turnTimestamp("turnEndedAt")
    return if (start == null || end == null || end < start) {
        null
    } else {
        Duration.between(start, end).toMillis()
    }
}

internal fun workLabel(durationMs: Long?): String {
    if (durationMs == null) return "Worked"
    val seconds = ((durationMs + HALF_SECOND_MS) / MS_PER_SECOND).coerceAtLeast(1)
    val parts = listOf(
        seconds / SECONDS_PER_HOUR to "h",
        seconds / SECONDS_PER_MINUTE % SECONDS_PER_MINUTE to "m",
        seconds % SECONDS_PER_MINUTE to "s"
    )
    return "Worked for " +
        parts.filter { it.first > 0 }.take(2).joinToString(" ") { (value, unit) ->
            "$value$unit"
        }
}

private fun ConversationMessage.turnTimestamp(key: String): Instant? {
    val value = metadata?.get(key) as? JsonPrimitive ?: return null
    return try {
        Instant.parse(value.content)
    } catch (_: DateTimeParseException) {
        null
    }
}

private const val HALF_SECOND_MS = 500
private const val MS_PER_SECOND = 1000
private const val SECONDS_PER_HOUR = 3600
private const val SECONDS_PER_MINUTE = 60
